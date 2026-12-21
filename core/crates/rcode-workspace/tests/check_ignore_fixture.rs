//! Fixture cases exported from `git check-ignore` on a temporary repository.

use std::collections::BTreeMap;
use std::error::Error;

use rcode_workspace::{IgnoreSource, TreeEntry, TreeEntryKind, WorkspaceClassifier};

struct Fixture {
    sources: BTreeMap<String, Vec<IgnoreSource>>,
    cases: Vec<(String, bool, bool)>,
}

fn parse_fixture(text: &str) -> Result<Fixture, Box<dyn Error>> {
    let lines: Vec<&str> = text.lines().collect();
    let mut sources: BTreeMap<String, Vec<IgnoreSource>> = BTreeMap::new();
    let mut cases = Vec::new();
    let mut index = 0;
    while index < lines.len() {
        let line = lines[index];
        index += 1;
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let fields: Vec<&str> = line.split('|').collect();
        match fields.first().copied() {
            Some("source") => {
                if fields.len() != 4 {
                    return Err(format!("bad source line: {line}").into());
                }
                let scope = fields[1].to_string();
                let name = fields[2].to_string();
                let count: usize = fields[3].parse()?;
                if index + count > lines.len() {
                    return Err(format!("truncated source block: {line}").into());
                }
                let contents = lines[index..index + count].join("\n").into_bytes();
                index += count;
                sources
                    .entry(scope)
                    .or_default()
                    .push(IgnoreSource { name, contents });
            }
            Some("case") => {
                if fields.len() != 4 {
                    return Err(format!("bad case line: {line}").into());
                }
                let path = fields[1].to_string();
                let is_dir = match fields[2] {
                    "dir" => true,
                    "file" => false,
                    other => return Err(format!("bad kind: {other}").into()),
                };
                let ignored = match fields[3] {
                    "ignored" => true,
                    "kept" => false,
                    other => return Err(format!("bad expectation: {other}").into()),
                };
                cases.push((path, is_dir, ignored));
            }
            _ => return Err(format!("unknown fixture line: {line}").into()),
        }
    }
    Ok(Fixture { sources, cases })
}

fn push_chain(
    classifier: &mut WorkspaceClassifier,
    sources: &BTreeMap<String, Vec<IgnoreSource>>,
    scope: &str,
) -> Result<(), Box<dyn Error>> {
    classifier.push_scope(scope, sources.get(scope).map(Vec::as_slice).unwrap_or(&[]))?;
    Ok(())
}

#[test]
fn git_check_ignore_cases_match_the_classifier() -> Result<(), Box<dyn Error>> {
    let fixture_text = include_str!("fixtures/git_check_ignore.txt");
    let fixture = parse_fixture(fixture_text)?;
    assert!(!fixture.cases.is_empty());

    for (path, is_dir, expected_ignored) in fixture.cases {
        let mut classifier = WorkspaceClassifier::new();
        push_chain(&mut classifier, &fixture.sources, "")?;
        let components: Vec<&str> = path.split('/').collect();
        let (name, parents) = components.split_last().ok_or("empty fixture path")?;
        let mut prefix = String::new();
        for parent in parents {
            if !prefix.is_empty() {
                prefix.push('/');
            }
            prefix.push_str(parent);
            push_chain(&mut classifier, &fixture.sources, &prefix)?;
        }
        let entry = TreeEntry {
            name: (*name).to_string(),
            document_id: format!("test:{path}"),
            kind: if is_dir {
                TreeEntryKind::Directory
            } else {
                TreeEntryKind::File
            },
            size_bytes: None,
            last_modified_millis: None,
        };
        let result = classifier.classify(&[entry])?;
        assert_eq!(result.len(), 1, "case {path}");
        assert_eq!(
            result[0].ignored, expected_ignored,
            "case {path}: expected ignored={expected_ignored}"
        );
        assert_eq!(result[0].relative_path, *path);
    }
    Ok(())
}
