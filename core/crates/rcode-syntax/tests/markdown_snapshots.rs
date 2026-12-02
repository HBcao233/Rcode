//! Snapshot of the Markdown highlight spans (V2).
//!
//! The fixture covers ATX and setext headings, list markers, emphasis
//! (italic and bold share `MarkupEmphasis` in M1), inline links, autolinks,
//! inline code, fenced and indented code blocks, block quotes, a thematic
//! break and reference links, with CJK and emoji.
//!
//! Fenced code content is painted by the enclosing `fenced_code_block`
//! (`@text.literal` → `MarkupCode`) but is never re-read as Markdown, so the
//! `*a*` inside a fence stays verbatim (Q-T17-3).

mod support;

use std::error::Error;

use rcode_syntax::{Language, SyntaxEngine};

const FIXTURE: &str = include_str!("fixtures/sample.md");

#[test]
fn markdown_sample_spans() -> Result<(), Box<dyn Error>> {
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Markdown, FIXTURE)?;
    insta::assert_snapshot!("markdown_sample", support::render(FIXTURE, &spans));
    Ok(())
}

#[test]
fn markdown_fenced_code_is_not_inline_highlighted() -> Result<(), Box<dyn Error>> {
    let text = "```\n*a* and `b`\n```\n";
    let engine = SyntaxEngine::new()?;
    let spans = engine.highlight(Language::Markdown, text)?;
    insta::assert_snapshot!("markdown_fenced_code", support::render(text, &spans));
    Ok(())
}
