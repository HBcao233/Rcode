//! Criterion benchmarks for workspace directory classification.
//!
//! Two shapes are measured from fixed in-memory data (no filesystem I/O):
//!
//! - one directory with 100 000 mixed entries and a root `.gitignore`, covering
//!   ignore matching plus deterministic sorting;
//! - five directory scopes of 20 000 entries each (100 000 total), covering
//!   `push_scope` / `classify` / `pop_scope` with nested ignore files.

use std::hint::black_box;
use std::time::Duration;

use criterion::{Criterion, criterion_group, criterion_main};
use rcode_workspace::{IgnoreSource, TreeEntry, TreeEntryKind, WorkspaceClassifier};

const BIG_DIRECTORY_ENTRIES: usize = 100_000;
const SCOPE_COUNT: usize = 5;
const ENTRIES_PER_SCOPE: usize = 20_000;

fn entry(index: usize, kind: TreeEntryKind) -> TreeEntry {
    let name = match index % 7 {
        0 => format!("asset-{index}.log"),
        1 => format!("module-{index}.rs"),
        2 => format!("notes-{index}.md"),
        3 => format!("image-{index}.png"),
        4 => format!("data-{index}.json"),
        5 => format!("script-{index}.py"),
        _ => format!("build-{index}.txt"),
    };
    TreeEntry {
        name,
        document_id: format!("doc:{index}"),
        kind,
        size_bytes: Some((index as u64) * 17),
        last_modified_millis: None,
    }
}

fn mixed_entries(count: usize) -> Vec<TreeEntry> {
    (0..count)
        .map(|index| {
            let kind = if index % 11 == 0 {
                TreeEntryKind::Directory
            } else {
                TreeEntryKind::File
            };
            entry(index, kind)
        })
        .collect()
}

fn root_sources() -> Vec<IgnoreSource> {
    vec![
        IgnoreSource {
            name: ".gitignore".to_string(),
            contents: b"*.log\nbuild-*\n!keep.log\n**/generated/\ndata-*/tmp/\n".to_vec(),
        },
        IgnoreSource {
            name: ".ignore".to_string(),
            contents: b"*.tmp\n!important.tmp\n".to_vec(),
        },
    ]
}

fn classify_100k(c: &mut Criterion) {
    let entries = mixed_entries(BIG_DIRECTORY_ENTRIES);
    let sources = root_sources();
    let mut classifier = WorkspaceClassifier::new();
    if classifier.push_scope("", &sources).is_err() {
        return;
    }
    let mut group = c.benchmark_group("rcode-workspace");
    group.sample_size(10);
    group.measurement_time(Duration::from_secs(5));
    group.bench_function("classify_100k_entries", |bencher| {
        bencher.iter(|| {
            let classified = classifier.classify(black_box(&entries));
            black_box(classified.map(|entries| entries.len()).unwrap_or(0))
        });
    });
    group.finish();
}

fn classify_multi_directory(c: &mut Criterion) {
    let entries = mixed_entries(ENTRIES_PER_SCOPE);
    let root = root_sources();
    let child_sources = vec![IgnoreSource {
        name: ".gitignore".to_string(),
        contents: b"!module-*.rs\n*.gen\ndocs/*.md\n".to_vec(),
    }];
    let mut group = c.benchmark_group("rcode-workspace");
    group.sample_size(10);
    group.measurement_time(Duration::from_secs(5));
    group.bench_function("push_classify_pop_5x20k", |bencher| {
        bencher.iter(|| {
            let mut classifier = WorkspaceClassifier::new();
            let _ = classifier.push_scope("", black_box(&root));
            let mut total = 0usize;
            let mut scope_path = String::new();
            for index in 0..SCOPE_COUNT {
                scope_path.clear();
                scope_path.push_str("src");
                for _ in 0..index {
                    scope_path.push_str("/sub");
                }
                let _ = classifier.push_scope(black_box(&scope_path), black_box(&child_sources));
                if let Ok(classified) = classifier.classify(black_box(&entries)) {
                    total += classified.len();
                }
                let _ = classifier.pop_scope();
            }
            let _ = classifier.pop_scope();
            black_box(total)
        });
    });
    group.finish();
}

fn benches(c: &mut Criterion) {
    classify_100k(c);
    classify_multi_directory(c);
}

criterion_group!(workspace_benches, benches);
criterion_main!(workspace_benches);
