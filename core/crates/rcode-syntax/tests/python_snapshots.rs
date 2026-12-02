//! Snapshot of the Python highlight spans (V2).
//!
//! The fixture covers the module docstring, `import`/`from`, the `@dataclass`
//! decorator, `class`/`def`, type annotations, `self`, f-strings, strings with
//! escapes, CJK and emoji, numbers, calls, comments, operators and punctuation.
//! Snapshots are reviewed by a human before `cargo insta accept` (ADR-0004 §8).

mod support;

use std::error::Error;

use rcode_syntax::{Language, SyntaxEngine};

const FIXTURE: &str = include_str!("fixtures/sample.py");

#[test]
fn python_sample_spans() -> Result<(), Box<dyn Error>> {
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Python, FIXTURE)?;
    insta::assert_snapshot!("python_sample", support::render(FIXTURE, &spans));
    Ok(())
}

#[test]
fn python_fstring_spans() -> Result<(), Box<dyn Error>> {
    let text = "name = \"Rcode\"\nprint(f\"Hello, {name!r:>10}\")\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Python, text)?;
    insta::assert_snapshot!("python_fstring", support::render(text, &spans));
    Ok(())
}
