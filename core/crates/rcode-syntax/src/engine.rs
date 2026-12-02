//! The syntax engine: grammars in, flat byte spans out.

use core::ops::Range;

use tree_sitter::{Parser, TreeCursor};
use tree_sitter_highlight::{HighlightConfiguration, HighlightEvent, Highlighter};

use crate::{Category, Language, Span, SyntaxError, capture::category_for};

#[cfg(test)]
use crate::capture::is_explicitly_audited;

/// Vendored highlight queries (ADR-0004 §2). The query text is pinned with the
/// grammar version, so it is a compile-time constant, not a runtime asset.
const JSON_HIGHLIGHTS: &str = include_str!("../queries/json/highlights.scm");
const KOTLIN_HIGHLIGHTS: &str = include_str!("../queries/kotlin/highlights.scm");
const MARKDOWN_BLOCK_HIGHLIGHTS: &str = include_str!("../queries/markdown/highlights.scm");
const MARKDOWN_INLINE_HIGHLIGHTS: &str = include_str!("../queries/markdown_inline/highlights.scm");
const PYTHON_HIGHLIGHTS: &str = include_str!("../queries/python/highlights.scm");
const RUST_HIGHLIGHTS: &str = include_str!("../queries/rust/highlights.scm");

/// A [`HighlightConfiguration`] plus the category for each of its highlight
/// slots (`configure` rewrites capture indices to indices into this vector).
struct Compiled {
    config: HighlightConfiguration,
    categories: Vec<Category>,
}

/// Everything the engine needs to highlight one language.
///
/// Building an engine compiles the queries (the expensive part); highlighting
/// reuses them and only allocates per-call parsers and cursors. The engine is
/// immutable and `Send + Sync`: T-0020 calls it from `Dispatchers.Default`.
pub struct SyntaxEngine {
    json: Compiled,
    kotlin: Compiled,
    markdown: Compiled,
    markdown_inline: Compiled,
    python: Compiled,
    rust: Compiled,
}

impl SyntaxEngine {
    /// Compile the grammars and queries for every supported language.
    ///
    /// This is the place where a query/grammar mismatch is detected; it is
    /// meant to run once at start-up. A failure is a dependency or query bug,
    /// not a user-input error.
    ///
    /// # Errors
    ///
    /// [`SyntaxError::Query`] if a vendored query does not compile against the
    /// pinned grammar (usually after an upgrade that changed node names).
    pub fn new() -> Result<Self, SyntaxError> {
        Ok(Self {
            json: compile(
                Language::Json,
                tree_sitter_json::LANGUAGE.into(),
                JSON_HIGHLIGHTS,
            )?,
            kotlin: compile(
                Language::Kotlin,
                tree_sitter_kotlin_ng::LANGUAGE.into(),
                KOTLIN_HIGHLIGHTS,
            )?,
            python: compile(
                Language::Python,
                tree_sitter_python::LANGUAGE.into(),
                PYTHON_HIGHLIGHTS,
            )?,
            rust: compile(
                Language::Rust,
                tree_sitter_rust::LANGUAGE.into(),
                RUST_HIGHLIGHTS,
            )?,
            markdown: compile(
                Language::Markdown,
                tree_sitter_md::LANGUAGE.into(),
                MARKDOWN_BLOCK_HIGHLIGHTS,
            )?,
            markdown_inline: compile(
                Language::Markdown,
                tree_sitter_md::INLINE_LANGUAGE.into(),
                MARKDOWN_INLINE_HIGHLIGHTS,
            )?,
        })
    }

    /// Parse `text` and return its highlight spans.
    ///
    /// # Units
    ///
    /// Offsets in the returned [`Span`]s are **UTF-8 byte offsets relative to
    /// the start of `text`**, half-open intervals. See [`Span`] for the full
    /// invariant list.
    ///
    /// # Semantics
    ///
    /// - Empty text returns an empty vector.
    /// - Syntax errors in the document are **not** API errors: tree-sitter
    ///   produces `ERROR` nodes and whatever spans it can still attribute are
    ///   returned.
    /// - The function is pure: two calls with the same input return the same
    ///   spans, in the same order.
    ///
    /// # Errors
    ///
    /// [`SyntaxError::TextTooLarge`] if `text` does not fit into the `u32`
    /// offsets, or [`SyntaxError::ParseFailed`] / [`SyntaxError::Highlight`]
    /// if tree-sitter fails internally. Callers should degrade to "no
    /// highlighting for this pass" instead of blocking editing (ADR-0004 §7).
    pub fn highlight(&self, language: Language, text: &str) -> Result<Vec<Span>, SyntaxError> {
        let len = text.len();
        if len > u32::MAX as usize {
            return Err(SyntaxError::TextTooLarge { len });
        }
        if text.is_empty() {
            return Ok(Vec::new());
        }
        match language {
            Language::Json => self.highlight_single(language, &self.json, text),
            Language::Kotlin => self.highlight_single(language, &self.kotlin, text),
            Language::Markdown => self.highlight_markdown(text),
            Language::Python => self.highlight_single(language, &self.python, text),
            Language::Rust => self.highlight_single(language, &self.rust, text),
        }
    }

    /// One-grammar languages: a single `Highlighter` pass over the whole text.
    fn highlight_single(
        &self,
        language: Language,
        compiled: &Compiled,
        text: &str,
    ) -> Result<Vec<Span>, SyntaxError> {
        let mut highlighter = Highlighter::new();
        run(&mut highlighter, compiled, text.as_bytes(), 0, language)
    }

    /// Markdown needs two passes: the block grammar paints structure (heading
    /// text, fence markers, list markers, …) and the inline grammar paints
    /// emphasis/links/code spans inside each block-level inline node.
    ///
    /// Inline content is parsed per `inline` / `pipe_table_cell` node, not over
    /// the whole document, so fenced code blocks keep their raw content
    /// (`@none`, Q-T17-3) instead of being re-read as Markdown.
    fn highlight_markdown(&self, text: &str) -> Result<Vec<Span>, SyntaxError> {
        let mut highlighter = Highlighter::new();
        let block = run(
            &mut highlighter,
            &self.markdown,
            text.as_bytes(),
            0,
            Language::Markdown,
        )?;
        let mut inline = Vec::new();
        for range in inline_ranges(text)? {
            if let Some(source) = text.get(range.clone()) {
                inline.extend(run(
                    &mut highlighter,
                    &self.markdown_inline,
                    source.as_bytes(),
                    range.start,
                    Language::Markdown,
                )?);
            }
        }
        Ok(merge(block, inline))
    }
}

/// Compile one query and build the highlight-slot → category table.
fn compile(
    language: Language,
    grammar: tree_sitter::Language,
    highlights_query: &str,
) -> Result<Compiled, SyntaxError> {
    // No injections (ADR-0004 §5) and no locals query: both are empty.
    let mut config =
        HighlightConfiguration::new(grammar, language.as_str(), highlights_query, "", "")
            .map_err(|source| SyntaxError::Query { language, source })?;

    let mut names = Vec::new();
    let mut categories = Vec::new();
    for name in config.names() {
        if let Some(category) = category_for(name) {
            names.push((*name).to_owned());
            categories.push(category);
        }
    }
    config.configure(&names);

    Ok(Compiled { config, categories })
}

/// Run one highlight pass over `source`, shifting spans by `offset`.
fn run(
    highlighter: &mut Highlighter,
    compiled: &Compiled,
    source: &[u8],
    offset: usize,
    language: Language,
) -> Result<Vec<Span>, SyntaxError> {
    let events = highlighter
        .highlight(&compiled.config, source, None, None, |_| None)
        .map_err(|source| SyntaxError::Highlight { language, source })?;

    let mut spans = Vec::new();
    let mut stack: Vec<Category> = Vec::new();
    for event in events {
        let event = event.map_err(|source| SyntaxError::Highlight { language, source })?;
        match event {
            HighlightEvent::Source { start, end } => {
                if start < end
                    && let Some(category) = stack.last()
                {
                    spans.push(Span {
                        start_byte: to_u32(offset + start)?,
                        end_byte: to_u32(offset + end)?,
                        category: *category,
                    });
                }
            }
            HighlightEvent::HighlightStart(highlight) => {
                // `configure` only ever returns indices into `categories`;
                // `Other` keeps the stack balanced if that ever changes.
                stack.push(
                    compiled
                        .categories
                        .get(highlight.0)
                        .copied()
                        .unwrap_or(Category::Other),
                );
            }
            HighlightEvent::HighlightEnd => {
                stack.pop();
            }
        }
    }
    Ok(spans)
}

/// Byte ranges of the block tree nodes that own inline content.
///
/// These are the nodes the inline grammar should be run on. They are in
/// document order, so their spans concatenate without sorting.
fn inline_ranges(text: &str) -> Result<Vec<Range<usize>>, SyntaxError> {
    let mut parser = Parser::new();
    parser
        .set_language(&tree_sitter_md::LANGUAGE.into())
        .map_err(|source| SyntaxError::Language {
            language: Language::Markdown,
            source,
        })?;
    let tree = parser.parse(text, None).ok_or(SyntaxError::ParseFailed {
        language: Language::Markdown,
    })?;
    let mut ranges = Vec::new();
    collect_inline_ranges(tree.walk(), text, &mut ranges);
    Ok(ranges)
}

fn collect_inline_ranges(mut cursor: TreeCursor<'_>, text: &str, out: &mut Vec<Range<usize>>) {
    loop {
        let node = cursor.node();
        if matches!(node.kind(), "inline" | "pipe_table_cell") {
            let range = node.byte_range();
            // Defensive: tree-sitter offsets are always char boundaries for
            // valid UTF-8 input; skip instead of panicking on a slice.
            if text.get(range.clone()).is_some() {
                out.push(range);
            }
        } else if cursor.goto_first_child() {
            continue;
        }
        loop {
            if cursor.goto_next_sibling() {
                break;
            }
            if !cursor.goto_parent() {
                return;
            }
        }
    }
}

/// Combine block spans with inline spans, letting block structure win.
///
/// Block spans are non-overlapping and sorted; inline spans are cut against
/// them, so the result keeps the [`Span`] invariants (strictly ascending,
/// non-overlapping).
fn merge(block: Vec<Span>, inline: Vec<Span>) -> Vec<Span> {
    let mut merged = Vec::with_capacity(block.len() + inline.len());
    let mut block_index = 0;
    for span in inline {
        let end = span.end_byte;
        let mut start = span.start_byte;
        while block_index < block.len() && block[block_index].end_byte <= start {
            block_index += 1;
        }
        let mut cursor = block_index;
        while cursor < block.len() && start < end && block[cursor].start_byte < end {
            let barrier = &block[cursor];
            if barrier.start_byte > start {
                merged.push(Span {
                    start_byte: start,
                    end_byte: barrier.start_byte.min(end),
                    category: span.category,
                });
            }
            start = start.max(barrier.end_byte);
            cursor += 1;
        }
        if start < end {
            merged.push(Span {
                start_byte: start,
                end_byte: end,
                category: span.category,
            });
        }
    }
    merged.extend(block);
    merged.sort_unstable_by_key(|span| span.start_byte);
    merged
}

fn to_u32(value: usize) -> Result<u32, SyntaxError> {
    u32::try_from(value).map_err(|_| SyntaxError::TextTooLarge { len: value })
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used)]

    use super::*;

    fn engine() -> SyntaxEngine {
        SyntaxEngine::new().unwrap()
    }

    fn categories(engine: &SyntaxEngine, language: Language, text: &str) -> Vec<Category> {
        engine
            .highlight(language, text)
            .unwrap()
            .into_iter()
            .map(|span| span.category)
            .collect()
    }

    #[test]
    fn engine_is_send_and_sync() {
        fn assert_send_sync<T: Send + Sync>() {}
        assert_send_sync::<SyntaxEngine>();
    }

    #[test]
    fn empty_text_has_no_spans() {
        let engine = engine();
        for language in Language::ALL {
            assert!(
                engine.highlight(*language, "").unwrap().is_empty(),
                "{language}"
            );
        }
    }

    #[test]
    fn whitespace_only_json_has_no_spans() {
        assert!(
            engine()
                .highlight(Language::Json, " \n\t\r\n ")
                .unwrap()
                .is_empty()
        );
    }

    #[test]
    fn single_character_inputs_do_not_panic() {
        let engine = engine();
        for text in ["a", "{", "\"", "\\", "#", "*", "`", "[", "中", "😀"] {
            for language in Language::ALL {
                engine.highlight(*language, text).unwrap();
            }
        }
    }

    #[test]
    fn code_languages_highlight_keywords() {
        let engine = engine();
        let cases = [
            (Language::Kotlin, "fun main() { val x = 1 }\n"),
            (Language::Python, "def main():\n    x = 1\n"),
            (Language::Rust, "fn main() { let x = 1; }\n"),
        ];
        for (language, text) in cases {
            let found = categories(&engine, language, text);
            assert!(
                found.contains(&Category::Keyword),
                "{language} produced {found:?}"
            );
        }
    }

    #[test]
    fn invalid_json_still_returns_spans() {
        let engine = engine();
        // The document has an `ERROR` node where the value should be; the
        // strings and the number are still captured, and there is no API error.
        let spans = engine
            .highlight(Language::Json, "{\"key\": 1, \"broken\": }")
            .unwrap();
        assert!(
            spans.iter().any(|span| span.category == Category::Property),
            "{spans:?}"
        );
        assert!(
            spans.iter().any(|span| span.category == Category::Number),
            "{spans:?}"
        );
    }

    #[test]
    fn highlight_is_deterministic() {
        let engine = engine();
        let text = "# Title\n\nSome *emphasis* and `code`.\n\n```json\n{\"a\": 1}\n```\n";
        let first = engine.highlight(Language::Markdown, text).unwrap();
        let second = engine.highlight(Language::Markdown, text).unwrap();
        assert_eq!(first, second);
    }

    #[test]
    fn markdown_emphasis_and_heading_are_highlighted() {
        let engine = engine();
        let found = categories(&engine, Language::Markdown, "# Heading\n\n*a* **b**\n");
        assert!(found.contains(&Category::MarkupHeading), "{found:?}");
        assert!(found.contains(&Category::MarkupEmphasis), "{found:?}");
    }

    #[test]
    fn markdown_code_fence_content_is_not_inline_highlighted() {
        let engine = engine();
        let text = "```\n*a* and `b`\n```\n";
        let found = categories(&engine, Language::Markdown, text);
        assert!(
            !found.contains(&Category::MarkupEmphasis),
            "fenced content must not be re-read as Markdown: {found:?}"
        );
        assert!(
            !found.contains(&Category::MarkupLink),
            "fenced content must not be re-read as Markdown: {found:?}"
        );
        // The whole fenced block is `@text.literal`, so its content is
        // `MarkupCode` (verbatim text), while the delimiters are punctuation.
        assert!(found.contains(&Category::MarkupCode), "{found:?}");
        assert!(found.contains(&Category::Punctuation), "{found:?}");
    }

    #[test]
    fn every_query_capture_is_audited() {
        let engine = engine();
        let compiled = [
            (Language::Json, &engine.json),
            (Language::Kotlin, &engine.kotlin),
            (Language::Markdown, &engine.markdown),
            (Language::Markdown, &engine.markdown_inline),
            (Language::Python, &engine.python),
            (Language::Rust, &engine.rust),
        ];
        for (language, compiled) in compiled {
            for name in compiled.config.names() {
                assert!(
                    is_explicitly_audited(name),
                    "capture {name} of {language} has no row in the capture audit table"
                );
            }
        }
    }

    #[test]
    fn merge_clips_inline_spans_against_block_spans() {
        let block = vec![
            Span {
                start_byte: 2,
                end_byte: 4,
                category: Category::MarkupHeading,
            },
            Span {
                start_byte: 7,
                end_byte: 9,
                category: Category::Punctuation,
            },
        ];
        let inline = vec![
            Span {
                start_byte: 0,
                end_byte: 6,
                category: Category::MarkupEmphasis,
            },
            Span {
                start_byte: 8,
                end_byte: 12,
                category: Category::MarkupLink,
            },
        ];
        let merged = merge(block, inline);
        assert_eq!(
            merged
                .iter()
                .map(|s| (s.start_byte, s.end_byte))
                .collect::<Vec<_>>(),
            vec![(0, 2), (2, 4), (4, 6), (7, 9), (9, 12)]
        );
    }
}
