//! Differential tests against `ignore::Walk`, using real temporary directories.
//!
//! The production path never uses `WalkBuilder` (it would touch the filesystem),
//! but the `Walk` oracle pins the ignore semantics of the classifier to the
//! same crate ripgrep uses.

use std::collections::BTreeSet;
use std::error::Error;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use ignore::WalkBuilder;
use rcode_workspace::{
    IgnoreSource, TreeEntry, TreeEntryKind, WorkspaceClassifier, WorkspaceError,
};

static NEXT_ID: AtomicU64 = AtomicU64::new(1);

struct TempTree {
    root: PathBuf,
}

impl TempTree {
    fn new() -> Result<Self, Box<dyn Error>> {
        let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
        let root = std::env::temp_dir().join(format!(
            "rcode-workspace-oracle-{}-{id}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root)?;
        Ok(Self { root })
    }

    fn path(&self, relative: &str) -> PathBuf {
        self.root.join(relative)
    }

    fn write(&self, relative: &str, contents: &str) -> Result<(), Box<dyn Error>> {
        let path = self.path(relative);
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(path, contents)?;
        Ok(())
    }

    fn mkdir(&self, relative: &str) -> Result<(), Box<dyn Error>> {
        fs::create_dir_all(self.path(relative))?;
        Ok(())
    }
}

impl Drop for TempTree {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.root);
    }
}

fn read_ignore_source(path: &Path, name: &str) -> Option<IgnoreSource> {
    let contents = fs::read(path).ok()?;
    Some(IgnoreSource {
        name: name.to_string(),
        contents,
    })
}

fn ignore_sources_for(directory: &Path, is_root: bool) -> Vec<IgnoreSource> {
    let mut sources = Vec::new();
    if let Some(source) = read_ignore_source(&directory.join(".gitignore"), ".gitignore") {
        sources.push(source);
    }
    if let Some(source) = read_ignore_source(&directory.join(".ignore"), ".ignore") {
        sources.push(source);
    }
    if is_root
        && let Some(source) =
            read_ignore_source(&directory.join(".git/info/exclude"), ".git/info/exclude")
    {
        sources.push(source);
    }
    sources
}

fn relative_path(root: &Path, path: &Path) -> Option<String> {
    let relative = path.strip_prefix(root).ok()?;
    let mut parts = Vec::new();
    for component in relative.components() {
        parts.push(component.as_os_str().to_string_lossy().into_owned());
    }
    if parts.is_empty() {
        None
    } else {
        Some(parts.join("/"))
    }
}

fn list_entries(directory: &Path) -> Result<Vec<TreeEntry>, Box<dyn Error>> {
    let mut entries = Vec::new();
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        let name = entry
            .file_name()
            .into_string()
            .map_err(|_| "non-UTF-8 test name")?;
        let metadata = entry.metadata()?;
        entries.push(TreeEntry {
            document_id: format!("test:{}", entry.path().display()),
            name,
            kind: if file_type.is_dir() {
                TreeEntryKind::Directory
            } else {
                TreeEntryKind::File
            },
            size_bytes: Some(metadata.len()),
            last_modified_millis: None,
        });
    }
    Ok(entries)
}

fn collect_classifier(
    root: &Path,
    directory: &Path,
    relative_dir: &str,
    classifier: &mut WorkspaceClassifier,
    decisions: &mut BTreeSet<String>,
    ignored: &mut BTreeSet<String>,
) -> Result<(), Box<dyn Error>> {
    let entries = list_entries(directory)?;
    let classified = classifier.classify(&entries).map_err(boxed)?;
    for entry in &classified {
        let path = entry.relative_path.clone();
        if entry.ignored {
            ignored.insert(path);
        } else {
            decisions.insert(path);
        }
    }
    for entry in classified {
        if entry.entry.kind != TreeEntryKind::Directory {
            continue;
        }
        let child_dir = directory.join(&entry.entry.name);
        let child_relative = if relative_dir.is_empty() {
            entry.entry.name.clone()
        } else {
            format!("{relative_dir}/{}", entry.entry.name)
        };
        let sources = ignore_sources_for(&child_dir, relative_dir.is_empty());
        classifier
            .push_scope(&child_relative, &sources)
            .map_err(boxed)?;
        // A directory classified as ignored is not descended into, matching the
        // walker, but its own entry decision is still compared above.
        if !entry.ignored {
            collect_classifier(
                root,
                &child_dir,
                &child_relative,
                classifier,
                decisions,
                ignored,
            )?;
        }
        classifier.pop_scope().map_err(boxed)?;
    }
    let _ = root;
    Ok(())
}

fn boxed(error: WorkspaceError) -> Box<dyn Error> {
    Box::new(error)
}

fn oracle_visible(root: &Path) -> Result<BTreeSet<String>, Box<dyn Error>> {
    let mut visible = BTreeSet::new();
    let walker = WalkBuilder::new(root)
        .hidden(false)
        .parents(false)
        .git_global(false)
        .git_exclude(true)
        .git_ignore(true)
        .require_git(false)
        .ignore(true)
        .follow_links(false)
        .build();
    for entry in walker {
        let entry = entry?;
        if let Some(relative) = relative_path(root, entry.path()) {
            visible.insert(relative);
        }
    }
    Ok(visible)
}

#[test]
fn classifier_matches_walk_oracle_on_a_nested_tree() -> Result<(), Box<dyn Error>> {
    let tree = TempTree::new()?;
    tree.write("main.rs", "fn main() {}")?;
    tree.write("app.log", "log")?;
    tree.write("keep.log", "keep")?;
    tree.write("drop.tmp", "tmp")?;
    tree.write("root-only.txt", "root")?;
    tree.write(".env", "secret")?;
    tree.mkdir("src/nested")?;
    tree.mkdir("docs")?;
    tree.mkdir("build")?;
    tree.mkdir("docs/generated")?;
    tree.write(
        ".gitignore",
        "*.log\n!keep.log\nbuild/\n**/generated/\n/root-only.txt\n",
    )?;
    tree.write(".ignore", "*.tmp\n")?;
    tree.write("src/.gitignore", "!keep.log\n*.gen\n")?;
    tree.write("src/app.log", "log")?;
    tree.write("src/keep.log", "keep")?;
    tree.write("src/x.gen", "gen")?;
    tree.write("src/code.rs", "fn f() {}")?;
    tree.write("src/nested/.ignore", "!x.gen\n")?;
    tree.write("src/nested/x.gen", "gen")?;
    tree.write("src/nested/deep.gen", "gen")?;
    tree.write("docs/readme.md", "doc")?;
    tree.write("docs/generated/out.txt", "out")?;
    tree.write("build/out.txt", "out")?;

    let mut classifier = WorkspaceClassifier::new();
    let root_sources = ignore_sources_for(&tree.root, true);
    classifier.push_scope("", &root_sources).map_err(boxed)?;
    let mut visible = BTreeSet::new();
    let mut ignored = BTreeSet::new();
    collect_classifier(
        &tree.root,
        &tree.root,
        "",
        &mut classifier,
        &mut visible,
        &mut ignored,
    )?;

    let oracle = oracle_visible(&tree.root)?;
    assert_eq!(visible, oracle);
    assert!(ignored.contains("app.log"));
    assert!(ignored.contains("build"));
    assert!(!ignored.contains("keep.log"));
    assert!(ignored.contains("src/x.gen"));
    assert!(!ignored.contains("src/keep.log"));
    Ok(())
}
