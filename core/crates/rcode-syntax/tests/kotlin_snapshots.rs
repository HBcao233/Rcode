//! Snapshot of the Kotlin highlight spans (V1).
//!
//! The fixture covers `package`/`import`, KDoc and line/block comments,
//! `fun`/`val`/`var`, a `data class` with a primary constructor, `when`,
//! string templates (`"$name"`, `"${…}"`), the `@Deprecated` annotation,
//! strings with escapes, CJK and emoji, numbers, type names, calls, member
//! access, operators and punctuation. Snapshots are reviewed by a human before
//! `cargo insta accept` (ADR-0004 §8).

mod support;

use std::error::Error;

use rcode_syntax::{Language, SyntaxEngine};

const FIXTURE: &str = include_str!("fixtures/sample.kt");

#[test]
fn kotlin_sample_spans() -> Result<(), Box<dyn Error>> {
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Kotlin, FIXTURE)?;
    insta::assert_snapshot!("kotlin_sample", support::render(FIXTURE, &spans));
    Ok(())
}

#[test]
fn kotlin_invalid_input_spans() -> Result<(), Box<dyn Error>> {
    let text = "fun broken( = \"unterminated\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Kotlin, text)?;
    insta::assert_snapshot!("kotlin_invalid", support::render(text, &spans));
    Ok(())
}
