use std::error::Error;

use super::*;

fn entry(name: &str, kind: TreeEntryKind) -> TreeEntry {
    TreeEntry {
        name: name.to_string(),
        document_id: format!("doc:{name}"),
        kind,
        size_bytes: Some(12),
        last_modified_millis: Some(34),
    }
}

fn source(name: &str, text: &str) -> IgnoreSource {
    IgnoreSource {
        name: name.to_string(),
        contents: text.as_bytes().to_vec(),
    }
}

#[test]
fn empty_directory_classifies_to_empty() -> Result<(), Box<dyn Error>> {
    let classifier = WorkspaceClassifier::new();
    classifier.push_scope(String::new(), Vec::new())?;
    let classified = classifier.classify(Vec::new())?;
    assert!(classified.is_empty());
    Ok(())
}

#[test]
fn sorting_and_ignore_flags_cross_the_ffi_shape() -> Result<(), Box<dyn Error>> {
    let classifier = WorkspaceClassifier::new();
    classifier.push_scope(
        String::new(),
        vec![source(".gitignore", "*.log\n!keep.log\nbuild/\n")],
    )?;
    let classified = classifier.classify(vec![
        entry("b.log", TreeEntryKind::File),
        entry("zdir", TreeEntryKind::Directory),
        entry("keep.log", TreeEntryKind::File),
        entry("adir", TreeEntryKind::Directory),
        entry("build", TreeEntryKind::Directory),
    ])?;
    let summary: Vec<(&str, bool)> = classified
        .iter()
        .map(|classified| (classified.entry.name.as_str(), classified.ignored))
        .collect();
    assert_eq!(
        summary,
        vec![
            ("adir", false),
            ("build", true),
            ("zdir", false),
            ("b.log", true),
            ("keep.log", false),
        ]
    );
    assert_eq!(classified[0].relative_path, "adir");
    Ok(())
}

#[test]
fn nested_scope_paths_are_returned_relative_to_the_root() -> Result<(), Box<dyn Error>> {
    let classifier = WorkspaceClassifier::new();
    classifier.push_scope(String::new(), Vec::new())?;
    classifier.push_scope("src".to_string(), Vec::new())?;
    let classified = classifier.classify(vec![entry("main.rs", TreeEntryKind::File)])?;
    assert_eq!(classified[0].relative_path, "src/main.rs");
    classifier.pop_scope()?;
    classifier.pop_scope()?;
    Ok(())
}

#[test]
fn error_paths_do_not_panic() {
    let classifier = WorkspaceClassifier::new();
    assert!(matches!(
        classifier.classify(Vec::new()),
        Err(WorkspaceError::NoScope)
    ));
    assert!(matches!(
        classifier.pop_scope(),
        Err(WorkspaceError::ScopeEmpty)
    ));
    assert!(matches!(
        classifier.push_scope("child".to_string(), Vec::new()),
        Err(WorkspaceError::InvalidPath { .. })
    ));
    assert!(classifier.push_scope(String::new(), Vec::new()).is_ok());
    assert!(matches!(
        classifier.push_scope("a/b".to_string(), Vec::new()),
        Err(WorkspaceError::InvalidPath { .. })
    ));
}

#[test]
fn malformed_ignore_source_is_not_an_error() -> Result<(), Box<dyn Error>> {
    let classifier = WorkspaceClassifier::new();
    classifier.push_scope(
        String::new(),
        vec![IgnoreSource {
            name: ".gitignore".to_string(),
            contents: vec![0xFF, 0xFE],
        }],
    )?;
    let classified = classifier.classify(vec![entry("a.log", TreeEntryKind::File)])?;
    assert_eq!(classified.len(), 1);
    assert!(!classified[0].ignored);
    Ok(())
}

#[test]
fn oversize_sources_and_names_are_tolerated() -> Result<(), Box<dyn Error>> {
    let classifier = WorkspaceClassifier::new();
    let oversize = vec![b'*'; rcode_workspace::MAX_IGNORE_FILE_BYTES + 1];
    classifier.push_scope(
        String::new(),
        vec![IgnoreSource {
            name: ".gitignore".to_string(),
            contents: oversize,
        }],
    )?;
    let long_name = "a".repeat(rcode_workspace::MAX_NAME_BYTES + 1);
    let classified = classifier.classify(vec![
        entry(&long_name, TreeEntryKind::File),
        entry("ok.txt", TreeEntryKind::File),
    ])?;
    assert_eq!(classified.len(), 1);
    assert_eq!(classified[0].entry.name, "ok.txt");
    Ok(())
}
