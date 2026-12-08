//! Incremental highlighting: one session per open document.
//!
//! A [`SyntaxSession`] owns the `tree-sitter` tree of one document and a cache
//! of the captures that were painted for it. The caller applies an edit to its
//! text first, then describes the same edit with [`TextEdit`] and calls
//! [`SyntaxSession::edit`]; [`SyntaxSession::highlight`] reparses only the
//! changed part of the tree (through the old tree) and re-queries only the byte
//! ranges whose syntax changed.
//!
//! ```text
//! buffer applies the edit -> session.edit(TextEdit) -> session.highlight(new_text)
//! ```
//!
//! Units: every offset is a **UTF-8 byte offset** into the document; positions
//! are `tree_sitter::Point` (row, and *byte* column within the row).
//!
//! The session is `Send` but not `Sync` (`tree_sitter::Tree` is not `Sync`):
//! one session per document, used serially by its owner (T-0020 runs it on
//! `Dispatchers.Default`, one document per coroutine).

use core::ops::Range;
use std::sync::Arc;

use tree_sitter::{InputEdit, Point, Tree};

use crate::engine::{
    Capture, collect_captures, inline_ranges, inline_spans, merge, parse_document,
    spans_from_captures,
};
use crate::{CancelCheck, Language, Span, SyntaxEngine, SyntaxError};

/// One edit that the caller has **already applied** to the document text.
///
/// All offsets are UTF-8 bytes, positions are `tree_sitter::Point`. `start_*`
/// describes the same position in the old and the new text; `old_end_*` is the
/// end of the replaced range in the old text and `new_end_*` the end of the
/// inserted text in the new text.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TextEdit {
    /// Start of the edit, in the old and new text.
    pub start_byte: u32,
    /// End of the replaced range in the old text.
    pub old_end_byte: u32,
    /// End of the inserted range in the new text.
    pub new_end_byte: u32,
    /// Position of `start_byte`.
    pub start_position: Point,
    /// Position of `old_end_byte` in the old text.
    pub old_end_position: Point,
    /// Position of `new_end_byte` in the new text.
    pub new_end_position: Point,
}

/// How much work the last [`SyntaxSession::highlight`] call actually did.
///
/// Byte counts are UTF-8 bytes of the document. They are the input of the
/// "incremental highlighting must not re-query the whole document" test
/// (Q-T19-6): outside the first call and a document-wide change, `queried_bytes`
/// is far below the document size while `reused_spans` is nonzero.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct HighlightStats {
    /// Bytes covered by `Tree::changed_ranges` after the incremental parse.
    ///
    /// This is the tree-level work: the syntax actually changed there. Equal to
    /// the text length for the first (full) parse.
    pub reparsed_bytes: u64,
    /// Bytes fed to a query cursor (`QueryCursor::set_byte_range`).
    ///
    /// This is the highlight-level work: the dirty ranges of the document, plus
    /// the Markdown inline blocks that had to be re-highlighted. Equal to the
    /// text length for the first (full) parse.
    pub queried_bytes: u64,
    /// Number of byte ranges that were re-queried (plus re-highlighted inline
    /// blocks for Markdown).
    pub rehighlighted_ranges: u32,
    /// Cached painted captures that were kept as-is (plus reused Markdown
    /// inline blocks).
    pub reused_spans: u32,
}

/// A Markdown inline block (`inline` / `pipe_table_cell`) and its spans.
struct InlineBlock {
    start_byte: u32,
    end_byte: u32,
    spans: Vec<Span>,
}

/// Incremental highlight state for one document.
pub struct SyntaxSession {
    engine: Arc<SyntaxEngine>,
    language: Language,
    tree: Option<Tree>,
    /// Painted captures of the whole document, in query order (the Markdown
    /// block layer for Markdown).
    captures: Vec<Capture>,
    /// Markdown inline blocks, in document order; empty for other languages.
    inline: Vec<InlineBlock>,
    spans: Vec<Span>,
    /// Length implied by the edits, or `None` before the first highlight has
    /// established the document.
    text_len: Option<u32>,
    /// Byte ranges (new coordinates) that must be re-queried: the edit ranges
    /// of all pending edits, with the captures they touched.
    dirty: Vec<Range<u32>>,
    /// Whether an edit happened since the last [`SyntaxSession::highlight`].
    edited: bool,
    stats: HighlightStats,
}

impl SyntaxSession {
    /// Create a session for `language`, compiling a private engine.
    ///
    /// Compiling the queries is the expensive part; production code should
    /// build one [`SyntaxEngine`] at start-up and use
    /// [`SyntaxSession::with_engine`] for every document.
    ///
    /// # Errors
    ///
    /// Whatever [`SyntaxEngine::new`] returns.
    pub fn new(language: Language) -> Result<Self, SyntaxError> {
        Ok(Self::with_engine(Arc::new(SyntaxEngine::new()?), language))
    }

    /// Create a session that shares `engine`.
    #[must_use]
    pub fn with_engine(engine: Arc<SyntaxEngine>, language: Language) -> Self {
        Self {
            engine,
            language,
            tree: None,
            captures: Vec::new(),
            inline: Vec::new(),
            spans: Vec::new(),
            text_len: None,
            dirty: Vec::new(),
            edited: false,
            stats: HighlightStats::default(),
        }
    }

    /// The language this session highlights.
    #[must_use]
    pub const fn language(&self) -> Language {
        self.language
    }

    /// Apply one edit to the incremental tree.
    ///
    /// The caller must already have applied the same edit to its text. This
    /// call does no parsing: it only records the edit on the tree and
    /// invalidates the cached captures it touches, so several edits can be
    /// coalesced before the next [`SyntaxSession::highlight`].
    ///
    /// The first [`SyntaxSession::highlight`] establishes the document length;
    /// an edit before that call cannot be validated and is rejected.
    ///
    /// # Errors
    ///
    /// [`SyntaxError::InvalidEdit`] if the offsets are inverted or reach past
    /// the end of the document the session knows about. An invalid edit is
    /// rejected without changing any state.
    pub fn edit(&mut self, edit: TextEdit) -> Result<(), SyntaxError> {
        let Some(text_len) = self.text_len else {
            return Err(SyntaxError::InvalidEdit {
                reason: "call highlight once before the first edit",
            });
        };
        self.validate(&edit, text_len)?;

        if let Some(tree) = self.tree.as_mut() {
            tree.edit(&InputEdit {
                start_byte: edit.start_byte as usize,
                old_end_byte: edit.old_end_byte as usize,
                new_end_byte: edit.new_end_byte as usize,
                start_position: edit.start_position,
                old_end_position: edit.old_end_position,
                new_end_position: edit.new_end_position,
            });
        }

        // Dirty ranges are in the new coordinates as well.
        let mut dirty = Vec::with_capacity(self.dirty.len() + 1);
        for range in self.dirty.drain(..) {
            if let Some(mapped) =
                transform_range(range, edit.start_byte, edit.old_end_byte, edit.new_end_byte)
            {
                dirty.push(mapped);
            }
        }
        dirty.push(edit.start_byte..edit.new_end_byte);

        // Keep the caches in the new coordinates: drop what the edit touched,
        // shift what comes after it. A dropped capture contributes its new
        // extent to the dirty set, so the node is re-queried even when the edit
        // itself has no bytes in the new text (a pure deletion).
        let mut kept = Vec::with_capacity(self.captures.len());
        for capture in self.captures.drain(..) {
            let range = capture.start_byte..capture.end_byte;
            match transform(
                capture.start_byte,
                capture.end_byte,
                edit.start_byte,
                edit.old_end_byte,
                edit.new_end_byte,
            ) {
                Some((start_byte, end_byte)) => kept.push(Capture {
                    start_byte,
                    end_byte,
                    category: capture.category,
                }),
                None => {
                    if let Some(mapped) = transform_range(
                        range,
                        edit.start_byte,
                        edit.old_end_byte,
                        edit.new_end_byte,
                    ) {
                        dirty.push(mapped);
                    }
                }
            }
        }
        self.captures = kept;

        let mut blocks = Vec::with_capacity(self.inline.len());
        for block in self.inline.drain(..) {
            let range = block.start_byte..block.end_byte;
            if let Some((start_byte, end_byte)) = transform(
                block.start_byte,
                block.end_byte,
                edit.start_byte,
                edit.old_end_byte,
                edit.new_end_byte,
            ) {
                blocks.push(block_with(block, start_byte, end_byte));
            } else if let Some(mapped) =
                transform_range(range, edit.start_byte, edit.old_end_byte, edit.new_end_byte)
            {
                dirty.push(mapped);
            }
        }
        self.inline = blocks;
        self.dirty = dirty;

        let new_len = u64::from(text_len) - u64::from(edit.old_end_byte - edit.start_byte)
            + u64::from(edit.new_end_byte - edit.start_byte);
        self.text_len = Some(new_len as u32);
        self.edited = true;
        Ok(())
    }

    /// Update the tree, the span cache and return the spans of `text`.
    ///
    /// The first call (or the first call after [`SyntaxSession::reset`]) parses
    /// and highlights the whole text. Later calls reuse the tree, reparse only
    /// the changed part and re-query only the dirty byte ranges; unchanged
    /// spans are reused. Calling it again without an edit returns the cached
    /// spans and does no work.
    ///
    /// # Errors
    ///
    /// [`SyntaxError::TextTooLarge`], [`SyntaxError::LengthMismatch`] if `text`
    /// does not have the length implied by the edits applied since the last
    /// call, [`SyntaxError::ParseFailed`] or [`SyntaxError::Query`]-class
    /// failures. On error the session stays usable: any partially built
    /// incremental state is dropped and the next `highlight` is a full pass, so
    /// the caller can degrade to "no highlighting for this pass" and retry.
    pub fn highlight(&mut self, text: &str) -> Result<&[Span], SyntaxError> {
        self.highlight_cancellable(text, None)
    }

    /// Same as [`Self::highlight`], but stops early when `cancel` returns `true`.
    ///
    /// The check runs in tree-sitter's parse and query progress callbacks, so a
    /// cancelled pass returns [`SyntaxError::Cancelled`] quickly instead of
    /// finishing a multi-second parse. A cancelled pass never installs its
    /// partial tree or spans: the session drops its incremental state and the
    /// next call is a correct full pass, which is what the app relies on when a
    /// tab is switched away (ADR-0005 §4).
    ///
    /// # Errors
    ///
    /// As [`Self::highlight`], plus [`SyntaxError::Cancelled`].
    pub fn highlight_cancellable(
        &mut self,
        text: &str,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<&[Span], SyntaxError> {
        let len = text.len();
        if len > u32::MAX as usize {
            return Err(SyntaxError::TextTooLarge { len });
        }
        let len = len as u32;
        match self.text_len {
            Some(expected) if expected != len => {
                return Err(SyntaxError::LengthMismatch {
                    expected,
                    actual: len,
                });
            }
            Some(_) => {}
            None => self.text_len = Some(len),
        }
        if self.tree.is_some() && !self.edited {
            self.stats = HighlightStats::default();
            return Ok(&self.spans);
        }
        if self.tree.is_none() {
            self.full_highlight(text, cancel)?;
        } else {
            self.incremental_highlight(text, cancel)?;
        }
        Ok(&self.spans)
    }

    /// Work done by the last [`SyntaxSession::highlight`] call.
    #[must_use]
    pub const fn stats(&self) -> HighlightStats {
        self.stats
    }

    /// The spans of the last successful [`SyntaxSession::highlight`] call.
    ///
    /// This is a read-only accessor: it never parses, never re-queries and never
    /// changes [`SyntaxSession::stats`]. Before the first `highlight` (and after
    /// [`SyntaxSession::reset`]) it returns an empty slice; after an error it
    /// returns whatever the last complete pass produced (an error may have dropped
    /// the cache, in which case the slice is empty as well).
    ///
    /// The offsets are UTF-8 bytes relative to the text of that last `highlight`
    /// call, with the same invariants as [`SyntaxEngine::highlight`].
    #[must_use]
    pub fn spans(&self) -> &[Span] {
        &self.spans
    }

    /// Drop the tree and every cache; the next [`SyntaxSession::highlight`]
    /// highlights the whole text again.
    ///
    /// The document length is kept, so edits may continue to be validated
    /// against it.
    pub fn reset(&mut self) {
        self.tree = None;
        self.captures.clear();
        self.inline.clear();
        self.spans.clear();
        self.dirty.clear();
        self.edited = true;
        self.stats = HighlightStats::default();
    }

    fn validate(&self, edit: &TextEdit, text_len: u32) -> Result<(), SyntaxError> {
        let invalid = |reason: &'static str| SyntaxError::InvalidEdit { reason };
        if edit.start_byte > edit.old_end_byte {
            return Err(invalid("start_byte is after old_end_byte"));
        }
        if edit.start_byte > edit.new_end_byte {
            return Err(invalid("start_byte is after new_end_byte"));
        }
        if edit.old_end_byte > text_len {
            return Err(invalid("old_end_byte is past the end of the text"));
        }
        if edit.old_end_position < edit.start_position {
            return Err(invalid("old_end_position is before start_position"));
        }
        if edit.new_end_position < edit.start_position {
            return Err(invalid("new_end_position is before start_position"));
        }
        let new_len = u64::from(text_len) - u64::from(edit.old_end_byte - edit.start_byte)
            + u64::from(edit.new_end_byte - edit.start_byte);
        if new_len > u64::from(u32::MAX) {
            return Err(invalid(
                "the edit would push the text past the u32 offset limit",
            ));
        }
        Ok(())
    }

    fn full_highlight(
        &mut self,
        text: &str,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<(), SyntaxError> {
        let len = text.len();
        let tree = parse_document(self.grammar(), text, self.language, None, cancel)?;
        let captures = collect_captures(self.compiled(), &tree, text, None, cancel)?;
        let mut queried_bytes = len as u64;
        let mut ranges = 1;
        let mut blocks = Vec::new();
        let spans = if self.language == Language::Markdown {
            let block_spans = spans_from_captures(&captures);
            for range in inline_ranges(&tree, text) {
                if let Some(source) = text.get(range.clone()) {
                    queried_bytes += source.len() as u64;
                    ranges += 1;
                    let spans = inline_spans(self.inline_compiled(), source, cancel)?;
                    let base = range.start as u32;
                    blocks.push(InlineBlock {
                        start_byte: base,
                        end_byte: range.end as u32,
                        spans: shift(&spans, base),
                    });
                }
            }
            merge(block_spans, flatten(&blocks))
        } else {
            spans_from_captures(&captures)
        };
        self.stats = HighlightStats {
            reparsed_bytes: len as u64,
            queried_bytes,
            rehighlighted_ranges: ranges,
            reused_spans: 0,
        };
        self.tree = Some(tree);
        self.captures = captures;
        self.inline = blocks;
        self.spans = spans;
        self.dirty.clear();
        self.edited = false;
        Ok(())
    }

    fn incremental_highlight(
        &mut self,
        text: &str,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<(), SyntaxError> {
        let Some(old_tree) = self.tree.take() else {
            // `incremental_highlight` is only called when a tree is present.
            return Err(SyntaxError::ParseFailed {
                language: self.language,
            });
        };
        match self.incremental_with_tree(text, old_tree, cancel) {
            Ok(()) => Ok(()),
            Err(error) => {
                // The caches are moved out of `self` while the new state is
                // built. On failure they cannot be restored reliably, so drop
                // everything: the next highlight is a correct full pass.
                self.tree = None;
                self.captures.clear();
                self.inline.clear();
                self.spans.clear();
                self.dirty.clear();
                self.edited = true;
                self.stats = HighlightStats::default();
                Err(error)
            }
        }
    }

    fn incremental_with_tree(
        &mut self,
        text: &str,
        old_tree: Tree,
        cancel: Option<CancelCheck<'_>>,
    ) -> Result<(), SyntaxError> {
        let new_tree =
            parse_document(self.grammar(), text, self.language, Some(&old_tree), cancel)?;
        if new_tree.root_node().has_error() {
            // Tree-sitter's error recovery is not guaranteed to build the same
            // tree as a full parse (reused subtrees change which recovery path
            // runs), so the "incremental == full" contract would break on any
            // broken document. Consistency wins: highlight the whole text.
            return self.full_highlight(text, cancel);
        }
        // The Rust binding forwards `(self, other)` straight to C's
        // `ts_tree_get_changed_ranges(old_tree, new_tree)`, so the method must
        // be called on the **old** tree with the new tree as the argument.
        let changed: Vec<Range<u32>> = old_tree
            .changed_ranges(&new_tree)
            .map(|range| range.start_byte as u32..range.end_byte as u32)
            .collect();
        let reparsed_bytes: u64 = changed.iter().map(|range| span_len(range) as u64).sum();

        // The query set starts from the edits and the tree diff, grown to whole
        // lines. It then grows again to the full extent of every capture the
        // query finds: a changed node (a comment swallowing the rest of the
        // file, a string that grows) must be re-queried *whole*, otherwise its
        // stale painted children outside the original dirty range would be kept.
        let mut initial = self.dirty.clone();
        initial.extend(changed);
        let mut dirty = normalize_ranges(&mut initial, text);

        let mut fresh = Vec::new();
        let mut queried_bytes = 0u64;
        let mut ranges = 0u32;
        let mut iterations = 0usize;
        loop {
            fresh.clear();
            for range in &dirty {
                queried_bytes += span_len(range) as u64;
                ranges += 1;
                fresh.extend(collect_captures(
                    self.compiled(),
                    &new_tree,
                    text,
                    Some(range.clone()),
                    cancel,
                )?);
            }
            let mut expanded = dirty.clone();
            for capture in &fresh {
                let contained = dirty.iter().any(|range| {
                    range.start <= capture.start_byte && capture.end_byte <= range.end
                });
                if !contained {
                    expanded.push(capture.start_byte..capture.end_byte);
                }
            }
            let merged = merge_only(&mut expanded, text.len() as u32);
            if merged == dirty {
                break;
            }
            dirty = merged;
            iterations += 1;
            if iterations.is_multiple_of(32) {
                // Pathological growth: correctness first, query everything.
                dirty = if text.is_empty() {
                    Vec::new()
                } else {
                    std::iter::once(0..text.len() as u32).collect()
                };
            }
        }

        let mut kept = Vec::with_capacity(self.captures.len());
        let mut reused_spans = 0u32;
        for capture in self.captures.drain(..) {
            if dirty
                .iter()
                .any(|range| intersects(range, capture.start_byte, capture.end_byte))
            {
                continue;
            }
            reused_spans += 1;
            kept.push(capture);
        }
        kept.extend(fresh);
        kept.sort_by_key(|capture| capture.start_byte);

        let mut blocks = Vec::new();
        let spans = if self.language == Language::Markdown {
            let mut cached = std::mem::take(&mut self.inline);
            for range in inline_ranges(&new_tree, text) {
                let start_byte = range.start as u32;
                let end_byte = range.end as u32;
                let reusable = cached.iter().position(|block| {
                    block.start_byte == start_byte
                        && block.end_byte == end_byte
                        && !dirty
                            .iter()
                            .any(|dirty| intersects(dirty, start_byte, end_byte))
                });
                if let Some(index) = reusable {
                    let block = cached.swap_remove(index);
                    reused_spans += 1;
                    blocks.push(block);
                    continue;
                }
                let Some(source) = text.get(range.clone()) else {
                    continue;
                };
                queried_bytes += source.len() as u64;
                ranges += 1;
                blocks.push(InlineBlock {
                    start_byte,
                    end_byte,
                    spans: shift(
                        &inline_spans(self.inline_compiled(), source, cancel)?,
                        start_byte,
                    ),
                });
            }
            blocks.sort_by_key(|block| block.start_byte);
            merge(spans_from_captures(&kept), flatten(&blocks))
        } else {
            spans_from_captures(&kept)
        };

        self.stats = HighlightStats {
            reparsed_bytes,
            queried_bytes,
            rehighlighted_ranges: ranges,
            reused_spans,
        };
        self.tree = Some(new_tree);
        self.captures = kept;
        self.inline = blocks;
        self.spans = spans;
        self.dirty.clear();
        self.edited = false;
        Ok(())
    }

    fn compiled(&self) -> &crate::engine::Compiled {
        self.engine.compiled(self.language)
    }

    fn inline_compiled(&self) -> &crate::engine::Compiled {
        &self.engine.markdown_inline
    }

    fn grammar(&self) -> &tree_sitter::Language {
        &self.compiled().grammar
    }
}

/// Map one cached byte range through an edit.
///
/// Returns `None` when the range overlaps the replaced text: the caller drops
/// it and lets the dirty range re-query its node. A range that only touches the
/// edit boundary is kept (an insertion at `old_end` shifts it, an insertion at
/// `start` leaves it alone).
fn transform(
    start: u32,
    end: u32,
    edit_start: u32,
    edit_old_end: u32,
    edit_new_end: u32,
) -> Option<(u32, u32)> {
    if end <= edit_start {
        return Some((start, end));
    }
    if start >= edit_old_end {
        let delta = i64::from(edit_new_end) - i64::from(edit_old_end);
        return Some((
            (i64::from(start) + delta) as u32,
            (i64::from(end) + delta) as u32,
        ));
    }
    None
}

/// Map a dirty range through an edit, widening it when it straddles the edit.
fn transform_range(
    range: Range<u32>,
    edit_start: u32,
    edit_old_end: u32,
    edit_new_end: u32,
) -> Option<Range<u32>> {
    if range.end <= edit_start {
        return Some(range);
    }
    if range.start >= edit_old_end {
        let delta = i64::from(edit_new_end) - i64::from(edit_old_end);
        return Some(
            (i64::from(range.start) + delta) as u32..(i64::from(range.end) + delta) as u32,
        );
    }
    let end = if range.end >= edit_old_end {
        let delta = i64::from(edit_new_end) - i64::from(edit_old_end);
        (i64::from(range.end) + delta) as u32
    } else {
        edit_new_end
    };
    let start = range.start.min(edit_start);
    Some(start..end.max(edit_new_end))
}

/// Grow a dirty range to whole lines.
///
/// Edits often change how the *rest of the line* is parsed (deleting a quote
/// turns the following text into a comment, removing a `*/` extends a comment to
/// the end of the line), and a range query only returns nodes that intersect the
/// range. Whole-line dirty ranges keep those neighbours in the query; the
/// property tests in `session/tests.rs` are the evidence that this is enough
/// (Q-T19-5).
fn expand_to_lines(range: Range<u32>, text: &str) -> Range<u32> {
    let bytes = text.as_bytes();
    let start = (range.start as usize).min(bytes.len());
    let end = (range.end as usize).min(bytes.len());
    let line_start = bytes[..start]
        .iter()
        .rposition(|byte| *byte == b'\n')
        .map_or(0, |index| index + 1);
    let line_end = bytes[end..]
        .iter()
        .position(|byte| *byte == b'\n')
        .map_or(bytes.len(), |index| end + index + 1);
    line_start as u32..line_end as u32
}

fn block_with(mut block: InlineBlock, start_byte: u32, end_byte: u32) -> InlineBlock {
    let delta = i64::from(start_byte) - i64::from(block.start_byte);
    block.start_byte = start_byte;
    block.end_byte = end_byte;
    if delta != 0 {
        for span in &mut block.spans {
            span.start_byte = (i64::from(span.start_byte) + delta) as u32;
            span.end_byte = (i64::from(span.end_byte) + delta) as u32;
        }
    }
    block
}

fn shift(spans: &[Span], base: u32) -> Vec<Span> {
    spans
        .iter()
        .map(|span| Span {
            start_byte: span.start_byte + base,
            end_byte: span.end_byte + base,
            category: span.category,
        })
        .collect()
}

fn flatten(blocks: &[InlineBlock]) -> Vec<Span> {
    let total: usize = blocks.iter().map(|block| block.spans.len()).sum();
    let mut out = Vec::with_capacity(total);
    for block in blocks {
        out.extend_from_slice(&block.spans);
    }
    out
}

fn intersects(range: &Range<u32>, start: u32, end: u32) -> bool {
    start < range.end && range.start < end
}

fn span_len(range: &Range<u32>) -> u32 {
    range.end - range.start
}

/// Sort, merge overlapping/adjacent ranges and clamp them to `len`.
fn merge_only(ranges: &mut Vec<Range<u32>>, len: u32) -> Vec<Range<u32>> {
    for range in ranges.iter_mut() {
        range.start = range.start.min(len);
        range.end = range.end.min(len);
    }
    ranges.retain(|range| range.start < range.end);
    ranges.sort_by_key(|range| range.start);
    let mut merged: Vec<Range<u32>> = Vec::with_capacity(ranges.len());
    for range in ranges.drain(..) {
        match merged.last_mut() {
            Some(last) if range.start <= last.end => last.end = last.end.max(range.end),
            _ => merged.push(range),
        }
    }
    merged
}

/// The first dirty set: whole lines, widened by one byte on each side.
///
/// A node that merely *touches* the edit (a comment ending exactly at an
/// insertion point, a node starting at the deleted seam) may have absorbed the
/// new or removed bytes, and a range query only returns a node when it
/// intersects the range by at least one byte. A zero-length range (a pure
/// deletion) is therefore widened the same way.
fn normalize_ranges(ranges: &mut Vec<Range<u32>>, text: &str) -> Vec<Range<u32>> {
    let len = text.len() as u32;
    let mut widened: Vec<Range<u32>> = Vec::with_capacity(ranges.len());
    for range in ranges.drain(..) {
        let range = expand_to_lines(range, text);
        let start = range.start.min(len);
        let end = range.end.min(len);
        widened.push(start.saturating_sub(1)..(end + 1).min(len));
    }
    merge_only(&mut widened, len)
}

#[cfg(test)]
mod tests;
