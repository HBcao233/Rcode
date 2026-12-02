//! Snapshot of the JSON highlight spans (V1).
//!
//! The fixture covers keys, strings (with escapes, CJK and emoji), numbers,
//! `true`/`false`/`null`, punctuation and an empty object. Snapshots are
//! reviewed by a human before `cargo insta accept` (ADR-0004 §8).

mod support;

use std::error::Error;

use rcode_syntax::{Language, SyntaxEngine};

const FIXTURE: &str = include_str!("fixtures/sample.json");

#[test]
fn json_sample_spans() -> Result<(), Box<dyn Error>> {
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Json, FIXTURE)?;
    insta::assert_snapshot!("json_sample", support::render(FIXTURE, &spans));
    Ok(())
}

#[test]
fn json_invalid_input_spans() -> Result<(), Box<dyn Error>> {
    let text = "{\"key\": 1, \"broken\": }\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Json, text)?;
    insta::assert_snapshot!("json_invalid", support::render(text, &spans));
    Ok(())
}

#[test]
fn jsonc_comment_spans() -> Result<(), Box<dyn Error>> {
    let text = "// leading comment\n{\"a\": [1, 2] /* trailing */}\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Json, text)?;
    insta::assert_snapshot!("json_comment", support::render(text, &spans));
    Ok(())
}
