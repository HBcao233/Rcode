//! Editing session for the M1 editor, backed by `rcode-buffer` (rope text).
//!
//! The document text lives in a [`TextBuffer`], so viewport, line and offset
//! queries are `O(log n)` instead of scanning the whole text. All offsets exposed
//! through this module are **UTF-8 byte offsets** unless the name or
//! documentation says otherwise.
//!
//! The session is the authoritative owner of text, caret and selection. Kotlin
//! only caches the viewport returned by [`EditorSession::viewport`] for rendering,
//! selection included.
//!
//! # Selection
//!
//! The selection is two byte offsets: an anchor and the focus, where the focus is
//! always the caret returned by [`EditorSession::cursor`]. Only the normalized
//! range `min(anchor, focus)..max(anchor, focus)` is exposed; an empty range means
//! "no selection". Endpoints are clamped to the document and snapped down to a
//! character boundary, and moving the selection never changes the version or the
//! undo history.
//!
//! Caret-relative edits ([`EditorSession::insert_text`],
//! [`EditorSession::delete_backward`], [`EditorSession::delete_forward`]) replace a
//! non-empty selection in one undo group. Explicit-range edits
//! ([`EditorSession::replace_range`], [`EditorSession::delete_range`]) act only on
//! the range the caller passed and collapse the selection afterwards.
//!
//! # Lifecycle
//!
//! One session holds one document (M1). [`EditorSession::new`] starts an empty
//! untitled document; [`EditorSession::open`] replaces it with the decoded bytes
//! of a file, clearing undo history and moving the caret to offset 0. Opening is
//! not an edit, but it does increment the version.
//!
//! # Batch line access
//!
//! [`EditorSession::viewport`] is the only way to read lines: one call returns
//! all visible lines, their start offsets and the caret in one snapshot, so
//! Kotlin never loops per line or per character. `first_line` is clamped to the
//! document and `max_lines` to `1..=10000`; line text excludes the terminator;
//! `version` identifies the snapshot the lines and caret belong to. Prefetching
//! widens the requested range instead of making additional calls.

#[cfg(test)]
mod tests;

use std::fmt;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Instant;

use rcode_buffer::{BufferError, History, TextBuffer, VisualIndex};
use rcode_fs::codec;
use rcode_syntax::{SyntaxEngine, SyntaxError, SyntaxSession, TextEdit as SyntaxTextEdit};

use crate::syntax::{HighlightRefresh, HighlightSpan, MAX_WINDOW_SPANS, SyntaxLanguage};

/// Upper bound for one viewport request, so a bad caller cannot allocate without limit.
const MAX_VIEWPORT_LINES: u32 = 10_000;

/// Upper bound for the queued syntax edits of one document.
///
/// A long parse may take seconds while the user keeps typing; beyond this many
/// edits the queue is dropped and the generation is bumped, so the next refresh
/// simply highlights the newest text in full instead of replaying thousands of
/// edits. The cap only bounds memory, not correctness.
const MAX_PENDING_SYNTAX_EDITS: usize = 4_096;

/// Errors returned by editing-session operations.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum EditorError {
    /// An index was past the end of the document.
    ///
    /// `offset` and `len` are expressed in the unit of the failing argument:
    /// bytes for byte-based methods, chars for [`TextBuffer::char_to_byte`],
    /// UTF-16 code units for [`TextBuffer::utf16_to_byte`].
    #[error("offset {offset} is out of bounds for length {len}")]
    OutOfBounds {
        /// Rejected index.
        offset: u32,
        /// Document length in the same unit as `offset`.
        len: u32,
    },
    /// A byte offset fell inside a multi-byte UTF-8 sequence.
    #[error("byte offset {offset} is not on a UTF-8 character boundary")]
    NotCharBoundary {
        /// Rejected byte offset.
        offset: u32,
    },
    /// A byte range had `start > end`.
    #[error("byte range {start}..{end} is invalid")]
    InvalidRange {
        /// Range start in bytes.
        start: u32,
        /// Range end in bytes (exclusive).
        end: u32,
    },
    /// A line index was not in `0..line_count`.
    #[error("line {line} is out of bounds for a document with {line_count} lines")]
    LineOutOfBounds {
        /// Rejected zero-based line index.
        line: u32,
        /// Number of lines in the document (always at least 1).
        line_count: u32,
    },
    /// The bytes passed to [`EditorSession::open`] are not valid UTF-8.
    #[error("input is not valid UTF-8 at byte offset {offset}")]
    NotUtf8 {
        /// Byte offset in the **original** input (BOM included) of the first
        /// byte that does not start a valid UTF-8 sequence.
        offset: u32,
    },
    /// The bytes passed to [`EditorSession::open`] are UTF-16/UTF-32 or binary.
    #[error("unsupported encoding: {kind}")]
    UnsupportedEncoding {
        /// What was detected.
        kind: UnsupportedEncodingKind,
    },
}

impl From<BufferError> for EditorError {
    fn from(error: BufferError) -> Self {
        match error {
            BufferError::OutOfBounds { offset, len } => EditorError::OutOfBounds {
                offset: to_u32(offset),
                len: to_u32(len),
            },
            BufferError::NotCharBoundary { offset } => EditorError::NotCharBoundary {
                offset: to_u32(offset),
            },
            BufferError::InvalidRange { start, end } => EditorError::InvalidRange {
                start: to_u32(start),
                end: to_u32(end),
            },
            BufferError::LineOutOfBounds { line, line_count } => EditorError::LineOutOfBounds {
                line: to_u32(line),
                line_count: to_u32(line_count),
            },
        }
    }
}

impl From<codec::CodecError> for EditorError {
    fn from(error: codec::CodecError) -> Self {
        match error {
            codec::CodecError::NotUtf8 { offset } => EditorError::NotUtf8 {
                offset: to_u32(offset),
            },
            codec::CodecError::UnsupportedEncoding { kind } => {
                EditorError::UnsupportedEncoding { kind: kind.into() }
            }
        }
    }
}

/// Why [`EditorSession::open`] rejected text that is not UTF-8.
///
/// FFI mirror of [`rcode_fs::codec::UnsupportedKind`]; the offsets index the
/// original input bytes, BOM included (same unit as `codec::decode`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum UnsupportedEncodingKind {
    /// Input starts with a UTF-16 little-endian BOM (`FF FE`).
    Utf16Le,
    /// Input starts with a UTF-16 big-endian BOM (`FE FF`).
    Utf16Be,
    /// Input starts with a UTF-32 little-endian BOM (`FF FE 00 00`).
    Utf32Le,
    /// Input starts with a UTF-32 big-endian BOM (`00 00 FE FF`).
    Utf32Be,
    /// Input contains a `NUL` byte (`U+0000`), typical of binary files.
    Binary {
        /// Byte offset of the first `NUL` in the original input.
        nul_offset: u32,
    },
}

// Hand-written so `EditorError`'s message never depends on how the codec formats
// its own errors; this is display text for the FFI type only.
impl fmt::Display for UnsupportedEncodingKind {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Utf16Le => formatter.write_str("UTF-16 little-endian text"),
            Self::Utf16Be => formatter.write_str("UTF-16 big-endian text"),
            Self::Utf32Le => formatter.write_str("UTF-32 little-endian text"),
            Self::Utf32Be => formatter.write_str("UTF-32 big-endian text"),
            Self::Binary { nul_offset } => {
                write!(formatter, "binary data (NUL byte at offset {nul_offset})")
            }
        }
    }
}

impl From<codec::UnsupportedKind> for UnsupportedEncodingKind {
    fn from(kind: codec::UnsupportedKind) -> Self {
        match kind {
            codec::UnsupportedKind::Utf16Le => Self::Utf16Le,
            codec::UnsupportedKind::Utf16Be => Self::Utf16Be,
            codec::UnsupportedKind::Utf32Le => Self::Utf32Le,
            codec::UnsupportedKind::Utf32Be => Self::Utf32Be,
            codec::UnsupportedKind::Binary { nul_offset } => Self::Binary {
                nul_offset: to_u32(nul_offset),
            },
        }
    }
}

/// Caret position in document coordinates.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EditorCursor {
    /// Caret offset from the start of the document, in UTF-8 bytes.
    pub byte_offset: u32,
    /// Zero-based logical line index containing the caret.
    pub line: u32,
    /// Caret offset from the start of [`Self::line`], in UTF-8 bytes.
    pub column_bytes: u32,
}

/// Normalized selection in document coordinates.
///
/// Both endpoints are UTF-8 byte offsets on a character boundary, clamped to the
/// document, and ordered so `start_byte <= end_byte`. An empty range
/// (`start_byte == end_byte`) means there is no selection. The focus end of the
/// selection is the caret reported by [`EditorSession::cursor`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct EditorSelection {
    /// Smaller endpoint, in UTF-8 bytes.
    pub start_byte: u32,
    /// Larger endpoint (exclusive), in UTF-8 bytes.
    pub end_byte: u32,
    /// `true` when both endpoints are equal, i.e. nothing is selected.
    pub is_empty: bool,
}

/// Which end of a logical line a caret query should return.
///
/// Used by hardware-keyboard `HOME` / `END` (and their `Ctrl`/`Shift` forms):
/// the query returns an offset, it never moves the caret or changes the
/// selection, version or undo history.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LineEdge {
    /// Byte offset of the first character of the line (its start byte).
    Start,
    /// Byte offset just past the last character, excluding the `\n` terminator.
    End,
}

/// One logical line of the document, without its trailing newline.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EditorLine {
    /// Zero-based logical line index.
    pub index: u32,
    /// UTF-8 byte offset of the first character of this line in the document.
    pub start_byte: u32,
    /// Line content, excluding `\n` (and a preceding `\r` for CRLF files).
    pub text: String,
    /// Display columns of the whole line; `0` when soft wrap is off.
    pub display_columns: u32,
    /// Visual rows this line occupies after soft wrap; at least 1, and 1 when wrap is off.
    pub visual_rows: u32,
    /// Resume points for a very long line; empty for normal lines.
    pub wrap_checkpoints: Vec<WrapCheckpoint>,
}

/// Where wrapping of a very long line may resume.
///
/// A renderer starts at the latest checkpoint whose `segment` is at most the target
/// segment and wraps from `utf16_offset`, instead of scanning the line from its start.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct WrapCheckpoint {
    /// Segment index the checkpoint starts at (a multiple of 64).
    pub segment: u32,
    /// UTF-16 offset of that segment's start inside the line.
    pub utf16_offset: u32,
}

/// Result of [`EditorSession::set_wrap_columns`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct WrapUpdateResult {
    /// `columns_per_row` the document index is currently built with; `0` means off.
    pub installed_columns_per_row: u32,
    /// Document version the index was built from (or the current one when nothing
    /// was installed).
    pub version: u64,
    /// `false` when the text or another visual setting changed during every rebuild
    /// attempt; the caller keeps the old index and retries with the same value.
    pub complete: bool,
}

/// Result of [`EditorSession::set_tab_width`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct TabUpdateResult {
    /// Tab width the document index is currently built with (always 1..=8); only
    /// `\t` uses it, a space always counts one column.
    pub installed_tab_width: u32,
    /// Document version the index was built from (or the current one when nothing
    /// was installed).
    pub version: u64,
    /// `false` when the text or another visual setting changed during every rebuild
    /// attempt; the caller keeps the old index and retries with the same value.
    pub complete: bool,
}

/// Logical line and segment of one visual row.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct VisualRowLocation {
    /// Version of the text the answer was computed from.
    pub version: u64,
    /// Zero-based logical line.
    pub line: u32,
    /// Zero-based wrapped segment inside `line`.
    pub segment: u32,
}

/// Snapshot of the visible lines plus the caret and selection, tied to a document
/// version.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EditorViewport {
    /// Document version this snapshot belongs to. Changes on every text edit.
    pub version: u64,
    /// Total number of logical lines in the document (always at least 1).
    pub line_count: u32,
    /// Index of the first line in [`Self::lines`].
    pub first_line: u32,
    /// Consecutive lines starting at [`Self::first_line`].
    pub lines: Vec<EditorLine>,
    /// Caret position at the time of the snapshot.
    pub cursor: EditorCursor,
    /// Selection at the time of the snapshot, taken from the same lock as
    /// [`Self::lines`], [`Self::cursor`] and [`Self::version`].
    pub selection: EditorSelection,
    /// Total visual rows in the document after soft wrap; at least 1, and equal to the
    /// logical line count when soft wrap is off.
    pub visual_row_count: u32,
    /// Global visual row of the first segment of [`Self::first_line`].
    pub first_visual_row: u32,
    /// Highlight spans of the returned window only.
    ///
    /// Offsets are UTF-8 bytes from the document start, clipped to the byte range
    /// covered by [`Self::lines`] (first line start through the line after the
    /// last one, or the document end). Sorted by `start_byte`, non-overlapping.
    /// Empty only when the document has no cached spans at all (plain text, or a
    /// document that was just opened or switched language).
    pub spans: Vec<HighlightSpan>,
    /// Document version the returned spans were computed from (they are shifted
    /// through edits, so unaffected tokens stay aligned and keep their colour while
    /// the background pass catches up). `0` means no spans for this document; a
    /// value lower than [`Self::version`] means the window is drawn with the last
    /// complete pass and will be refreshed.
    pub highlighted_version: u64,
    /// `true` when the window held more spans than the transfer limit and only a
    /// prefix was returned (very long highlighted line).
    pub highlight_truncated: bool,
}

/// Line ending to write for every `\n` of the buffer text.
///
/// FFI mirror of [`rcode_fs::codec::LineEnding`]; M1 supports only these two forms.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LineEnding {
    /// `\n` (U+000A).
    Lf,
    /// `\r\n` (U+000D U+000A).
    CrLf,
}

impl From<LineEnding> for codec::LineEnding {
    fn from(line_ending: LineEnding) -> Self {
        match line_ending {
            LineEnding::Lf => codec::LineEnding::Lf,
            LineEnding::CrLf => codec::LineEnding::CrLf,
        }
    }
}

impl From<codec::LineEnding> for LineEnding {
    fn from(line_ending: codec::LineEnding) -> Self {
        match line_ending {
            codec::LineEnding::Lf => LineEnding::Lf,
            codec::LineEnding::CrLf => LineEnding::CrLf,
        }
    }
}

/// How a file is written back: whether to write a BOM and which line ending to use.
///
/// FFI mirror of [`rcode_fs::codec::DocumentFormat`], filled in by `codec::decode`
/// when opening a file and passed to [`EditorSession::encode`] when saving.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct DocumentFormat {
    /// `true` when the file started with a UTF-8 BOM that must be written back.
    pub bom: bool,
    /// Form written for every `\n` of the buffer text.
    pub line_ending: LineEnding,
}

impl From<DocumentFormat> for codec::DocumentFormat {
    fn from(format: DocumentFormat) -> Self {
        Self {
            bom: format.bom,
            line_ending: format.line_ending.into(),
        }
    }
}

impl From<codec::DocumentFormat> for DocumentFormat {
    fn from(format: codec::DocumentFormat) -> Self {
        Self {
            bom: format.bom,
            line_ending: format.line_ending.into(),
        }
    }
}

impl DocumentFormat {
    /// Format of a document without a file behind it: no BOM, `\n` endings.
    pub(crate) fn new_file() -> Self {
        Self {
            bom: false,
            line_ending: LineEnding::Lf,
        }
    }
}

/// A document loaded by [`EditorSession::open`].
///
/// Contains no text: Kotlin renders from [`EditorSession::viewport`] and never
/// keeps the full document as authoritative state (`architecture.md` §3.1).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OpenedDocument {
    /// New document version; `open` always increments it.
    pub version: u64,
    /// Total logical lines after loading (always at least 1).
    pub line_count: u32,
    /// Format `codec::decode` detected; same as [`EditorSession::format`].
    pub format: DocumentFormat,
    /// Caret after loading: always `byte_offset = 0`, `line = 0`.
    pub cursor: EditorCursor,
}

/// The bytes of one save plus the document version they encode.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EncodedDocument {
    /// Version of the text that was encoded.
    ///
    /// Text edits after this call do not appear in [`Self::bytes`]. A saver compares
    /// it with [`EditorSession::version`] to tell whether the document changed
    /// while saving.
    pub version: u64,
    /// File contents: BOM (when requested) and the text with its line ending.
    pub bytes: Vec<u8>,
}

/// Result of [`EditorSession::trim_history_to`].
///
/// Only the undo/redo history changed: the text, version, caret, selection, format
/// and all view state stay exactly as they were.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct HistoryTrim {
    /// Text bytes still held by the history after the trim.
    pub remaining_bytes: u64,
    /// Number of closed undo/redo groups that were dropped (oldest first).
    pub groups_removed: u32,
}

/// One editing session for a single document. Thread-safe; created from Kotlin as
/// `EditorSession()`, which starts with an empty `untitled.txt`.
#[derive(uniffi::Object)]
pub struct EditorSession {
    inner: Mutex<Doc>,
    /// Parse/highlight state, serialised by its own lock.
    ///
    /// Lock order is always `syntax` then `inner`; the editing paths take only
    /// `inner`, and `viewport` takes only `inner`. A long parse therefore never
    /// blocks typing or opening a document.
    syntax: Mutex<SyntaxState>,
    /// Cancellation epoch for [`Self::refresh_highlight`].
    ///
    /// [`Self::cancel_highlight`] increments it without blocking; a running pass
    /// captured the value it started with and stops as soon as it changes, which
    /// limits cancellation to passes that had already started.
    highlight_epoch: AtomicU64,
}

/// Highlight state owned by [`EditorSession`] between refreshes.
///
/// The language, the edit queue, the generation and the span cache live in
/// [`Doc`] because `viewport` and the editing paths must read/reset them under the
/// document lock. This struct only owns the expensive, serialised part: the
/// compiled engine and the incremental session tree.
#[derive(Default)]
struct SyntaxState {
    /// Compiled grammars and queries; built on the first refresh, `None` until then.
    engine: Option<Arc<SyntaxEngine>>,
    /// `true` after [`SyntaxEngine::new`] failed: highlighting stays off for the
    /// whole session, editing is unaffected.
    engine_failed: bool,
    /// Incremental tree of the document, if one was built.
    session: Option<SyntaxSession>,
    /// `Doc::syntax_generation` the session was built for; a mismatch (open,
    /// language change, dropped queue) discards the session.
    generation: u64,
    /// Language the session was built for.
    language: Option<SyntaxLanguage>,
}

impl SyntaxState {
    /// The shared engine, building it on first use.
    ///
    /// The engine is process-wide: compiling every grammar query
    /// once instead of per open document keeps memory flat in the tab count. A
    /// construction failure is cached by [`rcode_syntax::shared_engine`] too, so
    /// every session degrades to no highlighting after the first attempt.
    ///
    /// # Errors
    ///
    /// The engine's error message, once: callers set [`Self::engine_failed`].
    fn engine(&mut self) -> Result<Arc<SyntaxEngine>, String> {
        if let Some(engine) = &self.engine {
            return Ok(Arc::clone(engine));
        }
        let engine = rcode_syntax::shared_engine()?;
        self.engine = Some(Arc::clone(&engine));
        Ok(engine)
    }
}

/// Cached highlight output of the whole document for one version.
///
/// After an edit the cache is **kept** (same document generation) and adjusted by
/// [`HighlightCache::apply_edit`], so the renderer can keep its colours until the
/// next pass finishes instead of flashing to plain text on every keystroke.
/// [`Self::version`] still says which version the offsets came from.
struct HighlightCache {
    /// `Doc::syntax_generation` the spans were computed for; a new document or
    /// language resets it, so old colours can never leak into a new file.
    generation: u64,
    /// Document version the spans were computed (and then shifted) from.
    version: u64,
    /// All spans of the document, sorted and non-overlapping.
    spans: Vec<HighlightSpan>,
}

impl HighlightCache {
    /// Maps the cached spans through an edit so they stay aligned with the text.
    ///
    /// Spans before the edit are unchanged and spans after it shift by the edit
    /// delta. A span the edit overlaps keeps its surviving part: typing inside a
    /// token widens it (the new character keeps the token colour) and a deletion
    /// trims it, so only text that really changed can be miscoloured for the
    /// moment until the next pass. The result stays sorted and non-overlapping,
    /// so the renderer's invariants still hold.
    fn apply_edit(&mut self, edit: &rcode_buffer::Edit) {
        let start = to_u32(edit.start_byte);
        let old_end = to_u32(edit.old_end_byte);
        let new_end = to_u32(edit.new_end_byte);
        let delta = i64::from(new_end) - i64::from(old_end);
        let mut kept = Vec::with_capacity(self.spans.len());
        for mut span in self.spans.drain(..) {
            if span.end_byte <= start {
                kept.push(span);
            } else if span.start_byte >= old_end {
                span.start_byte = (i64::from(span.start_byte) + delta) as u32;
                span.end_byte = (i64::from(span.end_byte) + delta) as u32;
                kept.push(span);
            } else {
                // The edit overlaps this span. Keep the part that survives, so the
                // token around the caret does not flash to plain text while typing.
                let new_start = if span.start_byte > start {
                    new_end
                } else {
                    span.start_byte
                };
                let new_end_byte = if span.end_byte >= old_end {
                    (i64::from(span.end_byte) + delta) as u32
                } else {
                    new_end
                };
                if new_start < new_end_byte {
                    span.start_byte = new_start;
                    span.end_byte = new_end_byte;
                    kept.push(span);
                }
            }
        }
        self.spans = kept;
    }
}

/// Number of bytes above which an `usize` length or offset is reported as
/// `u32::MAX`. M1 files are far below 4 GiB; saturating keeps the mapping
/// total without silently wrapping.
fn to_u32(value: usize) -> u32 {
    value.min(u32::MAX as usize) as u32
}

/// Builds the incremental [`SyntaxTextEdit`] for an edit that was already applied
/// to `buffer`.
///
/// `rcode_buffer::Edit` only has byte offsets, so the three positions are derived
/// here: `start_position` from the **new** text (the prefix before the
/// edit is unchanged), `old_end_position` by advancing `start_position` over the
/// removed text, and `new_end_position` from the new text.
fn syntax_edit(buffer: &TextBuffer, edit: &rcode_buffer::Edit) -> SyntaxTextEdit {
    let start_position = point_at(buffer, edit.start_byte);
    SyntaxTextEdit {
        start_byte: to_u32(edit.start_byte),
        old_end_byte: to_u32(edit.old_end_byte),
        new_end_byte: to_u32(edit.new_end_byte),
        start_position,
        old_end_position: advance_point(start_position, &edit.removed),
        new_end_position: point_at(buffer, edit.new_end_byte),
    }
}

/// `tree_sitter::Point` of a UTF-8 byte offset: zero-based row plus **byte**
/// column inside that row.
fn point_at(buffer: &TextBuffer, byte: usize) -> rcode_syntax::Point {
    let byte = byte.min(buffer.len_bytes());
    let row = buffer.byte_to_line(byte).unwrap_or(0);
    let line_start = buffer.line_to_byte(row).unwrap_or(0);
    rcode_syntax::Point::new(row, byte.saturating_sub(line_start))
}

/// Clips the cached document spans to a viewport window.
///
/// Returns the spans that intersect `window_start..window_end`, clipped to it, in
/// cache order (sorted, non-overlapping), plus whether the transfer limit cut the
/// list. A span is never empty after clipping because it must intersect the
/// window.
fn window_spans(
    spans: &[HighlightSpan],
    window_start: u32,
    window_end: u32,
) -> (Vec<HighlightSpan>, bool) {
    let mut window = Vec::new();
    let mut truncated = false;
    if window_start >= window_end {
        return (window, false);
    }
    for span in spans {
        if span.end_byte <= window_start {
            continue;
        }
        if span.start_byte >= window_end {
            break;
        }
        if window.len() >= MAX_WINDOW_SPANS {
            truncated = true;
            break;
        }
        window.push(HighlightSpan {
            start_byte: span.start_byte.max(window_start),
            end_byte: span.end_byte.min(window_end),
            kind: span.kind,
        });
    }
    (window, truncated)
}

/// Queues one edit for the highlight worker.
///
/// Above [`MAX_PENDING_SYNTAX_EDITS`] the queue is dropped and the generation is
/// bumped: a parse has not consumed it for a long time, and a full rebuild from
/// the newest text is cheaper and still correct.
fn queue_syntax_edit(
    edits: &mut Vec<SyntaxTextEdit>,
    cache: &mut Option<HighlightCache>,
    generation: &mut u64,
    edit: SyntaxTextEdit,
) {
    if edits.len() >= MAX_PENDING_SYNTAX_EDITS {
        edits.clear();
        *cache = None;
        *generation = generation.wrapping_add(1);
        return;
    }
    edits.push(edit);
}

/// Advances a point over `removed` text (`\n` is the only line break in the buffer).
fn advance_point(start: rcode_syntax::Point, removed: &str) -> rcode_syntax::Point {
    match removed.rfind('\n') {
        None => rcode_syntax::Point::new(start.row, start.column + removed.len()),
        Some(last) => rcode_syntax::Point::new(
            start.row + removed.bytes().filter(|byte| *byte == b'\n').count(),
            removed.len() - last - 1,
        ),
    }
}

/// Clamps a `u64` count (visual rows) to a `usize` for [`to_u32`].
fn fit_usize(value: u64) -> usize {
    value.min(usize::MAX as u64) as usize
}

struct Doc {
    /// Authoritative text; owns the version number.
    buffer: TextBuffer,
    /// Undo/redo groups for [`Self::buffer`], stored under the same lock.
    history: History,
    /// Caret as a UTF-8 byte offset; always on a character boundary.
    ///
    /// The caret is also the focus end of the selection: the other end is
    /// [`Self::selection_anchor`].
    cursor: usize,
    /// Anchor end of the selection as a UTF-8 byte offset, always on a character
    /// boundary and clamped to the document.
    ///
    /// Equal to [`Self::cursor`] when nothing is selected. Stored unnormalized so
    /// that `set_selection` keeps the caller's direction; readers use
    /// [`Self::selection_range`] and only see `start <= end`.
    selection_anchor: usize,
    /// Format to save the document with, set by `codec::decode` on open.
    format: DocumentFormat,
    /// Document-wide visual row index after soft wrap.
    ///
    /// View state: it never changes the version, the selection, the undo history or
    /// `dirty`. Updated after every text edit, rebuilt on `open` and when the wrap
    /// width or the tab width changes.
    visual: VisualIndex,
    /// Bumped whenever a visual-index setting is installed. A rebuild that started
    /// from an older generation is discarded, so a concurrent wrap-width and
    /// tab-width change cannot leave an index built with the wrong pair.
    visual_generation: u64,
    /// Language selected by [`EditorSession::set_language_hint`]; `None` means plain
    /// text (unknown extension, untitled document) and produces no spans.
    syntax_language: Option<SyntaxLanguage>,
    /// Bumped by `open`, `set_language_hint` and a dropped edit queue; the worker
    /// discards its tree when the value it started from no longer matches.
    syntax_generation: u64,
    /// Edits applied since the last successful refresh, in order.
    /// They describe the document as it is now, so the worker can replay them onto
    /// the incremental tree without holding this lock during the parse.
    pending_syntax_edits: Vec<SyntaxTextEdit>,
    /// Last complete highlight of the whole document for one version.
    highlight: Option<HighlightCache>,
}

/// `true` when a visual-index rebuild that started from `(version, generation)` may
/// still be installed.
///
/// Both [`EditorSession::set_wrap_columns`] and [`EditorSession::set_tab_width`]
/// rebuild without the lock, so by the time they reacquire it either a text edit
/// (`version`) or another visual-setting install (`visual_generation`) may have moved
/// on. In that case the rebuilt index was built from stale inputs and must be dropped.
fn visual_install_is_current(
    version: u64,
    current_version: u64,
    generation: u64,
    current_generation: u64,
) -> bool {
    version == current_version && generation == current_generation
}

impl Doc {
    fn new() -> Self {
        Self {
            buffer: TextBuffer::new(),
            history: History::default(),
            cursor: 0,
            selection_anchor: 0,
            format: DocumentFormat::new_file(),
            visual: VisualIndex::new(0),
            visual_generation: 0,
            syntax_language: None,
            syntax_generation: 0,
            pending_syntax_edits: Vec::new(),
            highlight: None,
        }
    }

    /// Records a successful edit; `caret_before` is the caret before the edit.
    fn record(&mut self, edit: &rcode_buffer::Edit, inserted: &str, caret_before: usize) {
        self.history
            .record(edit, inserted, caret_before, Instant::now());
        self.visual.apply_edit(&self.buffer, edit);
        if edit.changed {
            // Keep the visible colours aligned with the text instead of dropping
            // every span on each keystroke.
            if let Some(cache) = &mut self.highlight {
                cache.apply_edit(edit);
            }
            let syntax_edit = syntax_edit(&self.buffer, edit);
            self.push_syntax_edit(syntax_edit);
        }
    }

    /// Queues one edit for the highlight worker, dropping the queue (and the
    /// generation) when it exceeds [`MAX_PENDING_SYNTAX_EDITS`].
    fn push_syntax_edit(&mut self, edit: SyntaxTextEdit) {
        queue_syntax_edit(
            &mut self.pending_syntax_edits,
            &mut self.highlight,
            &mut self.syntax_generation,
            edit,
        );
    }

    /// Forgets every syntax state that depends on the old text (open, language
    /// change): queued edits, span cache and the worker's session generation.
    fn reset_syntax(&mut self, language: Option<SyntaxLanguage>) {
        self.syntax_language = language;
        self.syntax_generation = self.syntax_generation.wrapping_add(1);
        self.pending_syntax_edits.clear();
        self.highlight = None;
    }

    fn cursor_info(&self) -> EditorCursor {
        // `cursor` is always a valid boundary, so the fallbacks are unreachable;
        // they only keep this function panic-free.
        let line = self.buffer.byte_to_line(self.cursor).unwrap_or(0);
        let line_start = self.buffer.line_to_byte(line).unwrap_or(self.cursor);
        EditorCursor {
            byte_offset: to_u32(self.cursor),
            line: to_u32(line),
            column_bytes: to_u32(self.cursor.saturating_sub(line_start)),
        }
    }

    /// Normalized selection; `start == end` means nothing is selected.
    fn selection_range(&self) -> std::ops::Range<usize> {
        self.selection_anchor.min(self.cursor)..self.selection_anchor.max(self.cursor)
    }

    fn selection_info(&self) -> EditorSelection {
        let range = self.selection_range();
        EditorSelection {
            start_byte: to_u32(range.start),
            end_byte: to_u32(range.end),
            is_empty: range.start == range.end,
        }
    }

    /// Drops the selection, keeping the caret (the focus end) where it is.
    fn collapse_selection(&mut self) {
        self.selection_anchor = self.cursor;
    }

    /// Moves the caret to `byte` and collapses the selection onto it.
    ///
    /// `byte` must already be clamped and on a character boundary.
    fn place_caret(&mut self, byte: usize) {
        self.cursor = byte;
        self.collapse_selection();
    }
}

#[uniffi::export]
impl EditorSession {
    /// Creates an empty untitled document with the caret at offset 0.
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(Doc::new()),
            syntax: Mutex::new(SyntaxState::default()),
            highlight_epoch: AtomicU64::new(0),
        })
    }

    /// Replaces the current document with `bytes` decoded as UTF-8 text.
    ///
    /// This is the only way to load a file: the bytes are decoded by
    /// `rcode-fs::codec` inside Rust, so BOM stripping and `\r\n` normalization
    /// happen before the text reaches the buffer, and the detected
    /// [`DocumentFormat`] is stored in the session for [`Self::encode`].
    ///
    /// Opening is not an edit: undo/redo history is cleared, the caret moves to
    /// offset 0, and the version increments exactly once (even when the new text
    /// equals the old one). The call is `O(n)` and must run off the UI thread.
    ///
    /// On failure nothing changes: text, format, caret, version and history stay
    /// exactly as they were, because decoding happens before the lock is taken.
    ///
    /// # Errors
    ///
    /// [`EditorError::NotUtf8`] or [`EditorError::UnsupportedEncoding`] when the
    /// input is not UTF-8 text (Q1: M1 rejects other encodings).
    pub fn open(&self, bytes: Vec<u8>) -> Result<OpenedDocument, EditorError> {
        // Decode outside the lock: it is the expensive part (~45 ms for 10 MB)
        // and a failure must not touch the session at all.
        let decoded = codec::decode(&bytes)?;
        // Release the caller's copy before taking the bigger rope allocation.
        drop(bytes);
        let mut doc = self.lock();
        let version = doc.buffer.reset(&decoded.text);
        drop(decoded.text);
        doc.history.clear();
        doc.cursor = 0;
        doc.collapse_selection();
        doc.format = decoded.format.into();
        // The language of the previous file must not leak into the
        // new one. The caller sets the new hint after this call; until then the
        // document is plain text. Old spans and queued edits die with the text.
        doc.reset_syntax(None);
        // Same background step as opening: the visual row index must match the new
        // text before the first viewport is served.
        {
            let Doc { buffer, visual, .. } = &mut *doc;
            visual.rebuild(buffer);
        }
        Ok(OpenedDocument {
            version,
            line_count: to_u32(doc.buffer.line_count()),
            format: doc.format,
            cursor: doc.cursor_info(),
        })
    }

    /// Format detected when the current document was opened (BOM + line ending).
    ///
    /// Pass this to [`Self::encode`] when saving. An untitled document that was
    /// never opened reports no BOM and `\n` endings.
    pub fn format(&self) -> DocumentFormat {
        self.lock().format
    }

    /// Returns the full document text. Intended for tests and diagnostics; the UI
    /// must use [`Self::viewport`] instead of caching a full copy.
    pub fn text(&self) -> String {
        self.lock().buffer.to_string()
    }

    /// Encodes the current text for saving, using the file's original format.
    ///
    /// The text snapshot and the version are taken under one lock; encoding runs
    /// after the lock is released, so an `O(n)` pass does not block other edits for
    /// longer than the snapshot copy. Callers must run this off the UI thread
    /// (`architecture.md` §3.4) and write the returned bytes themselves.
    ///
    /// The method does not modify the text, caret or version and cannot fail: the
    /// buffer invariant (no BOM, only `\n` line breaks) is established by
    /// `codec::decode` when opening a file (`architecture.md` §3.2).
    pub fn encode(&self, format: DocumentFormat) -> EncodedDocument {
        let (version, text) = {
            let doc = self.lock();
            (doc.buffer.version(), doc.buffer.to_string())
        };
        let mut bytes = Vec::new();
        codec::encode_into(&text, &format.into(), &mut bytes);
        EncodedDocument { version, bytes }
    }

    /// Current document version. Increments on every text change, not on caret moves.
    pub fn version(&self) -> u64 {
        self.lock().buffer.version()
    }

    /// Number of logical lines (always at least 1).
    pub fn line_count(&self) -> u32 {
        to_u32(self.lock().buffer.line_count())
    }

    /// Current caret position.
    pub fn cursor(&self) -> EditorCursor {
        self.lock().cursor_info()
    }

    /// Caret position measured in UTF-16 code units (the unit used by Android IME APIs).
    pub fn cursor_utf16_offset(&self) -> u32 {
        let doc = self.lock();
        doc.buffer.byte_to_utf16(doc.cursor).map_or(0, to_u32)
    }

    /// Current selection, normalized to `start_byte <= end_byte` in UTF-8 bytes.
    ///
    /// `is_empty == true` means nothing is selected. Cheap: it only reads two
    /// offsets under the lock.
    pub fn selection(&self) -> EditorSelection {
        self.lock().selection_info()
    }

    /// Sets the selection from an anchor and a focus end, in UTF-8 bytes.
    ///
    /// Both offsets are clamped to `0..=len_bytes` and snapped down to the nearest
    /// character boundary; the focus becomes the caret and the direction
    /// (`anchor > focus` or the reverse) is kept internally, while the returned
    /// value is always normalized. Calling this does not change the version, the
    /// text or the undo history, so a drag may call it on every touch move.
    /// Callers must use the returned value instead of fixing offsets themselves.
    pub fn set_selection(&self, anchor_byte: u32, focus_byte: u32) -> EditorSelection {
        let mut doc = self.lock();
        let anchor = doc.buffer.floor_char_boundary(anchor_byte as usize);
        let focus = doc.buffer.floor_char_boundary(focus_byte as usize);
        doc.selection_anchor = anchor;
        doc.cursor = focus;
        doc.selection_info()
    }

    /// Selects the word containing byte offset `byte_offset` and moves the caret to
    /// the focus end of the selection.
    ///
    /// The offset is clamped and snapped like [`Self::set_selection`]. Word
    /// boundaries come from [`TextBuffer::word_range_at`]: letters, digits, `_` and
    /// `$` form words, runs of punctuation form their own group, a run of CJK
    /// ideographs is one word, and a newline always ends a word. When the offset
    /// lands on whitespace (including `\n` and the end of a line) the selection is
    /// collapsed and the caret stays at the snapped offset, so the caller can
    /// place the caret without opening a selection menu. Does not change the
    /// version or the undo history.
    pub fn select_word_at(&self, byte_offset: u32) -> EditorSelection {
        let mut doc = self.lock();
        let at = doc.buffer.floor_char_boundary(byte_offset as usize);
        let word = doc.buffer.word_range_at(at);
        if word.start == word.end {
            doc.place_caret(at);
        } else {
            // Focus at the end of the word, so the normalized selection is exactly
            // the word and the caret sits where the selection ends.
            doc.selection_anchor = word.start;
            doc.cursor = word.end;
        }
        doc.selection_info()
    }

    /// Returns the selected text, at most `max_bytes` UTF-8 bytes of it.
    //
    /// The copy is truncated on a character boundary, so the result never ends in
    /// half a character and may be shorter than the selection. `max_bytes == 0`
    /// and an empty selection both return an empty string. Only the returned range
    /// is copied, so a bounded read never copies the whole selection.
    pub fn selected_text(&self, max_bytes: u32) -> String {
        let doc = self.lock();
        let range = doc.selection_range();
        if range.start == range.end || max_bytes == 0 {
            return String::new();
        }
        let limit = (max_bytes as usize).min(range.end - range.start);
        let end = doc.buffer.floor_char_boundary(range.start + limit);
        doc.buffer
            .slice_to_string(range.start..end.min(range.end))
            .unwrap_or_default()
    }

    /// Inserts `text` at the caret and places the caret after it.
    ///
    /// When something is selected the selection is replaced by `text` and the
    /// caret lands after the inserted text; replacing is one undo group. Empty
    /// `text` is always a no-op: it leaves caret, selection and history untouched.
    ///
    /// Returns the new document version.
    pub fn insert_text(&self, text: String) -> u64 {
        let mut doc = self.lock();
        // An empty insertion is a no-op even with a selection: it must
        // not delete the selection, move the caret or add an undo step.
        if text.is_empty() {
            return doc.buffer.version();
        }
        let range = doc.selection_range();
        let caret_before = doc.cursor;
        // Every endpoint is a character boundary, so these edits cannot fail.
        let edit = if range.start == range.end {
            let at = doc.cursor;
            doc.buffer.insert(at, &text)
        } else {
            doc.buffer.replace(range, &text)
        };
        let Ok(edit) = edit else {
            return doc.buffer.version();
        };
        if !edit.changed {
            // No-op: keep the selection exactly where it was.
            return doc.buffer.version();
        }
        doc.record(&edit, &text, caret_before);
        doc.place_caret(edit.new_end_byte);
        edit.version
    }

    /// Replaces the UTF-8 byte range `start_byte..end_byte` with `text` and places
    /// the caret after the inserted text, collapsing the selection.
    ///
    /// The range is used exactly as passed: an explicit-range edit never consumes
    /// the current selection as well, so cutting a selection is
    /// `delete_range(selection.start_byte, selection.end_byte)`. A no-op edit (an
    /// empty range with empty text) leaves the caret and selection untouched.
    ///
    /// Returns the new document version.
    pub fn replace_range(
        &self,
        start_byte: u32,
        end_byte: u32,
        text: String,
    ) -> Result<u64, EditorError> {
        let mut doc = self.lock();
        let (start, end) = (start_byte as usize, end_byte as usize);
        let caret_before = doc.cursor;
        let edit = doc.buffer.replace(start..end, &text)?;
        if edit.changed {
            doc.record(&edit, &text, caret_before);
            doc.place_caret(edit.new_end_byte);
        }
        Ok(edit.version)
    }

    /// Deletes the UTF-8 byte range `start_byte..end_byte` and places the caret at
    /// `start_byte`. Returns the new document version.
    pub fn delete_range(&self, start_byte: u32, end_byte: u32) -> Result<u64, EditorError> {
        self.replace_range(start_byte, end_byte, String::new())
    }

    /// Deletes the character before the caret, or the whole selection when
    /// something is selected. No-op at the start of the document with an empty
    /// selection. Returns the new document version.
    pub fn delete_backward(&self) -> u64 {
        let mut doc = self.lock();
        let range = doc.selection_range();
        let caret_before = doc.cursor;
        let target = if range.start == range.end {
            let Some(previous) = doc.buffer.prev_char_boundary(doc.cursor) else {
                return doc.buffer.version();
            };
            previous..doc.cursor
        } else {
            range
        };
        match doc.buffer.delete(target.clone()) {
            Ok(edit) => {
                doc.record(&edit, "", caret_before);
                doc.place_caret(target.start);
                edit.version
            }
            // Both offsets are character boundaries, so this cannot fail.
            Err(_) => doc.buffer.version(),
        }
    }

    /// Deletes the character after the caret, or the whole selection when
    /// something is selected. No-op at the end of the document with an empty
    /// selection. Returns the new document version.
    pub fn delete_forward(&self) -> u64 {
        let mut doc = self.lock();
        let range = doc.selection_range();
        let caret_before = doc.cursor;
        let target = if range.start == range.end {
            let Some(next) = doc.buffer.next_char_boundary(doc.cursor) else {
                return doc.buffer.version();
            };
            doc.cursor..next
        } else {
            range
        };
        match doc.buffer.delete(target.clone()) {
            Ok(edit) => {
                // With a selection the caret goes to its start; the explicit `start`
                // of the deletion range is the same offset in both branches.
                doc.record(&edit, "", caret_before);
                doc.place_caret(target.start);
                edit.version
            }
            // Both offsets are character boundaries, so this cannot fail.
            Err(_) => doc.buffer.version(),
        }
    }

    /// Undoes the newest undo group.
    ///
    /// Returns the new document version, or `None` when there was nothing to undo
    /// (the version, caret and selection are unchanged then). On success the caret
    /// is restored to the offset recorded before the group's first edit and the
    /// selection is cleared.
    ///
    /// An unfinished IME composition is closed first, so a committed word is undone
    /// as a whole.
    pub fn undo(&self) -> Option<u64> {
        let mut doc = self.lock();
        doc.history.end_composition();
        let Doc {
            buffer,
            history,
            cursor,
            selection_anchor,
            visual,
            syntax_generation: generation,
            pending_syntax_edits,
            highlight,
            ..
        } = &mut *doc;
        let mut applied: Option<rcode_buffer::Edit> = None;
        let result = history.undo(|group| {
            let edit = buffer.replace(group.undo_range(), &group.removed)?;
            applied = Some(edit);
            Ok(())
        });
        match result {
            Ok(Some(new_cursor)) => {
                *cursor = new_cursor;
                *selection_anchor = new_cursor;
                if let Some(edit) = applied {
                    visual.apply_edit(buffer, &edit);
                    if edit.changed {
                        let syntax_edit = syntax_edit(buffer, &edit);
                        queue_syntax_edit(pending_syntax_edits, highlight, generation, syntax_edit);
                        if let Some(cache) = highlight.as_mut() {
                            cache.apply_edit(&edit);
                        }
                    }
                }
                Some(buffer.version())
            }
            // Nothing to undo, or a group that no longer fits the buffer (the
            // latter is unreachable for groups produced by this session).
            Ok(None) | Err(_) => None,
        }
    }

    /// Redoes the newest redo group.
    ///
    /// Returns the new document version, or `None` when there was nothing to redo.
    /// On success the caret is placed just past the redone text and the selection
    /// is cleared.
    pub fn redo(&self) -> Option<u64> {
        let mut doc = self.lock();
        doc.history.end_composition();
        let Doc {
            buffer,
            history,
            cursor,
            selection_anchor,
            visual,
            syntax_generation: generation,
            pending_syntax_edits,
            highlight,
            ..
        } = &mut *doc;
        let mut applied: Option<rcode_buffer::Edit> = None;
        let result = history.redo(|group| {
            let edit = buffer.replace(group.redo_range(), &group.inserted)?;
            applied = Some(edit);
            Ok(())
        });
        match result {
            Ok(Some(new_cursor)) => {
                *cursor = new_cursor;
                *selection_anchor = new_cursor;
                if let Some(edit) = applied {
                    visual.apply_edit(buffer, &edit);
                    if edit.changed {
                        let syntax_edit = syntax_edit(buffer, &edit);
                        queue_syntax_edit(pending_syntax_edits, highlight, generation, syntax_edit);
                        if let Some(cache) = highlight.as_mut() {
                            cache.apply_edit(&edit);
                        }
                    }
                }
                Some(buffer.version())
            }
            Ok(None) | Err(_) => None,
        }
    }

    /// `true` when [`Self::undo`] would change the document.
    pub fn can_undo(&self) -> bool {
        self.lock().history.can_undo()
    }

    /// `true` when [`Self::redo`] would change the document.
    pub fn can_redo(&self) -> bool {
        self.lock().history.can_redo()
    }

    /// Clears the undo and redo history (both stacks and the open group).
    ///
    /// Call this after loading or replacing a document's text:
    /// opening a file must not be an undoable step.
    pub fn clear_history(&self) {
        self.lock().history.clear();
    }

    /// Text bytes currently held by the undo/redo history of this document.
    ///
    /// The count is the same as `rcode-buffer`'s `History::byte_len`: removed plus
    /// inserted text of every undo group, every redo group and the open group.
    /// String headers are not counted. Read-only: it never changes the text, the
    /// version, the caret, the selection, the format or the history itself.
    ///
    /// The app sums this value over all open documents for its global undo budget;
    /// it is cheap and may be called off the UI thread.
    pub fn history_bytes(&self) -> u64 {
        self.lock().history.byte_len() as u64
    }

    /// Drops the oldest closed undo/redo groups until the history holds at most
    /// `max_bytes` text bytes.
    ///
    /// This is the Rust half of the app's global 128 MiB undo budget:
    /// groups are removed oldest first and the newest group and the open IME group
    /// are always kept, so the result may still exceed `max_bytes`. Only the
    /// history changes: the text, version, caret, selection, `dirty` and format are
    /// untouched, which is why trimming never invalidates the render cache or the
    /// saved-version marker.
    ///
    /// Callers must serialise this with `open`, `save` and `encode` of the same
    /// session; it does not run on the UI thread for large histories.
    pub fn trim_history_to(&self, max_bytes: u64) -> HistoryTrim {
        let limit = max_bytes.min(usize::MAX as u64) as usize;
        let trim = self.lock().history.trim_to(limit);
        HistoryTrim {
            remaining_bytes: trim.remaining_bytes as u64,
            groups_removed: trim.groups_removed,
        }
    }

    /// Marks the following edits as one IME composition.
    ///
    /// Closes the current group; idempotent while already composing. The next
    /// edits are merged into one group regardless of the 500 ms merge window, so a
    /// slow pinyin sequence undoes as one step.
    pub fn begin_composition(&self) {
        self.lock().history.begin_composition();
    }

    /// Ends an IME composition, closing its group.
    ///
    /// A composition that left the text unchanged (cancelled input, or a commit
    /// that rewrote identical text) leaves no undo step. Idempotent when not
    /// composing.
    pub fn end_composition(&self) {
        self.lock().history.end_composition();
    }

    /// Moves the caret to `byte_offset`, clamped to the document and snapped down to
    /// the nearest UTF-8 character boundary, and collapses the selection onto it.
    /// Returns the resulting byte offset.
    pub fn move_cursor(&self, byte_offset: u32) -> u32 {
        let mut doc = self.lock();
        let target = doc.buffer.floor_char_boundary(byte_offset as usize);
        doc.place_caret(target);
        to_u32(target)
    }

    /// Moves the caret by `delta_chars` Unicode scalar values (negative moves left)
    /// and collapses the selection onto the new caret.
    /// Returns the resulting byte offset.
    pub fn move_cursor_horizontal(&self, delta_chars: i32) -> u32 {
        let mut doc = self.lock();
        let mut cursor = doc.cursor;
        if delta_chars >= 0 {
            for _ in 0..delta_chars {
                let Some(next) = doc.buffer.next_char_boundary(cursor) else {
                    break;
                };
                cursor = next;
            }
        } else {
            for _ in 0..delta_chars.unsigned_abs() {
                let Some(previous) = doc.buffer.prev_char_boundary(cursor) else {
                    break;
                };
                cursor = previous;
            }
        }
        doc.place_caret(cursor);
        to_u32(cursor)
    }

    /// Moves the caret by `delta_lines`, keeping the byte column when possible and
    /// clamping to the target line length, and collapses the selection onto the new
    /// caret. Returns the resulting byte offset.
    pub fn move_cursor_vertical(&self, delta_lines: i32) -> u32 {
        let mut doc = self.lock();
        let line = doc.buffer.byte_to_line(doc.cursor).unwrap_or(0);
        let line_start = doc.buffer.line_to_byte(line).unwrap_or(doc.cursor);
        let line_count = doc.buffer.line_count();
        let target =
            (line as i64 + i64::from(delta_lines)).clamp(0, line_count as i64 - 1) as usize;
        let target_start = doc.buffer.line_to_byte(target).unwrap_or(0);
        let content = doc
            .buffer
            .line_content_range(target)
            .unwrap_or(target_start..target_start);
        let column = doc
            .cursor
            .saturating_sub(line_start)
            .min(content.end.saturating_sub(content.start));
        let target = doc.buffer.floor_char_boundary(target_start + column);
        doc.place_caret(target);
        to_u32(target)
    }

    /// Byte offset of the requested [`LineEdge`] of the line containing
    /// `byte_offset`.
    ///
    /// `byte_offset` is clamped to the document and floored to a character
    /// boundary, so a caller does not have to pre-snap it. [`LineEdge::End`]
    /// excludes the `\n` terminator (the caret cannot sit past it on the same
    /// line). Does not move the caret and does not change the selection, the
    /// version or the undo history.
    pub fn line_edge_offset(&self, byte_offset: u32, edge: LineEdge) -> u32 {
        let doc = self.lock();
        let offset = doc.buffer.floor_char_boundary(byte_offset as usize);
        let line = doc.buffer.byte_to_line(offset).unwrap_or(0);
        let target = match edge {
            LineEdge::Start => doc.buffer.line_to_byte(line).unwrap_or(offset),
            LineEdge::End => doc
                .buffer
                .line_content_range(line)
                .map(|content| content.end)
                .unwrap_or(offset),
        };
        to_u32(target)
    }

    /// Length of the current document in UTF-8 bytes.
    ///
    /// The value after decoding: the BOM is stripped and `\r\n` is normalized to
    /// `\n`. `Ctrl+End` and `Ctrl+A` use it as the document edge without ever
    /// copying the text to Kotlin.
    pub fn byte_length(&self) -> u32 {
        to_u32(self.lock().buffer.len_bytes())
    }

    /// Sets the highlighting language from a file name.
    ///
    /// Only the extension is inspected ([`rcode_syntax::Language::from_path`]); an
    /// unknown extension, no extension or `None` selects plain text, which is not
    /// an error. Use the display name rather than a full path: the string is never
    /// logged and never reaches the document.
    ///
    /// This resets the syntax state of the document (incremental tree, queued
    /// edits and span cache) but **not** the text, version, caret, selection, undo
    /// history or `dirty`. Calling it again with the same language is a no-op, so a
    /// save-as that does not change the extension keeps the existing spans.
    ///
    /// Returns the language that was selected.
    pub fn set_language_hint(&self, file_name: Option<String>) -> Option<SyntaxLanguage> {
        let language = file_name
            .as_deref()
            .and_then(rcode_syntax::Language::from_path)
            .map(SyntaxLanguage::from);
        let mut doc = self.lock();
        if doc.syntax_language != language {
            doc.reset_syntax(language);
        }
        language
    }

    /// Parses and highlights the document on the calling thread.
    ///
    /// **Only call this from a background thread** (`Dispatchers.Default` in the
    /// app, one coroutine per session): a full markdown pass of 10 MB takes tens of
    /// seconds. The call never blocks editing: the document lock is only held to
    /// take a rope snapshot and the queued edits, and the parse itself runs under
    /// the separate syntax lock.
    ///
    /// Sequence: apply the queued [`SyntaxTextEdit`]s to the incremental tree, take
    /// a text snapshot, highlight it, then cache the spans if the text and the
    /// language generation did not change meanwhile. The result's
    /// `complete == false` means exactly that a newer version exists: retry after
    /// the next edit.
    ///
    /// Failures degrade instead of failing the document: a missing
    /// grammar, a query error or an invalid queued edit is logged, the cache is
    /// cleared and `complete` is `false`; editing, opening and saving are
    /// unaffected. This function never panics.
    ///
    /// # Errors
    ///
    /// Reserved for future fatal conditions; the current implementation reports
    /// every highlighting problem through [`HighlightRefresh::complete`] instead of
    /// an error, so callers must treat `Ok` with `complete == false` as "retry".
    #[allow(clippy::unnecessary_wraps)]
    pub fn refresh_highlight(&self) -> Result<HighlightRefresh, EditorError> {
        // The epoch is read before the syntax lock is taken: a cancellation that
        // arrives from now on applies to this pass, one that happened earlier only
        // affected the pass it was aimed.
        let epoch = self.highlight_epoch.load(Ordering::Acquire);
        let cancelled = || self.highlight_epoch.load(Ordering::Relaxed) != epoch;
        let mut syntax = self.syntax_lock();

        // Snapshot under the document lock: language, generation, queued edits, text
        // and version all belong to the same instant.
        let (version, generation, language, edits, snapshot) = {
            let mut doc = self.lock();
            if doc.syntax_language.is_none() {
                // Plain text: nothing to parse and no cache to keep.
                doc.highlight = None;
                return Ok(HighlightRefresh::empty(doc.buffer.version(), true));
            }
            let edits = std::mem::take(&mut doc.pending_syntax_edits);
            let version = doc.buffer.version();
            let generation = doc.syntax_generation;
            let language = doc.syntax_language;
            let snapshot = doc.buffer.clone();
            (version, generation, language, edits, snapshot)
        };

        let Some(language) = language else {
            return Ok(HighlightRefresh::empty(version, true));
        };
        if syntax.engine_failed {
            return Ok(HighlightRefresh::empty(version, true));
        }
        let engine = match syntax.engine() {
            Ok(engine) => engine,
            Err(message) => {
                syntax.engine_failed = true;
                tracing::error!(error = %message, "syntax engine unavailable; highlighting disabled");
                return Ok(HighlightRefresh::empty(version, true));
            }
        };

        // Convert outside the document lock: the rope clone is cheap, the string is
        // O(n) and must not delay typing.
        let text = snapshot.to_string();

        let mut had_edits = !edits.is_empty();
        let stale = syntax.session.is_none()
            || syntax.generation != generation
            || syntax.language != Some(language);
        if stale {
            // A new document, a new language, or a dropped queue: the queued edits
            // have no valid baseline (a session validates edits against the length
            // of its last highlight), so the full parse below covers them.
            had_edits = false;
            syntax.session = Some(SyntaxSession::with_engine(
                Arc::clone(&engine),
                language.into(),
            ));
            syntax.generation = generation;
            syntax.language = Some(language);
        } else if let Some(session) = syntax.session.as_mut() {
            for edit in edits {
                if session.edit(edit).is_err() {
                    // The tree and the queue disagree (should not happen): start
                    // over rather than feed a corrupt baseline.
                    *session = SyntaxSession::with_engine(engine.clone(), language.into());
                    had_edits = false;
                    break;
                }
            }
        }

        let Some(session) = syntax.session.as_mut() else {
            return Ok(HighlightRefresh::empty(version, true));
        };
        let started = Instant::now();
        let parsed = session
            .highlight_cancellable(&text, Some(&cancelled))
            .map(|spans| spans.iter().map(HighlightSpan::from).collect::<Vec<_>>());
        let stats = session.stats();
        let elapsed_millis = u32::try_from(started.elapsed().as_millis()).unwrap_or(u32::MAX);

        match parsed {
            Ok(spans) => {
                let span_count = to_u32(spans.len());
                let fallback_full = had_edits && stats.reparsed_bytes == text.len() as u64;
                let mut doc = self.lock();
                let current = doc.buffer.version();
                let current_generation = doc.syntax_generation;
                let complete = current == version && current_generation == generation;
                if complete {
                    doc.highlight = Some(HighlightCache {
                        generation,
                        version,
                        spans,
                    });
                }
                Ok(HighlightRefresh {
                    version,
                    span_count,
                    complete,
                    fallback_full,
                    elapsed_millis,
                })
            }
            Err(SyntaxError::Cancelled) => {
                // Nothing of the cancelled pass may survive: the incremental tree
                // is rebuilt (full parse) by the next refresh, and the span cache
                // is left exactly as the previous pass installed it.
                syntax.session = None;
                Ok(HighlightRefresh {
                    version,
                    span_count: 0,
                    complete: false,
                    fallback_full: false,
                    elapsed_millis,
                })
            }
            Err(error) => {
                tracing::error!(
                    error = %error,
                    version,
                    "highlight failed; the document stays plain until the next refresh"
                );
                let mut doc = self.lock();
                if doc.buffer.version() == version && doc.syntax_generation == generation {
                    doc.highlight = None;
                }
                Ok(HighlightRefresh {
                    version,
                    span_count: 0,
                    complete: false,
                    fallback_full: false,
                    elapsed_millis,
                })
            }
        }
    }

    /// Requests that an in-flight [`Self::refresh_highlight`] stop as soon as
    /// possible, without blocking the caller.
    ///
    /// The call only bumps an epoch counter; the running pass checks it in
    /// tree-sitter's parse and query progress callbacks and returns
    /// `complete == false` without installing anything into the highlight cache.
    /// A pass that starts after this call is **not** cancelled, so
    /// a tab switch can cancel the old background parse and immediately schedule
    /// the new one. Safe to call from any thread, including the UI thread.
    pub fn cancel_highlight(&self) {
        self.highlight_epoch.fetch_add(1, Ordering::AcqRel);
    }

    /// Drops the syntax state of this document after its highlight worker stops.
    ///
    /// The incremental tree (`SyntaxSession`) is always discarded; the next
    /// [`Self::refresh_highlight`] rebuilds it from a full parse. The span cache is:
    ///
    /// - **kept** when `keep_span_cache` is `true` (documents up to about 1 MiB on
    ///   tab switch, Q17): `viewport` keeps serving the old colours until the next
    ///   pass, and `Doc::syntax_generation` / `HighlightCache::generation` are
    ///   **not** touched, so the cache is not considered stale;
    /// - **dropped** when `false` (larger documents, closing a tab): the cache and
    ///   the generation are invalidated and the first frame after the release is
    ///   plain text.
    ///
    /// Call this from the highlight worker's exit path, never while a
    /// `refresh_highlight` for this session may still be running. Text, version,
    /// caret, selection, history and format are never modified.
    pub fn release_highlight(&self, keep_span_cache: bool) {
        {
            let mut syntax = self.syntax_lock();
            syntax.session = None;
        }
        if !keep_span_cache {
            let mut doc = self.lock();
            doc.highlight = None;
            doc.syntax_generation = doc.syntax_generation.wrapping_add(1);
        }
    }

    /// Returns up to `max_lines` consecutive lines starting at `first_line`.
    ///
    /// `first_line` is clamped to the document, and `max_lines` to `1..=10000`.
    /// One call returns a whole viewport, so Kotlin never loops over lines. The
    /// returned `selection` belongs to the same snapshot as `lines`, `cursor` and
    /// `version`, so rendering a selection never needs a second round trip.
    pub fn viewport(&self, first_line: u32, max_lines: u32) -> EditorViewport {
        let doc = self.lock();
        let line_count = doc.buffer.line_count();
        let first = (first_line as usize).min(line_count.saturating_sub(1));
        let count = (max_lines.clamp(1, MAX_VIEWPORT_LINES) as usize).min(line_count - first);
        let lines = doc
            .buffer
            .lines(first, count)
            .into_iter()
            .map(|line| {
                let metrics = doc.visual.line_metrics(line.index);
                EditorLine {
                    index: to_u32(line.index),
                    start_byte: to_u32(line.start_byte),
                    text: doc.buffer.slice_to_string(line.content).unwrap_or_default(),
                    display_columns: metrics.display_columns,
                    visual_rows: metrics.rows,
                    wrap_checkpoints: doc
                        .visual
                        .checkpoints(line.index)
                        .iter()
                        .map(|checkpoint| WrapCheckpoint {
                            segment: checkpoint.segment,
                            utf16_offset: checkpoint.utf16_offset,
                        })
                        .collect(),
                }
            })
            .collect::<Vec<_>>();

        // The spans of exactly the returned window. Taking them from
        // the same lock as `lines` and `version` makes text and highlighting
        // impossible to pair wrongly in the renderer.
        let version = doc.buffer.version();
        let (spans, highlighted_version, highlight_truncated) = match &doc.highlight {
            // Same document generation: the cache may be one version behind after an
            // edit, but `apply_edit` kept its offsets aligned (widening or trimming
            // the spans the edit touched). Serving it keeps the colours stable while
            // the background pass runs.
            Some(cache) if cache.generation == doc.syntax_generation => {
                let window_start = lines.first().map_or(0, |line| line.start_byte);
                let window_end = match lines.last() {
                    Some(line) => {
                        let next = line.index as usize + 1;
                        if next < line_count {
                            to_u32(
                                doc.buffer
                                    .line_to_byte(next)
                                    .unwrap_or(doc.buffer.len_bytes()),
                            )
                        } else {
                            to_u32(doc.buffer.len_bytes())
                        }
                    }
                    None => 0,
                };
                let (spans, truncated) = window_spans(&cache.spans, window_start, window_end);
                (spans, cache.version, truncated)
            }
            _ => (Vec::new(), 0, false),
        };
        EditorViewport {
            version,
            line_count: to_u32(line_count),
            first_line: to_u32(first),
            lines,
            cursor: doc.cursor_info(),
            selection: doc.selection_info(),
            visual_row_count: to_u32(fit_usize(doc.visual.rows())),
            first_visual_row: to_u32(fit_usize(doc.visual.visual_row_of_line(first))),
            spans,
            highlighted_version,
            highlight_truncated,
        }
    }

    /// Sets the tab display width of the document index.
    ///
    /// `tab_width` is clamped to 1..=8; it only changes how many columns an existing
    /// `\t` occupies (a space always counts one column) and never rewrites the text.
    ///
    /// With soft wrap off the index holds no column data, so this only records the
    /// value and is `O(1)`; the next [`Self::set_wrap_columns`] rebuild uses it. With
    /// soft wrap on it rebuilds `O(document)` **without** the lock and installs the
    /// result only if neither the text version nor another visual-setting install
    /// changed meanwhile. If both rebuild attempts lose that race, `complete == false`
    /// is returned and the caller retries when idle.
    ///
    /// This is **view state**: it never changes the text, the version, the caret, the
    /// selection, the undo history or `dirty`, and calling it twice with the same
    /// value is a no-op.
    ///
    /// **Never call this on the main thread.**
    pub fn set_tab_width(&self, tab_width: u32) -> TabUpdateResult {
        const ATTEMPTS: usize = 3;
        let requested = rcode_buffer::clamp_tab_width(tab_width);
        for _ in 0..ATTEMPTS {
            let (snapshot, version, generation, columns_per_row) = {
                let mut doc = self.lock();
                if doc.visual.tab_width() == requested {
                    return TabUpdateResult {
                        installed_tab_width: requested,
                        version: doc.buffer.version(),
                        complete: true,
                    };
                }
                let columns_per_row = doc.visual.columns_per_row();
                if columns_per_row == 0 {
                    // Soft wrap off: no text is scanned and no column data exists.
                    {
                        let Doc {
                            buffer,
                            visual,
                            visual_generation,
                            ..
                        } = &mut *doc;
                        visual.set_tab_width(requested, buffer);
                        *visual_generation = visual_generation.wrapping_add(1);
                    }
                    return TabUpdateResult {
                        installed_tab_width: requested,
                        version: doc.buffer.version(),
                        complete: true,
                    };
                }
                (
                    doc.buffer.clone(),
                    doc.buffer.version(),
                    doc.visual_generation,
                    columns_per_row,
                )
            };
            let mut rebuilt = VisualIndex::new_with_tab_width(columns_per_row, requested);
            rebuilt.rebuild(&snapshot);
            drop(snapshot);
            let mut doc = self.lock();
            if !visual_install_is_current(
                version,
                doc.buffer.version(),
                generation,
                doc.visual_generation,
            ) {
                // Typing or another visual-setting change happened during the rebuild.
                continue;
            }
            doc.visual = rebuilt;
            doc.visual_generation = doc.visual_generation.wrapping_add(1);
            return TabUpdateResult {
                installed_tab_width: requested,
                version,
                complete: true,
            };
        }
        let doc = self.lock();
        TabUpdateResult {
            installed_tab_width: doc.visual.tab_width(),
            version: doc.buffer.version(),
            complete: false,
        }
    }

    /// Sets the soft-wrap width of the document index.
    ///
    /// `columns_per_row == 0` turns soft wrap off: every line reports one visual row,
    /// zero display columns, and the text is not scanned. Any other value is clamped
    /// to at least 1 and makes the index measure every line with that many columns.
    ///
    /// This is **view state**: it never changes the text, the version, the caret, the
    /// selection, the undo history or `dirty`, and calling it twice with the same
    /// value is a no-op.
    ///
    /// Rebuilding is `O(document)`. The snapshot is a cheap rope clone taken under the
    /// lock; the measurement runs **without** the lock, and the result is installed
    /// only when neither the text version nor another visual-setting install changed,
    /// so typing never blocks. If either changed during all three attempts,
    /// `complete == false` is returned and the caller should retry with the same value
    /// when the user is idle.
    ///
    /// **Never call this on the main thread.**
    pub fn set_wrap_columns(&self, columns_per_row: u32) -> WrapUpdateResult {
        const ATTEMPTS: usize = 3;
        for _ in 0..ATTEMPTS {
            let (snapshot, version, generation, tab_width) = {
                let doc = self.lock();
                if doc.visual.columns_per_row() == columns_per_row {
                    return WrapUpdateResult {
                        installed_columns_per_row: columns_per_row,
                        version: doc.buffer.version(),
                        complete: true,
                    };
                }
                // `TextBuffer` clones the rope, so this is cheap and does not copy the
                // text while other threads may be editing it.
                (
                    doc.buffer.clone(),
                    doc.buffer.version(),
                    doc.visual_generation,
                    doc.visual.tab_width(),
                )
            };
            let mut rebuilt = VisualIndex::new_with_tab_width(columns_per_row, tab_width);
            rebuilt.rebuild(&snapshot);
            drop(snapshot);
            let mut doc = self.lock();
            if !visual_install_is_current(
                version,
                doc.buffer.version(),
                generation,
                doc.visual_generation,
            ) {
                // Typing or another visual-setting change happened during the rebuild.
                continue;
            }
            doc.visual = rebuilt;
            doc.visual_generation = doc.visual_generation.wrapping_add(1);
            return WrapUpdateResult {
                installed_columns_per_row: columns_per_row,
                version,
                complete: true,
            };
        }
        let doc = self.lock();
        WrapUpdateResult {
            installed_columns_per_row: doc.visual.columns_per_row(),
            version: doc.buffer.version(),
            complete: false,
        }
    }

    /// Visual row of the first segment of logical line `line`.
    ///
    /// Clamped to the document. Does not change the version or any other state.
    pub fn visual_row_of_line(&self, line: u32) -> u32 {
        let doc = self.lock();
        to_u32(fit_usize(doc.visual.visual_row_of_line(line as usize)))
    }

    /// Logical line and segment displayed at visual row `row`.
    ///
    /// `row` is clamped to `0..visual_row_count`. The returned `version` identifies the
    /// text the answer belongs to; a caller that sees it change must use the newest
    /// snapshot instead.
    pub fn line_at_visual_row(&self, row: u32) -> VisualRowLocation {
        let doc = self.lock();
        let location = doc.visual.line_at_visual_row(row as u64);
        VisualRowLocation {
            version: doc.buffer.version(),
            line: to_u32(location.line),
            segment: location.segment,
        }
    }

    /// Number of visual rows in the document.
    pub fn visual_row_count(&self) -> u32 {
        let doc = self.lock();
        to_u32(fit_usize(doc.visual.rows()))
    }

    /// Returns up to `max_utf16_units` UTF-16 code units of text immediately before
    /// the caret. Used by `InputConnection.getTextBeforeCursor`.
    pub fn context_before_cursor(&self, max_utf16_units: u32) -> String {
        let doc = self.lock();
        doc.buffer
            .utf16_context_before(doc.cursor, max_utf16_units as usize)
            .unwrap_or_default()
    }

    /// Returns up to `max_utf16_units` UTF-16 code units of text immediately after
    /// the caret. Used by `InputConnection.getTextAfterCursor`.
    pub fn context_after_cursor(&self, max_utf16_units: u32) -> String {
        let doc = self.lock();
        doc.buffer
            .utf16_context_after(doc.cursor, max_utf16_units as usize)
            .unwrap_or_default()
    }
}

impl EditorSession {
    fn lock(&self) -> MutexGuard<'_, Doc> {
        // A panic while holding the lock must not poison the session for the app.
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Locks the highlight state; always acquired **before** [`Self::lock`].
    fn syntax_lock(&self) -> MutexGuard<'_, SyntaxState> {
        self.syntax
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}
