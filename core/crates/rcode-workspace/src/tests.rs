use super::*;

fn entry(name: &str, kind: TreeEntryKind) -> TreeEntry {
    TreeEntry {
        name: name.to_string(),
        document_id: format!("doc:{name}"),
        kind,
        size_bytes: Some(1),
        last_modified_millis: Some(0),
    }
}

fn file(name: &str) -> TreeEntry {
    entry(name, TreeEntryKind::File)
}

fn directory(name: &str) -> TreeEntry {
    entry(name, TreeEntryKind::Directory)
}

fn source(name: &str, contents: &str) -> IgnoreSource {
    IgnoreSource {
        name: name.to_string(),
        contents: contents.as_bytes().to_vec(),
    }
}

fn classifiy_names(classifier: &WorkspaceClassifier, entries: &[TreeEntry]) -> Vec<String> {
    classifier
        .classify(entries)
        .unwrap_or_default()
        .into_iter()
        .map(|classified| {
            let marker = if classified.ignored { "!" } else { "" };
            format!("{marker}{}", classified.relative_path)
        })
        .collect()
}

#[test]
fn empty_directory_returns_empty_result() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    assert_eq!(classifier.classify(&[]).unwrap_or_default(), Vec::new());
}

#[test]
fn directories_come_first_then_case_insensitive_name_then_raw_bytes() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    let entries = vec![
        file("b.txt"),
        file("A"),
        file("a"),
        file("B"),
        directory("zzdir"),
        directory("AA"),
    ];
    let names: Vec<String> = classifier
        .classify(&entries)
        .unwrap_or_default()
        .into_iter()
        .map(|classified| classified.entry.name)
        .collect();
    assert_eq!(names, vec!["AA", "zzdir", "A", "a", "B", "b.txt"]);
}

#[test]
fn sorting_is_locale_independent_for_unicode_names() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    let entries = vec![file("é"), file("É"), file("z"), file("Ä")];
    let names: Vec<String> = classifier
        .classify(&entries)
        .unwrap_or_default()
        .into_iter()
        .map(|classified| classified.entry.name)
        .collect();
    // Lowercase order: z < ä < é; raw bytes break the lowercase tie
    // (U+00C9 < U+00E9).
    assert_eq!(names, vec!["z", "Ä", "É", "é"]);
}

#[test]
fn root_gitignore_marks_files_directories_and_negations() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope(
            "",
            &[source(
                ".gitignore",
                "*.log\n!keep.log\nbuild/\n**/generated/\n",
            )],
        )
        .unwrap_or(());
    let entries = vec![
        file("a.log"),
        file("keep.log"),
        directory("build"),
        file("build"),
        directory("generated"),
        file("main.rs"),
    ];
    assert_eq!(
        classifiy_names(&classifier, &entries),
        vec![
            "!build",
            "!generated",
            "!a.log",
            "build",
            "keep.log",
            "main.rs",
        ]
    );
}

#[test]
fn nested_gitignore_overrides_parent_and_negates() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope("", &[source(".gitignore", "*.tmp\n")])
        .unwrap_or(());
    classifier
        .push_scope("src", &[source(".gitignore", "!keep.tmp\n")])
        .unwrap_or(());
    let entries = vec![file("keep.tmp"), file("drop.tmp"), file("lib.rs")];
    let result = classifier.classify(&entries).unwrap_or_default();
    let ignored: Vec<(&str, bool, &str)> = result
        .iter()
        .map(|classified| {
            (
                classified.entry.name.as_str(),
                classified.ignored,
                classified.relative_path.as_str(),
            )
        })
        .collect();
    assert!(ignored.contains(&("keep.tmp", false, "src/keep.tmp")));
    assert!(ignored.contains(&("drop.tmp", true, "src/drop.tmp")));
    assert!(ignored.contains(&("lib.rs", false, "src/lib.rs")));
    classifier.pop_scope().unwrap_or(());
    let root_result = classifier.classify(&[file("top.tmp")]).unwrap_or_default();
    assert!(root_result[0].ignored);
}

#[test]
fn ignore_file_has_higher_precedence_than_gitignore_in_the_same_directory() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope(
            "",
            &[
                source(".gitignore", "*.log\n"),
                source(".ignore", "!keep.log\n"),
            ],
        )
        .unwrap_or(());
    let result = classifier
        .classify(&[file("keep.log"), file("other.log")])
        .unwrap_or_default();
    let keep = result
        .iter()
        .find(|classified| classified.entry.name == "keep.log")
        .map(|classified| classified.ignored);
    let other = result
        .iter()
        .find(|classified| classified.entry.name == "other.log")
        .map(|classified| classified.ignored);
    assert_eq!(keep, Some(false));
    assert_eq!(other, Some(true));

    let mut reversed = WorkspaceClassifier::new();
    reversed
        .push_scope(
            "",
            &[
                source(".gitignore", "!keep.log\n"),
                source(".ignore", "*.log\n"),
            ],
        )
        .unwrap_or(());
    let result = reversed.classify(&[file("keep.log")]).unwrap_or_default();
    assert!(result[0].ignored);
}

#[test]
fn root_info_exclude_is_lowest_precedence_and_still_matches() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope(
            "",
            &[
                source(".gitignore", "*.log\n"),
                source(".git/info/exclude", "!keep.log\nsecret.txt\n"),
            ],
        )
        .unwrap_or(());
    let result = classifier
        .classify(&[file("keep.log"), file("secret.txt"), file("main.rs")])
        .unwrap_or_default();
    let state = |name: &str| {
        result
            .iter()
            .find(|classified| classified.entry.name == name)
            .map(|classified| classified.ignored)
    };
    assert_eq!(state("keep.log"), Some(true));
    assert_eq!(state("secret.txt"), Some(true));
    assert_eq!(state("main.rs"), Some(false));
}

#[test]
fn excluded_parent_directory_cannot_be_reincluded_by_child_rules() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope("", &[source(".gitignore", "build/\n")])
        .unwrap_or(());
    classifier
        .push_scope("build", &[source(".gitignore", "!keep.txt\n")])
        .unwrap_or(());
    let result = classifier.classify(&[file("keep.txt")]).unwrap_or_default();
    assert_eq!(result[0].relative_path, "build/keep.txt");
    assert!(result[0].ignored);
}

#[test]
fn child_whitelist_can_reinclude_when_parent_directory_is_not_excluded() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope("", &[source(".gitignore", "build/*\n")])
        .unwrap_or(());
    classifier
        .push_scope("build", &[source(".gitignore", "!keep.txt\n")])
        .unwrap_or(());
    let result = classifier
        .classify(&[file("keep.txt"), file("drop.txt")])
        .unwrap_or_default();
    let lookup = |name: &str| {
        result
            .iter()
            .find(|classified| classified.entry.name == name)
            .map(|classified| classified.ignored)
    };
    assert_eq!(lookup("keep.txt"), Some(false));
    assert_eq!(lookup("drop.txt"), Some(true));
}

#[test]
fn git_directory_is_ordinary_and_not_auto_ignored() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    let result = classifier
        .classify(&[directory(".git"), file(".gitignore")])
        .unwrap_or_default();
    assert!(result.iter().all(|classified| !classified.ignored));
}

#[test]
fn scope_path_validation_errors_never_panic() {
    let mut classifier = WorkspaceClassifier::new();
    assert_eq!(classifier.classify(&[]), Err(WorkspaceError::NoScope));
    assert_eq!(classifier.pop_scope(), Err(WorkspaceError::ScopeEmpty));
    assert_eq!(
        classifier.push_scope("src", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "src".to_string()
        })
    );
    classifier.push_scope("", &[]).unwrap_or(());
    assert_eq!(
        classifier.push_scope("a/b", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "a/b".to_string()
        })
    );
    assert_eq!(
        classifier.push_scope("/a", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "/a".to_string()
        })
    );
    assert_eq!(
        classifier.push_scope("a/../b", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "a/../b".to_string()
        })
    );
    classifier.push_scope("a", &[]).unwrap_or(());
    assert_eq!(
        classifier.push_scope("a", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "a".to_string()
        })
    );
    assert_eq!(
        classifier.push_scope("b", &[]),
        Err(WorkspaceError::InvalidPath {
            path: "b".to_string()
        })
    );
    classifier.pop_scope().unwrap_or(());
    classifier.pop_scope().unwrap_or(());
    assert_eq!(classifier.pop_scope(), Err(WorkspaceError::ScopeEmpty));
}

#[test]
fn scope_depth_is_bounded() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    let mut path = String::new();
    for depth in 1..MAX_SCOPE_DEPTH {
        path = if path.is_empty() {
            "d0".to_string()
        } else {
            format!("{path}/d{depth}")
        };
        classifier.push_scope(&path, &[]).unwrap_or(());
    }
    let next = format!("{path}/overflow");
    assert!(matches!(
        classifier.push_scope(&next, &[]),
        Err(WorkspaceError::ScopeTooDeep { .. })
    ));
}

#[test]
fn oversize_and_malformed_ignore_files_are_treated_as_absent() {
    let mut classifier = WorkspaceClassifier::new();
    let oversize = IgnoreSource {
        name: ".gitignore".to_string(),
        contents: vec![b'*'; MAX_IGNORE_FILE_BYTES + 1],
    };
    let invalid_utf8 = IgnoreSource {
        name: ".gitignore".to_string(),
        contents: vec![0xFF, 0xFE, b'*'],
    };
    let with_nul = IgnoreSource {
        name: ".gitignore".to_string(),
        contents: b"*.log\0".to_vec(),
    };
    let long_line = IgnoreSource {
        name: ".gitignore".to_string(),
        contents: vec![b'a'; MAX_NAME_BYTES + 1],
    };
    classifier
        .push_scope("", &[oversize, invalid_utf8, with_nul, long_line])
        .unwrap_or(());
    let result = classifier.classify(&[file("a.log")]).unwrap_or_default();
    assert_eq!(result.len(), 1);
    assert!(!result[0].ignored);
}

#[test]
fn malformed_glob_discards_only_the_bad_source() {
    let mut classifier = WorkspaceClassifier::new();
    classifier
        .push_scope(
            "",
            &[
                source(".gitignore", "[z-a]\n"),
                source(".ignore", "*.log\n"),
            ],
        )
        .unwrap_or(());
    let result = classifier.classify(&[file("a.log")]).unwrap_or_default();
    assert!(result[0].ignored);
}

#[test]
fn bom_and_crlf_ignore_files_are_accepted() {
    let mut classifier = WorkspaceClassifier::new();
    let mut contents = UTF8_BOM.to_vec();
    contents.extend_from_slice(b"*.log\r\n!keep.log\r\n");
    classifier
        .push_scope(
            "",
            &[IgnoreSource {
                name: ".gitignore".to_string(),
                contents,
            }],
        )
        .unwrap_or(());
    let result = classifier
        .classify(&[file("a.log"), file("keep.log")])
        .unwrap_or_default();
    let lookup = |name: &str| {
        result
            .iter()
            .find(|classified| classified.entry.name == name)
            .map(|classified| classified.ignored)
    };
    assert_eq!(lookup("a.log"), Some(true));
    assert_eq!(lookup("keep.log"), Some(false));
}

#[test]
fn invalid_and_overlong_entry_names_are_skipped() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    let long_name = "a".repeat(MAX_NAME_BYTES + 1);
    let entries = vec![
        file(""),
        file("."),
        file(".."),
        file("a/b"),
        file("bad\0name"),
        file(&long_name),
        file("ok.txt"),
    ];
    let result = classifier.classify(&entries).unwrap_or_default();
    assert_eq!(result.len(), 1);
    assert_eq!(result[0].entry.name, "ok.txt");
}

#[test]
fn classify_keeps_provider_metadata_and_relative_paths() {
    let mut classifier = WorkspaceClassifier::new();
    classifier.push_scope("", &[]).unwrap_or(());
    classifier.push_scope("src", &[]).unwrap_or(());
    classifier.push_scope("src/lib", &[]).unwrap_or(());
    let entry = TreeEntry {
        name: "main.rs".to_string(),
        document_id: "primary:Project/src/lib/main.rs".to_string(),
        kind: TreeEntryKind::File,
        size_bytes: None,
        last_modified_millis: Some(1_700_000_000_000),
    };
    let result = classifier
        .classify(std::slice::from_ref(&entry))
        .unwrap_or_default();
    assert_eq!(result.len(), 1);
    assert_eq!(result[0].entry, entry);
    assert_eq!(result[0].relative_path, "src/lib/main.rs");
    assert!(!result[0].ignored);
}
