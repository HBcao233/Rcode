//! Workspace directory classification for the SAF file tree and global search.
//!
//! Android's Storage Access Framework gives Kotlin a directory tree made of
//! opaque `document_id` values; there are no real filesystem paths. This crate
//! therefore never touches the filesystem: Kotlin lists one directory at a time,
//! reads the ignore files as raw bytes, and calls [`WorkspaceClassifier`] to
//! decide which entries are ignored and in which deterministic order they are
//! returned.
//!
//! The ignore matching uses only [`ignore::gitignore::GitignoreBuilder`], with
//! one matcher per ignore file and an explicit scope stack driven by `push_scope`
//! / `pop_scope`. `ignore::WalkBuilder` is intentionally not used: it reads the
//! filesystem and does not fit a SAF tree.
//!
//! Semantics follow ripgrep/git for nested `.gitignore`, `.ignore` and the
//! workspace root's `.git/info/exclude`: deeper directories override shallower
//! ones, `.ignore` overrides `.gitignore` in the same directory, later lines
//! override earlier ones inside one file, and a descendant cannot be re-included
//! while one of its parent directories is ignored. Known deviations: no
//! nested-repository boundary handling, no `core.ignoreCase` probing (matching
//! is always case sensitive), and no global gitignore.

#[cfg(test)]
mod tests;

use std::fmt;
use std::path::{Path, PathBuf};

use ignore::Match;
use ignore::gitignore::{Gitignore, GitignoreBuilder};

/// Largest ignore file accepted by [`WorkspaceClassifier::push_scope`], in bytes.
///
/// A larger source is treated as absent and logged; it never fails a listing.
pub const MAX_IGNORE_FILE_BYTES: usize = 512 * 1024;

/// Largest accepted entry or path-component name, in bytes.
///
/// Overlong entry names are skipped and logged; overlong ignore file names or
/// lines cause the ignore source to be treated as absent.
pub const MAX_NAME_BYTES: usize = 4096;

/// Largest scope stack depth accepted by [`WorkspaceClassifier::push_scope`].
///
/// Kotlin enforces the user-visible depth limit (32); this is a defensive bound
/// against an unbounded stack.
pub const MAX_SCOPE_DEPTH: usize = 64;

const UTF8_BOM: [u8; 3] = [0xEF, 0xBB, 0xBF];

/// One ignore file read from a directory, as raw bytes.
///
/// `name` is the file's basename (`.gitignore`, `.ignore`) or the relative path
/// `.git/info/exclude` for the repository exclude file. `contents` are the
/// original bytes; invalid UTF-8, a NUL byte, oversize content or a malformed
/// glob makes the whole source count as absent.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IgnoreSource {
    /// Basename (`.gitignore`, `.ignore`) or `.git/info/exclude`.
    pub name: String,
    /// Raw bytes of the ignore file.
    pub contents: Vec<u8>,
}

/// Whether a directory entry is a file or a directory.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TreeEntryKind {
    /// A regular file or a provider entry without a directory MIME type.
    File,
    /// A directory that can be listed with the provider.
    Directory,
}

/// One child entry of a SAF directory, as returned by the provider.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TreeEntry {
    /// Display name; must be a single path component of at most
    /// [`MAX_NAME_BYTES`] bytes.
    pub name: String,
    /// Provider document id, used only by Kotlin to build child URIs.
    pub document_id: String,
    /// File or directory.
    pub kind: TreeEntryKind,
    /// Provider-reported size in bytes, or `None` when the column is missing.
    pub size_bytes: Option<u64>,
    /// Provider-reported last-modified time in milliseconds since the epoch, or
    /// `None` when the column is missing.
    pub last_modified_millis: Option<i64>,
}

/// A [`TreeEntry`] with its ignore decision and workspace-relative path.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClassifiedEntry {
    /// The original entry, unchanged.
    pub entry: TreeEntry,
    /// `true` when the entry is ignored by an active ignore source.
    pub ignored: bool,
    /// Path relative to the workspace root, using `/` separators.
    pub relative_path: String,
}

/// Errors returned by [`WorkspaceClassifier`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WorkspaceError {
    /// A relative directory path was not a normalized workspace-relative path
    /// or did not extend the current scope by exactly one component.
    InvalidPath {
        /// The rejected path.
        path: String,
    },
    /// [`WorkspaceClassifier::pop_scope`] was called with an empty stack.
    ScopeEmpty,
    /// [`WorkspaceClassifier::classify`] was called before pushing the root
    /// scope.
    NoScope,
    /// Pushing another scope would exceed [`MAX_SCOPE_DEPTH`].
    ScopeTooDeep {
        /// Requested stack depth.
        depth: u32,
        /// Maximum accepted depth.
        max: u32,
    },
}

impl fmt::Display for WorkspaceError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidPath { path } => {
                write!(formatter, "invalid workspace-relative path: {path:?}")
            }
            Self::ScopeEmpty => formatter.write_str("the scope stack is empty"),
            Self::NoScope => formatter.write_str("no scope has been pushed"),
            Self::ScopeTooDeep { depth, max } => {
                write!(formatter, "scope depth {depth} exceeds the limit {max}")
            }
        }
    }
}

impl std::error::Error for WorkspaceError {}

/// One directory level of the ignore scope stack.
#[derive(Debug)]
struct Scope {
    relative_dir: String,
    matchers: Vec<Gitignore>,
}

/// Stateful classifier for one workspace walk.
///
/// Kotlin pushes the root scope once, then for every directory it descends into
/// pushes the child scope, classifies that directory's entries and pops the
/// scope. The classifier holds no filesystem handles and performs no I/O.
#[derive(Debug, Default)]
pub struct WorkspaceClassifier {
    scopes: Vec<Scope>,
}

impl WorkspaceClassifier {
    /// Creates a classifier with an empty scope stack.
    pub fn new() -> Self {
        Self { scopes: Vec::new() }
    }

    /// Pushes a directory scope with the ignore files found directly inside it.
    ///
    /// `relative_dir` is the directory path relative to the workspace root
    /// (`""` for the root) and must extend the current top of the stack by
    /// exactly one path component. `ignore_files` are the `.gitignore`,
    /// `.ignore` and root `.git/info/exclude` sources of that directory; an
    /// absent, oversize or malformed source is skipped and logged.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::InvalidPath`] when `relative_dir` is not normalized or
    /// does not extend the current scope, and [`WorkspaceError::ScopeTooDeep`]
    /// when the stack would exceed [`MAX_SCOPE_DEPTH`].
    pub fn push_scope(
        &mut self,
        relative_dir: &str,
        ignore_files: &[IgnoreSource],
    ) -> Result<(), WorkspaceError> {
        validate_scope_path(&self.scopes, relative_dir)?;
        if self.scopes.len() >= MAX_SCOPE_DEPTH {
            return Err(WorkspaceError::ScopeTooDeep {
                depth: (self.scopes.len() + 1) as u32,
                max: MAX_SCOPE_DEPTH as u32,
            });
        }
        let matchers = build_matchers(relative_dir, ignore_files);
        self.scopes.push(Scope {
            relative_dir: relative_dir.to_string(),
            matchers,
        });
        Ok(())
    }

    /// Pops the innermost directory scope.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::ScopeEmpty`] when the stack is empty.
    pub fn pop_scope(&mut self) -> Result<(), WorkspaceError> {
        self.scopes
            .pop()
            .map(|_| ())
            .ok_or(WorkspaceError::ScopeEmpty)
    }

    /// Classifies and sorts the entries of the current directory scope.
    ///
    /// Returns every valid entry (ignored ones are kept with `ignored = true`),
    /// directories first, then by case-insensitive name using simple Unicode
    /// lowercase, then by the raw name bytes and finally by `document_id` so the
    /// order is fully deterministic. Invalid entry names (empty, `.`, `..`,
    /// containing `/` or NUL, or longer than [`MAX_NAME_BYTES`]) are skipped and
    /// logged.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::NoScope`] when no scope has been pushed.
    pub fn classify(&self, entries: &[TreeEntry]) -> Result<Vec<ClassifiedEntry>, WorkspaceError> {
        let scope = self.scopes.last().ok_or(WorkspaceError::NoScope)?;
        let current_dir = scope.relative_dir.as_str();
        let mut classified = Vec::with_capacity(entries.len());
        for entry in entries {
            if !valid_entry_name(&entry.name) {
                tracing::warn!(
                    scope = current_dir,
                    name_len = entry.name.len(),
                    "workspace: skipping entry with an invalid or overlong name"
                );
                continue;
            }
            let relative_path = if current_dir.is_empty() {
                entry.name.clone()
            } else {
                format!("{current_dir}/{}", entry.name)
            };
            let is_dir = entry.kind == TreeEntryKind::Directory;
            let ignored = self.is_ignored(&relative_path, is_dir);
            let lower = lowercase_key(&entry.name);
            classified.push((
                ClassifiedEntry {
                    entry: entry.clone(),
                    ignored,
                    relative_path,
                },
                lower,
            ));
        }
        classified.sort_by(|(left, left_lower), (right, right_lower)| {
            kind_rank(left.entry.kind)
                .cmp(&kind_rank(right.entry.kind))
                .then_with(|| left_lower.cmp(right_lower))
                .then_with(|| left.entry.name.as_bytes().cmp(right.entry.name.as_bytes()))
                .then_with(|| left.entry.document_id.cmp(&right.entry.document_id))
        });
        Ok(classified.into_iter().map(|(entry, _)| entry).collect())
    }

    /// Decides whether `relative_path` is ignored under the active scopes.
    fn is_ignored(&self, relative_path: &str, is_dir: bool) -> bool {
        // Git never re-includes a file whose parent directory is ignored. Check
        // every proper ancestor directory first so a deeper whitelist cannot
        // override an excluded parent.
        for end in relative_path.match_indices('/').map(|(index, _)| index) {
            let ancestor = &relative_path[..end];
            if self.match_path(ancestor, true) == Some(true) {
                return true;
            }
        }
        self.match_path(relative_path, is_dir).unwrap_or(false)
    }

    /// Returns the decision of the highest-precedence scope matching `path`.
    fn match_path(&self, path: &str, is_dir: bool) -> Option<bool> {
        for scope in self.scopes.iter().rev() {
            let Some(relative) = path_inside_scope(&scope.relative_dir, path) else {
                continue;
            };
            for matcher in &scope.matchers {
                match matcher.matched(Path::new(relative), is_dir) {
                    Match::Ignore(_) => return Some(true),
                    Match::Whitelist(_) => return Some(false),
                    Match::None => {}
                }
            }
        }
        None
    }
}

fn validate_scope_path(scopes: &[Scope], relative_dir: &str) -> Result<(), WorkspaceError> {
    if !valid_relative_dir(relative_dir) {
        return Err(WorkspaceError::InvalidPath {
            path: relative_dir.to_string(),
        });
    }
    let Some(current) = scopes.last() else {
        if relative_dir.is_empty() {
            return Ok(());
        }
        return Err(WorkspaceError::InvalidPath {
            path: relative_dir.to_string(),
        });
    };
    let parent = relative_dir
        .rsplit_once('/')
        .map_or("", |(parent, _)| parent);
    if parent != current.relative_dir || relative_dir == current.relative_dir {
        return Err(WorkspaceError::InvalidPath {
            path: relative_dir.to_string(),
        });
    }
    Ok(())
}

fn valid_relative_dir(relative_dir: &str) -> bool {
    if relative_dir.is_empty() {
        return true;
    }
    if relative_dir.starts_with('/') || relative_dir.ends_with('/') {
        return false;
    }
    relative_dir.split('/').all(valid_entry_name)
}

fn valid_entry_name(name: &str) -> bool {
    !name.is_empty()
        && name != "."
        && name != ".."
        && name.len() <= MAX_NAME_BYTES
        && !name.contains('/')
        && !name.contains('\0')
}

fn kind_rank(kind: TreeEntryKind) -> u8 {
    match kind {
        TreeEntryKind::Directory => 0,
        TreeEntryKind::File => 1,
    }
}

fn lowercase_key(name: &str) -> String {
    name.chars().map(simple_lowercase).collect()
}

/// Unicode simple lowercase approximation: one scalar in, one scalar out.
///
/// `char::to_lowercase` implements the full mapping, where a few characters such
/// as U+0130 expand to two scalars; simple lowercasing keeps one scalar, which
/// for those characters is the first scalar of the full mapping.
fn simple_lowercase(character: char) -> char {
    character.to_lowercase().next().unwrap_or(character)
}

fn path_inside_scope<'a>(scope_dir: &str, path: &'a str) -> Option<&'a str> {
    if scope_dir.is_empty() {
        return (!path.is_empty()).then_some(path);
    }
    let rest = path.strip_prefix(scope_dir)?;
    let rest = rest.strip_prefix('/')?;
    (!rest.is_empty()).then_some(rest)
}

fn source_precedence(name: &str) -> u8 {
    if name == ".ignore" || name.ends_with("/.ignore") {
        2
    } else if name == ".gitignore" || name.ends_with("/.gitignore") {
        1
    } else {
        0
    }
}

fn build_matchers(relative_dir: &str, ignore_files: &[IgnoreSource]) -> Vec<Gitignore> {
    let mut ordered: Vec<&IgnoreSource> = ignore_files.iter().collect();
    ordered.sort_by(|left, right| {
        source_precedence(&right.name)
            .cmp(&source_precedence(&left.name))
            .then_with(|| left.name.cmp(&right.name))
    });
    let mut matchers = Vec::new();
    for source in ordered {
        if let Some(matcher) = build_matcher(relative_dir, source) {
            matchers.push(matcher);
        }
    }
    matchers
}

fn build_matcher(relative_dir: &str, source: &IgnoreSource) -> Option<Gitignore> {
    if source.name.is_empty()
        || source.name.len() > MAX_NAME_BYTES
        || source.name.contains('\0')
        || source.name.starts_with('/')
    {
        tracing::warn!(
            scope = relative_dir,
            name_len = source.name.len(),
            "workspace: skipping ignore source with an invalid name"
        );
        return None;
    }
    if source.contents.len() > MAX_IGNORE_FILE_BYTES {
        tracing::warn!(
            scope = relative_dir,
            source = %source.name,
            bytes = source.contents.len(),
            "workspace: ignoring oversize ignore file"
        );
        return None;
    }
    let bytes = source
        .contents
        .strip_prefix(&UTF8_BOM)
        .unwrap_or(source.contents.as_slice());
    if bytes.contains(&0) {
        tracing::warn!(
            scope = relative_dir,
            source = %source.name,
            "workspace: ignoring ignore file containing a NUL byte"
        );
        return None;
    }
    let text = match std::str::from_utf8(bytes) {
        Ok(text) => text,
        Err(_) => {
            tracing::warn!(
                scope = relative_dir,
                source = %source.name,
                "workspace: ignoring non-UTF-8 ignore file"
            );
            return None;
        }
    };
    let mut builder = GitignoreBuilder::new(".");
    for line in text.lines() {
        if line.len() > MAX_NAME_BYTES {
            tracing::warn!(
                scope = relative_dir,
                source = %source.name,
                line_bytes = line.len(),
                "workspace: ignoring ignore file with an overlong pattern"
            );
            return None;
        }
        if let Err(error) = builder.add_line(Some(PathBuf::from(&source.name)), line) {
            tracing::warn!(
                scope = relative_dir,
                source = %source.name,
                %error,
                "workspace: ignoring malformed ignore file"
            );
            return None;
        }
    }
    match builder.build() {
        Ok(matcher) => Some(matcher),
        Err(error) => {
            tracing::warn!(
                scope = relative_dir,
                source = %source.name,
                %error,
                "workspace: ignoring malformed ignore file"
            );
            None
        }
    }
}
