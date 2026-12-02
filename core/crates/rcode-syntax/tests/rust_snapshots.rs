//! Snapshot of the Rust highlight spans (V3).
//!
//! The fixture covers `//!`/`///`/`//`/`/* */` comments, `use`, `#[derive]`,
//! `struct`/`impl for`/`fn`/`let`/`match`, lifetimes (`'a`, `'_`), macros
//! (`format!`, `write!`, `println!`), char and string literals with escapes,
//! CJK and emoji, numbers, types, calls and punctuation. Snapshots are reviewed
//! by a human before `cargo insta accept` (ADR-0004 §8).

mod support;

use std::error::Error;

use rcode_syntax::{Language, SyntaxEngine};

const FIXTURE: &str = include_str!("fixtures/sample.rs");

#[test]
fn rust_sample_spans() -> Result<(), Box<dyn Error>> {
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Rust, FIXTURE)?;
    insta::assert_snapshot!("rust_sample", support::render(FIXTURE, &spans));
    Ok(())
}

#[test]
fn rust_unclosed_block_comment_spans() -> Result<(), Box<dyn Error>> {
    let text = "fn main() { /* unterminated\n    let x = 1;\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Rust, text)?;
    insta::assert_snapshot!("rust_invalid", support::render(text, &spans));
    Ok(())
}
