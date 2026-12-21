//! UniFFI export for workspace directory classification.
//!
//! Kotlin lists one SAF directory at a time, reads the ignore files as raw bytes
//! and calls [`WorkspaceClassifier`] synchronously. Each call is bounded by the
//! entry count of one directory; no callback or global document registry is
//! involved.
//!
//! All paths returned in [`ClassifiedEntry::relative_path`] use `/` separators
//! and are relative to the workspace root (empty for the root directory itself).

#[cfg(test)]
mod tests;

use std::sync::{Arc, Mutex, MutexGuard};

use rcode_workspace::{
    ClassifiedEntry as CoreClassifiedEntry, IgnoreSource as CoreIgnoreSource,
    TreeEntry as CoreTreeEntry, TreeEntryKind as CoreTreeEntryKind,
    WorkspaceClassifier as CoreClassifier, WorkspaceError as CoreWorkspaceError,
};

/// Whether a SAF directory entry is a file or a directory.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TreeEntryKind {
    /// A regular file or an entry whose MIME type is missing.
    File,
    /// A directory that can be listed with the provider.
    Directory,
}

impl From<CoreTreeEntryKind> for TreeEntryKind {
    fn from(kind: CoreTreeEntryKind) -> Self {
        match kind {
            CoreTreeEntryKind::File => Self::File,
            CoreTreeEntryKind::Directory => Self::Directory,
        }
    }
}

impl From<TreeEntryKind> for CoreTreeEntryKind {
    fn from(kind: TreeEntryKind) -> Self {
        match kind {
            TreeEntryKind::File => Self::File,
            TreeEntryKind::Directory => Self::Directory,
        }
    }
}

/// One ignore file read from a workspace directory, as raw bytes.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct IgnoreSource {
    /// File basename (`.gitignore`, `.ignore`) or `.git/info/exclude`.
    pub name: String,
    /// Original bytes of the file; invalid/oversize sources are treated as absent.
    pub contents: Vec<u8>,
}

impl From<IgnoreSource> for CoreIgnoreSource {
    fn from(source: IgnoreSource) -> Self {
        Self {
            name: source.name,
            contents: source.contents,
        }
    }
}

/// One child entry of a SAF directory.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TreeEntry {
    /// Display name, a single path component.
    pub name: String,
    /// Provider document id used by Kotlin to build child URIs.
    pub document_id: String,
    /// File or directory.
    pub kind: TreeEntryKind,
    /// Provider-reported size in bytes, or `null` when the column is missing.
    pub size_bytes: Option<u64>,
    /// Provider-reported modification time in milliseconds, or `null`.
    pub last_modified_millis: Option<i64>,
}

impl From<TreeEntry> for CoreTreeEntry {
    fn from(entry: TreeEntry) -> Self {
        Self {
            name: entry.name,
            document_id: entry.document_id,
            kind: entry.kind.into(),
            size_bytes: entry.size_bytes,
            last_modified_millis: entry.last_modified_millis,
        }
    }
}

/// A classified entry: the original entry, its ignore flag and relative path.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ClassifiedEntry {
    /// The original entry, unchanged.
    pub entry: TreeEntry,
    /// `true` when the entry is ignored by an active ignore source.
    pub ignored: bool,
    /// Path relative to the workspace root using `/` separators.
    pub relative_path: String,
}

impl From<CoreClassifiedEntry> for ClassifiedEntry {
    fn from(classified: CoreClassifiedEntry) -> Self {
        Self {
            entry: TreeEntry {
                name: classified.entry.name,
                document_id: classified.entry.document_id,
                kind: classified.entry.kind.into(),
                size_bytes: classified.entry.size_bytes,
                last_modified_millis: classified.entry.last_modified_millis,
            },
            ignored: classified.ignored,
            relative_path: classified.relative_path,
        }
    }
}

/// Errors returned by [`WorkspaceClassifier`] operations.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum WorkspaceError {
    /// A directory path was not a normalized workspace-relative path or did not
    /// extend the current scope by exactly one component.
    #[error("invalid workspace-relative path: {path}")]
    InvalidPath {
        /// Rejected path.
        path: String,
    },
    /// [`WorkspaceClassifier::pop_scope`] was called with an empty stack.
    #[error("the scope stack is empty")]
    ScopeEmpty,
    /// [`WorkspaceClassifier::classify`] was called before pushing the root.
    #[error("no scope has been pushed")]
    NoScope,
    /// Pushing another scope would exceed the defensive depth limit.
    #[error("scope depth {depth} exceeds the limit {max}")]
    ScopeTooDeep {
        /// Requested depth.
        depth: u32,
        /// Maximum accepted depth.
        max: u32,
    },
}

impl From<CoreWorkspaceError> for WorkspaceError {
    fn from(error: CoreWorkspaceError) -> Self {
        match error {
            CoreWorkspaceError::InvalidPath { path } => Self::InvalidPath { path },
            CoreWorkspaceError::ScopeEmpty => Self::ScopeEmpty,
            CoreWorkspaceError::NoScope => Self::NoScope,
            CoreWorkspaceError::ScopeTooDeep { depth, max } => Self::ScopeTooDeep { depth, max },
        }
    }
}

/// Stateful ignore matcher and sorter for one workspace walk.
///
/// Push the root scope first, then for each directory push the child scope,
/// classify that directory's entries and pop the scope. Thread-safe; created
/// from Kotlin as `WorkspaceClassifier()`.
#[derive(uniffi::Object)]
pub struct WorkspaceClassifier {
    inner: Mutex<CoreClassifier>,
}

impl WorkspaceClassifier {
    fn lock(&self) -> MutexGuard<'_, CoreClassifier> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl WorkspaceClassifier {
    /// Creates a classifier with an empty scope stack.
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(CoreClassifier::new()),
        })
    }

    /// Pushes a directory scope with the ignore files of that directory.
    ///
    /// `relative_dir` is workspace-relative (`""` for the root) and must extend
    /// the current scope by exactly one component. Malformed or oversize ignore
    /// files are logged and skipped, never rejected.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::InvalidPath`] or [`WorkspaceError::ScopeTooDeep`].
    pub fn push_scope(
        &self,
        relative_dir: String,
        ignore_files: Vec<IgnoreSource>,
    ) -> Result<(), WorkspaceError> {
        let sources: Vec<CoreIgnoreSource> = ignore_files.into_iter().map(Into::into).collect();
        self.lock()
            .push_scope(&relative_dir, &sources)
            .map_err(Into::into)
    }

    /// Pops the innermost directory scope.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::ScopeEmpty`] when the stack is empty.
    pub fn pop_scope(&self) -> Result<(), WorkspaceError> {
        self.lock().pop_scope().map_err(Into::into)
    }

    /// Classifies and deterministically sorts the entries of the current scope.
    ///
    /// Ignored entries are returned with `ignored = true`; directories sort
    /// before files, then by case-insensitive name and raw bytes.
    ///
    /// # Errors
    ///
    /// [`WorkspaceError::NoScope`] when no scope has been pushed.
    pub fn classify(
        &self,
        entries: Vec<TreeEntry>,
    ) -> Result<Vec<ClassifiedEntry>, WorkspaceError> {
        let core_entries: Vec<CoreTreeEntry> = entries.into_iter().map(Into::into).collect();
        let classified = self
            .lock()
            .classify(&core_entries)
            .map_err(WorkspaceError::from)?;
        Ok(classified.into_iter().map(Into::into).collect())
    }
}
