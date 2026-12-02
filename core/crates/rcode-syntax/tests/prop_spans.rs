//! Property tests for the highlight span contract (V5).
//!
//! Two generators: a syntax-flavoured piece generator (brackets, quotes,
//! Markdown markers, code keywords, CJK, emoji, combining marks) and arbitrary
//! UTF-8 strings. For every input and **every registered language** the spans
//! must satisfy the contract in [`rcode_syntax::Span`], must be reproducible
//! and must never panic.
//!
//! Each language gets its own 1000-case property (`json_`, `kotlin_`, …), and
//! `arbitrary_utf8_…` runs 1000 cases with all five languages inside, so every
//! language sees at least 2000 generated inputs.
//!
//! Failing seeds are written to `core/tests/regressions/prop_syntax.txt` (see
//! `.agents/skills/testing-qa/SKILL.md`) and must be committed.

use std::sync::OnceLock;

use proptest::prelude::*;
use proptest::test_runner::TestCaseError;
use proptest::test_runner::{Config, FileFailurePersistence};
use rcode_syntax::{Language, SyntaxEngine, SyntaxError};

/// Compiling the queries is the expensive part, so the engine is built once
/// for the whole file instead of once per generated case.
fn engine() -> Result<&'static SyntaxEngine, SyntaxError> {
    static ENGINE: OnceLock<SyntaxEngine> = OnceLock::new();
    if let Some(engine) = ENGINE.get() {
        return Ok(engine);
    }
    let engine = SyntaxEngine::new()?;
    Ok(ENGINE.get_or_init(|| engine))
}

/// Characters and short runs that exercise all five grammars: JSON punctuation,
/// Markdown markers, Kotlin/Python/Rust keywords, escapes, CJK, astral-plane
/// emoji, a combining mark, a zero-width space and an HTML entity.
const PIECES: &[&str] = &[
    "a", "Z", "0", " ", "\t", "\n", "\r\n", "\r", "{", "}", "[", "]", ":", ",", "\"", "\\", "\\n",
    "#", "*", "_", "`", "```", "-", ">", "(", ")", "|", "<", ">", "中", "文字", "🙂", "🚀",
    "e\u{301}", "\u{200b}", "&amp;", "'", "$", "@", "//", "/*", "*/", "fun ", "val ", "def ",
    "fn ", "let ", "->", "=>",
];

fn piece_text() -> impl Strategy<Value = String> {
    prop::collection::vec(prop::sample::select(PIECES), 0..64).prop_map(|pieces| pieces.concat())
}

fn check(language: Language, text: &str) -> Result<(), TestCaseError> {
    let engine = engine()
        .map_err(|error| TestCaseError::fail(format!("cannot build the engine: {error}")))?;
    assert_span_contract(engine, language, text)
}

fn assert_span_contract(
    engine: &SyntaxEngine,
    language: Language,
    text: &str,
) -> Result<(), TestCaseError> {
    let spans = engine
        .highlight(language, text)
        .map_err(|error| TestCaseError::fail(format!("{language} highlight failed: {error}")))?;

    let mut previous_end = 0u32;
    for span in &spans {
        prop_assert!(
            span.start_byte < span.end_byte,
            "empty or inverted span {span:?} in {text:?}"
        );
        prop_assert!(
            (span.end_byte as usize) <= text.len(),
            "span {span:?} past the end of {text:?}"
        );
        prop_assert!(
            text.is_char_boundary(span.start_byte as usize),
            "span {span:?} starts inside a character of {text:?}"
        );
        prop_assert!(
            text.is_char_boundary(span.end_byte as usize),
            "span {span:?} ends inside a character of {text:?}"
        );
        prop_assert!(
            span.start_byte >= previous_end,
            "span {span:?} overlaps the previous span in {text:?}"
        );
        previous_end = span.end_byte;
    }

    let again = engine
        .highlight(language, text)
        .map_err(|error| TestCaseError::fail(format!("{language} highlight failed: {error}")))?;
    prop_assert_eq!(
        &spans,
        &again,
        "highlighting {:?} is not deterministic",
        text
    );

    Ok(())
}

proptest! {
    #![proptest_config(Config {
        cases: 1_000,
        // `Direct` is relative to the crate root, i.e. `core/crates/rcode-syntax`.
        failure_persistence: Some(Box::new(FileFailurePersistence::Direct(
            "../../tests/regressions/prop_syntax.txt",
        ))),
        ..Config::default()
    })]

    #[test]
    fn json_spans_satisfy_the_contract(text in piece_text()) {
        check(Language::Json, &text)?;
    }

    #[test]
    fn kotlin_spans_satisfy_the_contract(text in piece_text()) {
        check(Language::Kotlin, &text)?;
    }

    #[test]
    fn markdown_spans_satisfy_the_contract(text in piece_text()) {
        check(Language::Markdown, &text)?;
    }

    #[test]
    fn python_spans_satisfy_the_contract(text in piece_text()) {
        check(Language::Python, &text)?;
    }

    #[test]
    fn rust_spans_satisfy_the_contract(text in piece_text()) {
        check(Language::Rust, &text)?;
    }

    #[test]
    fn arbitrary_utf8_spans_satisfy_the_contract(text in any::<String>()) {
        for language in Language::ALL {
            check(*language, &text)?;
        }
    }
}

#[test]
fn empty_text_has_no_spans() -> Result<(), Box<dyn std::error::Error>> {
    let engine = engine()?;
    for language in Language::ALL {
        let spans = engine.highlight(*language, "")?;
        assert!(spans.is_empty(), "{language} returned {spans:?}");
    }
    Ok(())
}
