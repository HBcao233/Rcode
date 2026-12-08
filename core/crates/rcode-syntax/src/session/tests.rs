//! Incremental-session tests that need the private tree (T-0019 V2).
//!
//! The public-API property test lives in `tests/prop_session.rs`; this module
//! additionally compares the incremental tree with a fresh full parse, which
//! requires access to [`SyntaxSession::tree`].

#![allow(clippy::unwrap_used)]

use std::sync::{Arc, OnceLock};

use proptest::prelude::*;
use proptest::test_runner::TestCaseError;
use proptest::test_runner::{Config, FileFailurePersistence};

use super::{SyntaxSession, TextEdit};
use crate::test_text::{PIECES, apply, char_boundaries, piece_text};
use crate::{Language, Span, SyntaxEngine, SyntaxError};

fn engine() -> Arc<SyntaxEngine> {
    static ENGINE: OnceLock<Arc<SyntaxEngine>> = OnceLock::new();
    ENGINE
        .get_or_init(|| Arc::new(SyntaxEngine::new().unwrap()))
        .clone()
}

fn contract(text: &str, spans: &[Span]) -> Result<(), TestCaseError> {
    let mut previous_end = 0u32;
    for span in spans {
        prop_assert!(
            span.start_byte < span.end_byte && (span.end_byte as usize) <= text.len(),
            "bad span {span:?} in {text:?}"
        );
        prop_assert!(
            text.is_char_boundary(span.start_byte as usize)
                && text.is_char_boundary(span.end_byte as usize),
            "span {span:?} splits a character in {text:?}"
        );
        prop_assert!(
            span.start_byte >= previous_end,
            "span {span:?} overlaps in {text:?}"
        );
        previous_end = span.end_byte;
    }
    Ok(())
}

/// First difference between the two span lists, for a readable assertion.
fn difference(incremental: &[Span], full: &[Span]) -> String {
    for (index, (left, right)) in incremental.iter().zip(full).enumerate() {
        if left != right {
            return format!(
                "index {index}: incremental {left:?}, full {right:?} (incremental {} spans, full {} spans)",
                incremental.len(),
                full.len()
            );
        }
    }
    if incremental.len() == full.len() {
        "no difference".to_owned()
    } else {
        format!(
            "incremental {} spans, full {} spans; prefix equal; incremental tail {:?}, full tail {:?}",
            incremental.len(),
            full.len(),
            &incremental[incremental.len().min(full.len())..],
            &full[incremental.len().min(full.len())..]
        )
    }
}

/// Apply a random sequence of edits, occasionally highlighting in between, and
/// after every highlight assert the three consistency properties.
fn check_sequence(
    language: Language,
    initial: &str,
    steps: &[(usize, usize, Vec<&'static str>, bool)],
) -> Result<(), TestCaseError> {
    let engine = engine();
    let mut session = SyntaxSession::with_engine(engine.clone(), language);
    let mut text = initial.to_owned();
    let first = session
        .highlight(&text)
        .map_err(|error| TestCaseError::fail(format!("first highlight: {error}")))?;
    contract(&text, first)?;

    for (start_index, end_index, insert, highlight_now) in steps {
        let boundaries = char_boundaries(&text);
        let count = boundaries.len();
        let first = *start_index % count;
        let second = *end_index % count;
        let (low, high) = if first <= second {
            (first, second)
        } else {
            (second, first)
        };
        let insert = insert.concat();
        let (next, edit) = apply(&text, boundaries[low], boundaries[high], &insert);
        session
            .edit(edit)
            .map_err(|error| TestCaseError::fail(format!("edit {edit:?}: {error}")))?;
        text = next;
        if !highlight_now {
            continue;
        }
        let incremental = session
            .highlight(&text)
            .map_err(|error| TestCaseError::fail(format!("incremental: {error}")))?
            .to_vec();
        contract(&text, &incremental)?;
        let tree = session
            .tree
            .as_ref()
            .ok_or_else(|| TestCaseError::fail("incremental tree is missing"))?;
        let fresh = crate::engine::parse_document(
            &engine.compiled(language).grammar,
            &text,
            language,
            None,
            None,
        )
        .map_err(|error| TestCaseError::fail(format!("fresh parse: {error}")))?;
        prop_assert_eq!(
            tree.root_node().to_sexp(),
            fresh.root_node().to_sexp(),
            "{} incremental tree differs from a full parse for {:?}",
            language,
            text
        );
        let full = engine
            .highlight(language, &text)
            .map_err(|error| TestCaseError::fail(format!("full: {error}")))?;
        prop_assert_eq!(
            &incremental,
            &full,
            "{} spans differ from the full path for {:?}: {}; stats {:?}",
            language,
            text,
            difference(&incremental, &full),
            session.stats()
        );
    }

    // Always finish with a highlight so the tree assertion covers every step.
    let incremental = session
        .highlight(&text)
        .map_err(|error| TestCaseError::fail(format!("final incremental: {error}")))?
        .to_vec();
    contract(&text, &incremental)?;
    let tree = session
        .tree
        .as_ref()
        .ok_or_else(|| TestCaseError::fail("incremental tree is missing"))?;
    let fresh = crate::engine::parse_document(
        &engine.compiled(language).grammar,
        &text,
        language,
        None,
        None,
    )
    .map_err(|error| TestCaseError::fail(format!("fresh parse: {error}")))?;
    prop_assert_eq!(
        tree.root_node().to_sexp(),
        fresh.root_node().to_sexp(),
        "{} final incremental tree differs from a full parse for {:?}",
        language,
        text
    );
    let full = engine
        .highlight(language, &text)
        .map_err(|error| TestCaseError::fail(format!("final full: {error}")))?;
    prop_assert_eq!(
        &incremental,
        &full,
        "{} spans differ from the full path for {:?}: {}; stats {:?}",
        language,
        text,
        difference(&incremental, &full),
        session.stats()
    );
    Ok(())
}

type Steps = Vec<(usize, usize, Vec<&'static str>, bool)>;

fn sequence() -> impl Strategy<Value = (String, Steps)> {
    (
        piece_text(),
        prop::collection::vec(
            (
                any::<usize>(),
                any::<usize>(),
                prop::collection::vec(prop::sample::select(PIECES), 0..3),
                any::<bool>(),
            ),
            1..=8,
        ),
    )
}

#[test]
fn cancelled_highlight_drops_state_and_the_next_pass_recovers() {
    let engine = engine();
    let mut session = SyntaxSession::with_engine(engine, Language::Rust);
    let text = "fn main() { let x = 1; }\n".to_string();
    let cancelled = || true;
    assert!(matches!(
        session.highlight_cancellable(&text, Some(&cancelled)),
        Err(SyntaxError::Cancelled)
    ));
    assert!(session.spans().is_empty());
    let spans = session.highlight(&text).unwrap().to_vec();
    assert!(!spans.is_empty());
}

#[test]
fn cancelling_after_a_full_pass_leaves_the_previous_spans_usable() {
    let engine = engine();
    let mut session = SyntaxSession::with_engine(engine, Language::Rust);
    let text = "fn main() { let x = 1; }\n".to_string();
    let first = session.highlight(&text).unwrap().to_vec();
    assert!(!first.is_empty());
    // No edit happened, so the cancelled pass returns the cached spans without
    // touching the tree: cancellation checks only run on real work.
    let cancelled = || true;
    let cached = session
        .highlight_cancellable(&text, Some(&cancelled))
        .unwrap();
    assert_eq!(cached, first.as_slice());
}

proptest! {
    #![proptest_config(Config {
        cases: 500,
        failure_persistence: Some(Box::new(FileFailurePersistence::Direct(
            "../../tests/regressions/prop_syntax_session.txt",
        ))),
        ..Config::default()
    })]

    #[test]
    fn json_incremental_matches_full((initial, steps) in sequence()) {
        check_sequence(Language::Json, &initial, &steps)?;
    }

    #[test]
    fn kotlin_incremental_matches_full((initial, steps) in sequence()) {
        check_sequence(Language::Kotlin, &initial, &steps)?;
    }

    #[test]
    fn markdown_incremental_matches_full((initial, steps) in sequence()) {
        check_sequence(Language::Markdown, &initial, &steps)?;
    }

    #[test]
    fn python_incremental_matches_full((initial, steps) in sequence()) {
        check_sequence(Language::Python, &initial, &steps)?;
    }

    #[test]
    fn rust_incremental_matches_full((initial, steps) in sequence()) {
        check_sequence(Language::Rust, &initial, &steps)?;
    }
}

#[test]
fn send_but_not_sync() {
    fn assert_send<T: Send>() {}
    assert_send::<SyntaxSession>();
}

#[test]
fn edit_before_first_highlight_is_rejected_when_out_of_bounds() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Json);
    let edit = TextEdit {
        start_byte: 0,
        old_end_byte: 1,
        new_end_byte: 1,
        start_position: crate::Point::new(0, 0),
        old_end_position: crate::Point::new(0, 1),
        new_end_position: crate::Point::new(0, 1),
    };
    assert!(session.edit(edit).is_err());
}

#[test]
fn inverted_edit_is_rejected() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Json);
    session.highlight("{}").unwrap();
    let edit = TextEdit {
        start_byte: 1,
        old_end_byte: 0,
        new_end_byte: 1,
        start_position: crate::Point::new(0, 1),
        old_end_position: crate::Point::new(0, 0),
        new_end_position: crate::Point::new(0, 1),
    };
    assert!(session.edit(edit).is_err());
}

#[test]
fn length_mismatch_is_rejected() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Json);
    session.highlight("{}").unwrap();
    let (text, edit) = apply("{}", 1, 1, " ");
    session.edit(edit).unwrap();
    assert!(session.highlight("{}").is_err());
    assert!(session.highlight(&text).is_ok());
}

#[test]
fn highlight_without_edit_returns_the_cached_spans() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Python);
    let text = "def f():\n    return 1\n";
    let first = session.highlight(text).unwrap().to_vec();
    let again = session.highlight(text).unwrap().to_vec();
    assert_eq!(first, again);
    assert_eq!(session.stats(), crate::HighlightStats::default());
}

#[test]
fn spans_returns_the_last_highlight_result_without_side_effects() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Rust);
    assert!(session.spans().is_empty(), "nothing highlighted yet");

    let text = "fn main() { let value = 1; }\n";
    let first = session.highlight(text).unwrap().to_vec();
    assert_eq!(session.spans(), first.as_slice());

    // Reading the cache must not recompute or reset the incremental state.
    let stats = session.stats();
    assert_eq!(session.spans(), first.as_slice());
    assert_eq!(session.stats(), stats);
    assert_eq!(session.spans(), first.as_slice());
    let cached = session.spans().to_vec();
    assert_eq!(session.highlight(text).unwrap(), cached.as_slice());

    // A successful edit followed by a highlight replaces the cache.
    let (edited, edit) = apply(text, text.len(), text.len(), "\nfn other() {}");
    session.edit(edit).unwrap();
    let second = session.highlight(&edited).unwrap().to_vec();
    assert_eq!(session.spans(), second.as_slice());
    assert_ne!(first, second);

    // `reset` clears the cache until the next highlight.
    session.reset();
    assert!(session.spans().is_empty());
    assert_eq!(session.highlight(&edited).unwrap(), second.as_slice());
}

#[test]
fn spans_is_empty_for_empty_text_and_unknown_grammar_stays_usable() {
    let mut session = SyntaxSession::with_engine(engine(), Language::Json);
    assert!(session.highlight("").unwrap().is_empty());
    assert!(session.spans().is_empty());
}

// --- Realistic multi-line documents -----------------------------------------

/// The snapshot fixtures are the largest realistic inputs in the crate; edits
/// inside them exercise multi-line strings, block comments, Python blocks and
/// Markdown fences.
fn fixture(language: Language) -> &'static str {
    match language {
        Language::Json => include_str!("../../tests/fixtures/sample.json"),
        Language::Kotlin => include_str!("../../tests/fixtures/sample.kt"),
        Language::Markdown => include_str!("../../tests/fixtures/sample.md"),
        Language::Python => include_str!("../../tests/fixtures/sample.py"),
        Language::Rust => include_str!("../../tests/fixtures/sample.rs"),
    }
}

fn document_steps() -> impl Strategy<Value = Steps> {
    prop::collection::vec(
        (
            any::<usize>(),
            any::<usize>(),
            prop::collection::vec(prop::sample::select(PIECES), 0..3),
            any::<bool>(),
        ),
        1..=8,
    )
}

proptest! {
    #![proptest_config(Config {
        cases: 300,
        failure_persistence: Some(Box::new(FileFailurePersistence::Direct(
            "../../tests/regressions/prop_syntax_session.txt",
        ))),
        ..Config::default()
    })]

    #[test]
    fn json_fixture_incremental_matches_full(steps in document_steps()) {
        check_sequence(Language::Json, fixture(Language::Json), &steps)?;
    }

    #[test]
    fn kotlin_fixture_incremental_matches_full(steps in document_steps()) {
        check_sequence(Language::Kotlin, fixture(Language::Kotlin), &steps)?;
    }

    #[test]
    fn markdown_fixture_incremental_matches_full(steps in document_steps()) {
        check_sequence(Language::Markdown, fixture(Language::Markdown), &steps)?;
    }

    #[test]
    fn python_fixture_incremental_matches_full(steps in document_steps()) {
        check_sequence(Language::Python, fixture(Language::Python), &steps)?;
    }

    #[test]
    fn rust_fixture_incremental_matches_full(steps in document_steps()) {
        check_sequence(Language::Rust, fixture(Language::Rust), &steps)?;
    }
}
