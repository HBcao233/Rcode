//! Public-API tests for [`SyntaxSession`] (T-0019 V1, V4, V5).
//!
//! The heavy property tests (random edit sequences, tree equality) live in
//! `src/session/tests.rs`, because they need the private tree. These tests use
//! only the published API and cover the editor's real workflow: open a valid
//! document, apply one or more edits, highlight, and prove that the session
//! reused the cache instead of redoing the whole document.

#![allow(clippy::unwrap_used, clippy::expect_used)]

mod support;

use std::error::Error;
use std::sync::{Arc, OnceLock};

use rcode_syntax::{
    HighlightStats, Language, Point, Span, SyntaxEngine, SyntaxError, SyntaxSession, TextEdit,
};

use support::{apply, char_boundaries, point_at};

fn engine() -> Arc<SyntaxEngine> {
    static ENGINE: OnceLock<Arc<SyntaxEngine>> = OnceLock::new();
    ENGINE
        .get_or_init(|| Arc::new(SyntaxEngine::new().expect("the engine compiles its queries")))
        .clone()
}

fn session(language: Language) -> SyntaxSession {
    SyntaxSession::with_engine(engine(), language)
}

/// A valid document of at least `target` bytes for `language`.
///
/// Every document contains the marker `value0` in a context where replacing the
/// `0` by `1` is a syntactically valid one-byte edit (a string value, a comment
/// or Markdown text).
fn document(language: Language, target: usize) -> String {
    match language {
        Language::Json => {
            let mut text = String::from("[\n");
            let mut index = 0usize;
            while text.len() < target {
                if index > 0 {
                    text.push_str(",\n");
                }
                text.push_str(&format!(
                    "  {{\"id\": {index}, \"name\": \"value0\", \"ok\": true}}"
                ));
                index += 1;
            }
            text.push_str("\n]\n");
            text
        }
        Language::Kotlin => repeat(
            "// marker line 中文 🙂\nfun f0(x: Int) = \"value0\" + x\n\n",
            target,
        ),
        Language::Python => repeat(
            "# marker line 中文 🙂\ndef f0(x: int) -> str:\n    return f\"value0{x}\"\n\n",
            target,
        ),
        Language::Rust => repeat(
            "// marker line 中文 🙂\nfn f0(x: i32) -> String { format!(\"value0{x}\") }\n\n",
            target,
        ),
        Language::Markdown => repeat(
            "## Heading 中文 🙂\n\nParagraph *value0* and `code`.\n\n```rust\nfn f0() {}\n```\n\n",
            target,
        ),
    }
}

fn repeat(unit: &str, target: usize) -> String {
    let mut text = String::with_capacity(target + unit.len());
    while text.len() < target {
        text.push_str(unit);
    }
    text
}

/// Replace the `0` of the first `value0` with `1`.
fn flip_marker(text: &str) -> (String, TextEdit) {
    let start = text.find("value0").expect("the document contains value0") + "value".len();
    apply(text, start, start + 1, "1")
}

#[test]
fn one_byte_edit_reuses_the_cache() -> Result<(), Box<dyn Error>> {
    for language in Language::ALL {
        let text = document(*language, 4096);
        let mut session = session(*language);
        let before = session.highlight(&text)?.to_vec();
        assert!(
            !before.is_empty(),
            "{language}: the fixture should produce spans"
        );

        let (next, edit) = flip_marker(&text);
        assert_eq!(next.len(), text.len(), "{language}: same-length edit");
        let start = edit.start_byte as usize;
        let line_start = text[..start].rfind('\n').map_or(0, |index| index + 1);
        let line_end = text[start..]
            .find('\n')
            .map_or(text.len(), |index| start + index + 1);

        session.edit(edit)?;
        let incremental = session.highlight(&next)?.to_vec();
        let stats = session.stats();
        assert_eq!(
            incremental,
            engine().highlight(*language, &next)?,
            "{language}: incremental spans differ from a full highlight"
        );

        // V4: the edit must not have re-queried the document.
        assert!(
            stats.reused_spans > 0,
            "{language}: no cached span was reused: {stats:?}"
        );
        assert!(
            stats.reparsed_bytes < next.len() as u64,
            "{language}: the whole tree was reparsed: {stats:?}"
        );
        assert!(
            stats.queried_bytes * 4 < next.len() as u64,
            "{language}: the query covered too much of the document: {stats:?}"
        );
        assert!(
            stats.rehighlighted_ranges >= 1,
            "{language}: nothing was re-queried: {stats:?}"
        );

        // Spans outside the edited line are byte-identical after the edit.
        let prefix_before: Vec<&Span> = before
            .iter()
            .filter(|span| (span.end_byte as usize) <= line_start)
            .collect();
        let prefix_after: Vec<&Span> = incremental
            .iter()
            .filter(|span| (span.end_byte as usize) <= line_start)
            .collect();
        assert_eq!(prefix_before, prefix_after, "{language}: prefix changed");
        let suffix_before: Vec<&Span> = before
            .iter()
            .filter(|span| (span.start_byte as usize) >= line_end)
            .collect();
        let suffix_after: Vec<&Span> = incremental
            .iter()
            .filter(|span| (span.start_byte as usize) >= line_end)
            .collect();
        assert_eq!(suffix_before, suffix_after, "{language}: suffix changed");
    }
    Ok(())
}

#[test]
fn consecutive_edits_are_coalesced() -> Result<(), Box<dyn Error>> {
    let text = document(Language::Python, 4096);
    let mut session = session(Language::Python);
    session.highlight(&text)?;

    let mut current = text.clone();
    for _ in 0..4 {
        let (next, edit) = flip_marker(&current);
        session.edit(edit)?;
        current = next;
    }
    let incremental = session.highlight(&current)?.to_vec();
    assert_eq!(
        incremental,
        engine().highlight(Language::Python, &current)?,
        "four edits without an intermediate highlight"
    );
    let stats = session.stats();
    assert!(stats.reused_spans > 0, "{stats:?}");
    assert!(stats.queried_bytes * 4 < current.len() as u64, "{stats:?}");
    Ok(())
}

#[test]
fn edit_validation_reports_errors() -> Result<(), Box<dyn Error>> {
    let mut session = session(Language::Json);
    session.highlight("{}")?;

    let point = Point::new(0, 0);
    let out_of_bounds = TextEdit {
        start_byte: 0,
        old_end_byte: 3,
        new_end_byte: 3,
        start_position: point,
        old_end_position: Point::new(0, 3),
        new_end_position: Point::new(0, 3),
    };
    assert!(matches!(
        session.edit(out_of_bounds),
        Err(SyntaxError::InvalidEdit { .. })
    ));

    let inverted = TextEdit {
        start_byte: 1,
        old_end_byte: 0,
        new_end_byte: 1,
        start_position: Point::new(0, 1),
        old_end_position: point,
        new_end_position: Point::new(0, 1),
    };
    assert!(matches!(
        session.edit(inverted),
        Err(SyntaxError::InvalidEdit { .. })
    ));

    // The rejected edits left the session untouched.
    session.highlight("{}")?;

    let (longer, edit) = apply("{}", 1, 1, " ");
    session.edit(edit)?;
    assert!(matches!(
        session.highlight("{}"),
        Err(SyntaxError::LengthMismatch { .. })
    ));
    session.highlight(&longer)?;
    Ok(())
}

#[test]
fn reset_forces_a_full_highlight() -> Result<(), Box<dyn Error>> {
    let text = document(Language::Rust, 1024);
    let mut session = session(Language::Rust);
    let first = session.highlight(&text)?.to_vec();
    session.reset();
    let again = session.highlight(&text)?.to_vec();
    assert_eq!(first, again);
    let stats = session.stats();
    assert_eq!(stats.reused_spans, 0, "{stats:?}");
    assert_eq!(stats.queried_bytes, text.len() as u64, "{stats:?}");
    Ok(())
}

#[test]
fn highlight_without_an_edit_does_no_work() -> Result<(), Box<dyn Error>> {
    let text = document(Language::Kotlin, 512);
    let mut session = session(Language::Kotlin);
    let first = session.highlight(&text)?.to_vec();
    let second = session.highlight(&text)?.to_vec();
    assert_eq!(first, second);
    assert_eq!(session.stats(), HighlightStats::default());
    Ok(())
}

#[test]
fn markdown_fences_and_inline_blocks_stay_consistent() -> Result<(), Box<dyn Error>> {
    let mut text = String::from(
        "# Title\n\nParagraph with *emphasis* and [link](https://example.com).\n\n\
         ```rust\nfn main() { let x = 1; }\n```\n\nAfter the fence.\n",
    );
    let mut session = session(Language::Markdown);
    session.highlight(&text)?;

    let edits: &[(usize, usize, &str)] = &[
        // Inside the inline paragraph: grow the emphasis run.
        (
            text.find("*emphasis*").unwrap() + 1,
            text.find("*emphasis*").unwrap() + 1,
            "x",
        ),
        // Inside the fenced block: must stay `MarkupCode`, never Markdown.
        (
            text.find("let x").unwrap(),
            text.find("let x").unwrap(),
            "中文",
        ),
        // Remove the closing fence: the rest of the document becomes code.
        (
            text.find("```\n\nAfter").unwrap(),
            text.find("```\n\nAfter").unwrap() + 4,
            "",
        ),
        // Put a fence back at the end.
        (text.len(), text.len(), "\n```\n"),
    ];
    for (start, old_end, insert) in edits {
        let (next, edit) = apply(&text, *start, *old_end, insert);
        session.edit(edit)?;
        text = next;
        let incremental = session.highlight(&text)?.to_vec();
        let full = engine().highlight(Language::Markdown, &text)?;
        assert_eq!(
            incremental, full,
            "markdown mismatch after edit {start}..{old_end} -> {insert:?}"
        );

        // Fenced content stays verbatim: no emphasis/link inside a fence.
        if let Some(fence_start) = text.find("```rust") {
            let content_start = fence_start + "```rust\n".len();
            let content_end = text[content_start..]
                .find("```")
                .map_or(text.len(), |index| content_start + index);
            for span in &incremental {
                let inside = span.start_byte as usize >= content_start
                    && (span.end_byte as usize) <= content_end;
                assert!(
                    !inside
                        || !matches!(
                            span.category,
                            rcode_syntax::Category::MarkupEmphasis
                                | rcode_syntax::Category::MarkupLink
                        ),
                    "fenced content was re-read as Markdown: {span:?}"
                );
            }
        }
    }
    Ok(())
}

#[test]
fn edit_before_the_first_highlight_is_rejected() {
    let mut session = session(Language::Rust);
    let edit = TextEdit {
        start_byte: 0,
        old_end_byte: 0,
        new_end_byte: 1,
        start_position: Point::new(0, 0),
        old_end_position: Point::new(0, 0),
        new_end_position: Point::new(0, 1),
    };
    assert!(matches!(
        session.edit(edit),
        Err(SyntaxError::InvalidEdit { .. })
    ));
}

#[test]
fn helpers_are_sane() {
    // Guards the shared test helpers against silent bit-rot.
    assert_eq!(point_at("a\nb", 0), Point::new(0, 0));
    assert_eq!(point_at("a\nb", 2), Point::new(1, 0));
    assert_eq!(char_boundaries("中"), vec![0, "中".len()]);
}
