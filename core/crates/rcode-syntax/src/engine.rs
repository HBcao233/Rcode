//! The syntax engine: grammars in, flat byte spans out.
//!
//! The full path ([`SyntaxEngine::highlight`]) parses the whole text and walks
//! the highlight query once. The incremental path ([`crate::SyntaxSession`])
//! reuses the same query walk over a byte range, so both paths share
//! [`collect_captures`] and [`spans_from_captures`] and cannot drift apart.
//!
//! `tree-sitter-highlight` is **not** used here: its public iterators always
//! parse the whole document with `old_tree = None`, so an incremental highlighter
//! cannot reuse the tree through them. The capture walk below reproduces its
//! single-layer semantics (last capture of a node wins, highlights nest and the
//! innermost category paints the source bytes); the property tests and the
//! snapshots compare the two implementations (ADR-0004 §8, T-0019 V3/V6).

use core::ops::Range;

use core::ops::ControlFlow;

use tree_sitter::{
    Language as Grammar, ParseOptions, ParseState, Parser, Query, QueryCursor, QueryCursorOptions,
    QueryCursorState, StreamingIterator, Tree, TreeCursor,
};

use crate::{CancelCheck, Category, Language, Span, SyntaxError, capture::category_for};

/// Vendored highlight queries (ADR-0004 §2). The query text is pinned with the
/// grammar version, so it is a compile-time constant, not a runtime asset.
const JSON_HIGHLIGHTS: &str = include_str!("../queries/json/highlights.scm");
const KOTLIN_HIGHLIGHTS: &str = include_str!("../queries/kotlin/highlights.scm");
const MARKDOWN_BLOCK_HIGHLIGHTS: &str = include_str!("../queries/markdown/highlights.scm");
const MARKDOWN_INLINE_HIGHLIGHTS: &str = include_str!("../queries/markdown_inline/highlights.scm");
const PYTHON_HIGHLIGHTS: &str = include_str!("../queries/python/highlights.scm");
const RUST_HIGHLIGHTS: &str = include_str!("../queries/rust/highlights.scm");

/// One painted capture after collapsing the captures of a single node.
///
/// Offsets are UTF-8 bytes relative to the highlighted text. `tree-sitter`
/// yields every capture of a node consecutively; the last one wins, exactly
/// like `tree-sitter-highlight` (`HighlightIter::next`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Capture {
    pub(crate) start_byte: u32,
    pub(crate) end_byte: u32,
    pub(crate) category: Category,
}

/// One compiled grammar: the query plus the category each capture paints.
pub(crate) struct Compiled {
    pub(crate) language: Language,
    pub(crate) grammar: Grammar,
    pub(crate) query: Query,
    /// `mapping[capture index]` is the category that capture paints, or `None`
    /// for captures that are deliberately not painted (ADR-0004 §8).
    pub(crate) mapping: Vec<Option<Category>>,
    /// Original query text; only the `tree-sitter-highlight` oracle needs it.
    #[cfg(test)]
    pub(crate) source: &'static str,
}

/// Everything the engine needs to highlight one language.
///
/// Building an engine compiles the queries (the expensive part); highlighting
/// reuses them and only allocates per-call parsers and cursors. The engine is
/// immutable and `Send + Sync`: T-0020 calls it from `Dispatchers.Default`.
pub struct SyntaxEngine {
    pub(crate) json: Compiled,
    pub(crate) kotlin: Compiled,
    pub(crate) markdown: Compiled,
    pub(crate) markdown_inline: Compiled,
    pub(crate) python: Compiled,
    pub(crate) rust: Compiled,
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
    /// offsets, or [`SyntaxError::ParseFailed`] if tree-sitter fails internally.
    /// Callers should degrade to "no highlighting for this pass" instead of
    /// blocking editing (ADR-0004 §7).
    pub fn highlight(&self, language: Language, text: &str) -> Result<Vec<Span>, SyntaxError> {
        self.highlight_cancellable(language, text, None)
    }

    /// Same as [`Self::highlight`], but stops early when `cancel` returns `true`.
    ///
    /// The check runs in tree-sitter's parse **and** query progress callbacks, so
    /// both phases of a large file are interruptible. A cancelled pass returns
    /// [`SyntaxError::Cancelled`] instead of partial spans; the caller keeps its
    /// previous state and may retry later.
    ///
    /// # Errors
    ///
    /// As [`Self::highlight`], plus [`SyntaxError::Cancelled`].
    pub fn highlight_cancellable(
        &self,
        language: Language,
        text: &str,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<Vec<Span>, SyntaxError> {
        let len = text.len();
        if len > u32::MAX as usize {
            return Err(SyntaxError::TextTooLarge { len });
        }
        if text.is_empty() {
            return Ok(Vec::new());
        }
        if language == Language::Markdown {
            return self.highlight_markdown(text, cancel);
        }
        let compiled = self.compiled(language);
        let tree = parse_document(&compiled.grammar, text, language, None, cancel)?;
        let captures = collect_captures(compiled, &tree, text, None, cancel)?;
        Ok(spans_from_captures(&captures))
    }

    /// The compiled query set of one non-Markdown language.
    pub(crate) fn compiled(&self, language: Language) -> &Compiled {
        match language {
            Language::Json => &self.json,
            Language::Kotlin => &self.kotlin,
            Language::Markdown => &self.markdown,
            Language::Python => &self.python,
            Language::Rust => &self.rust,
        }
    }

    /// Markdown needs two passes: the block grammar paints structure (heading
    /// text, fence markers, list markers, …) and the inline grammar paints
    /// emphasis/links/code spans inside each block-level inline node.
    ///
    /// Inline content is parsed per `inline` / `pipe_table_cell` node, not over
    /// the whole document, so fenced code blocks keep their raw content
    /// (`@none`, Q-T17-3) instead of being re-read as Markdown.
    fn highlight_markdown(
        &self,
        text: &str,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<Vec<Span>, SyntaxError> {
        let tree = parse_document(
            &self.markdown.grammar,
            text,
            Language::Markdown,
            None,
            cancel,
        )?;
        let blocks = collect_captures(&self.markdown, &tree, text, None, cancel)?;
        let block_spans = spans_from_captures(&blocks);
        let mut inline = Vec::new();
        for range in inline_ranges(&tree, text) {
            if let Some(source) = text.get(range.clone()) {
                let spans = inline_spans(&self.markdown_inline, source, cancel)?;
                let base = to_u32(range.start)?;
                inline.extend(spans.into_iter().map(|span| Span {
                    start_byte: span.start_byte + base,
                    end_byte: span.end_byte + base,
                    category: span.category,
                }));
            }
        }
        Ok(merge(block_spans, inline))
    }
}

/// Compile one query and build the capture-slot → category table.
fn compile(
    language: Language,
    grammar: Grammar,
    highlights_query: &'static str,
) -> Result<Compiled, SyntaxError> {
    let query = Query::new(&grammar, highlights_query)
        .map_err(|source| SyntaxError::Query { language, source })?;
    let mapping = query
        .capture_names()
        .iter()
        .map(|name| category_for(name))
        .collect();
    Ok(Compiled {
        language,
        grammar,
        query,
        mapping,
        #[cfg(test)]
        source: highlights_query,
    })
}

/// Parse `text`, optionally reusing a tree that already has the edits applied.
///
/// `cancel` is checked in tree-sitter's parse progress callback; when it trips,
/// the pass returns [`SyntaxError::Cancelled`] instead of a tree.
pub(crate) fn parse_document(
    grammar: &Grammar,
    text: &str,
    language: Language,
    old_tree: Option<&Tree>,
    cancel: Option<CancelCheck<'_>>,
) -> Result<Tree, SyntaxError> {
    let mut parser = Parser::new();
    parser
        .set_language(grammar)
        .map_err(|source| SyntaxError::Language { language, source })?;
    let mut progress = |_: &ParseState| {
        if cancel.is_some_and(|cancelled| cancelled()) {
            ControlFlow::Break(())
        } else {
            ControlFlow::Continue(())
        }
    };
    let options = ParseOptions::new().progress_callback(&mut progress);
    // The read callback must return the text **starting at the requested byte
    // offset**: tree-sitter asks for chunks while parsing, and returning the whole
    // text every time makes the parser read the same bytes forever.
    let bytes = text.as_bytes();
    let mut read = |offset: usize, _point: tree_sitter::Point| &bytes[offset.min(bytes.len())..];
    let parsed = parser.parse_with_options(&mut read, old_tree, Some(options));
    match parsed {
        Some(tree) => Ok(tree),
        None if cancel.is_some_and(|cancelled| cancelled()) => Err(SyntaxError::Cancelled),
        None => Err(SyntaxError::ParseFailed { language }),
    }
}

/// Walk the highlight query and return one [`Capture`] per painted node.
///
/// `range` restricts the walk to captures whose node intersects the range; a
/// node that only partly overlaps is returned whole, which is exactly what the
/// incremental path needs (a changed node is replaced as a unit). Passing
/// `None` walks the whole tree.
pub(crate) fn collect_captures(
    compiled: &Compiled,
    tree: &Tree,
    text: &str,
    range: Option<Range<u32>>,
    cancel: Option<CancelCheck<'_>>,
) -> Result<Vec<Capture>, SyntaxError> {
    let mut cursor = QueryCursor::new();
    if let Some(range) = range {
        if range.start >= range.end {
            return Ok(Vec::new());
        }
        cursor.set_byte_range(range.start as usize..range.end as usize);
    }
    let mut progress = |_: &QueryCursorState| {
        if cancel.is_some_and(|cancelled| cancelled()) {
            ControlFlow::Break(())
        } else {
            ControlFlow::Continue(())
        }
    };
    let options = QueryCursorOptions::new().progress_callback(&mut progress);
    let mut captures =
        cursor.captures_with_options(&compiled.query, tree.root_node(), text.as_bytes(), options);
    let mut out = Vec::new();
    captures.advance();
    while let Some((matched, index)) = captures.get() {
        let capture = matched.captures()[*index];
        let node = capture.node;
        let mut winner = compiled.mapping[capture.index as usize];
        // Captures of one node are consecutive and the last one wins
        // (`tree-sitter-highlight` keeps the final capture in its same-node loop).
        captures.advance();
        while let Some((next, next_index)) = captures.get() {
            let next_capture = next.captures()[*next_index];
            let next_node = next_capture.node;
            let next_winner = compiled.mapping[next_capture.index as usize];
            if next_node != node {
                break;
            }
            winner = next_winner;
            captures.advance();
        }
        if let Some(category) = winner {
            out.push(Capture {
                start_byte: to_u32(node.start_byte())?,
                end_byte: to_u32(node.end_byte())?,
                category,
            });
        }
    }
    if cancel.is_some_and(|cancelled| cancelled()) {
        return Err(SyntaxError::Cancelled);
    }
    Ok(out)
}

/// Highlight one Markdown inline block (a slice, not the whole document).
pub(crate) fn inline_spans(
    inline: &Compiled,
    source: &str,
    cancel: Option<CancelCheck<'_>>,
) -> Result<Vec<Span>, SyntaxError> {
    let tree = parse_document(&inline.grammar, source, inline.language, None, cancel)?;
    let captures = collect_captures(inline, &tree, source, None, cancel)?;
    Ok(spans_from_captures(&captures))
}

/// Byte ranges of the block tree nodes that own inline content.
///
/// These are the nodes the inline grammar should be run on. They are in
/// document order, so their spans concatenate without sorting.
pub(crate) fn inline_ranges(tree: &Tree, text: &str) -> Vec<Range<usize>> {
    let mut ranges = Vec::new();
    collect_inline_ranges(tree.walk(), text, &mut ranges);
    ranges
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

/// Turn the ordered capture list into the final span list.
///
/// This is a single-layer reproduction of `tree-sitter-highlight`'s event
/// iterator: a capture starts a highlight, a later capture that starts beyond
/// the open highlight's end closes it first, nested captures paint only the
/// bytes they cover, and source outside every highlight produces no span. The
/// result keeps the [`Span`] invariants (strictly ascending, non-overlapping).
pub(crate) fn spans_from_captures(captures: &[Capture]) -> Vec<Span> {
    let mut spans = Vec::new();
    // Open highlights, innermost last. Only the end offset matters for the
    // span output, the category is the one that was started.
    let mut stack: Vec<Capture> = Vec::new();
    let mut byte_offset = 0usize;
    let mut pending: Option<Event> = None;
    let mut index = 0usize;

    fn source(spans: &mut Vec<Span>, stack: &[Capture], start: usize, end: usize) {
        if start < end
            && let Some(top) = stack.last()
        {
            spans.push(Span {
                start_byte: start as u32,
                end_byte: end as u32,
                category: top.category,
            });
        }
    }

    loop {
        if let Some(event) = pending.take() {
            match event {
                Event::Start(capture) => stack.push(capture),
                Event::End => {
                    stack.pop();
                }
            }
            continue;
        }

        let next = captures.get(index).copied();
        match (stack.last().copied(), next) {
            (Some(top), Some(next)) if top.end_byte as usize <= next.start_byte as usize => {
                // Close the open highlight before starting the next one.
                let end = top.end_byte as usize;
                if byte_offset < end {
                    source(&mut spans, &stack, byte_offset, end);
                    byte_offset = end;
                }
                pending = Some(Event::End);
            }
            (Some(_), Some(next)) => {
                index += 1;
                let start = next.start_byte as usize;
                if byte_offset < start {
                    source(&mut spans, &stack, byte_offset, start);
                    byte_offset = start;
                }
                pending = Some(Event::Start(next));
            }
            (Some(top), None) => {
                let end = top.end_byte as usize;
                if byte_offset < end {
                    source(&mut spans, &stack, byte_offset, end);
                    byte_offset = end;
                }
                pending = Some(Event::End);
            }
            (None, Some(next)) => {
                index += 1;
                let start = next.start_byte as usize;
                if byte_offset < start {
                    // Nothing is highlighted here: no span.
                    byte_offset = start;
                }
                pending = Some(Event::Start(next));
            }
            (None, None) => break,
        }
    }
    spans
}

/// Events of the single-layer highlight walk. `Source` events are emitted
/// directly (they are only needed for span output, not for the stack).
enum Event {
    Start(Capture),
    End,
}

/// Combine block spans with inline spans, letting block structure win.
///
/// Block spans are non-overlapping and sorted; inline spans are cut against
/// them, so the result keeps the [`Span`] invariants (strictly ascending,
/// non-overlapping).
pub(crate) fn merge(block: Vec<Span>, inline: Vec<Span>) -> Vec<Span> {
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

pub(crate) fn to_u32(value: usize) -> Result<u32, SyntaxError> {
    u32::try_from(value).map_err(|_| SyntaxError::TextTooLarge { len: value })
}

#[cfg(test)]
mod tests;
