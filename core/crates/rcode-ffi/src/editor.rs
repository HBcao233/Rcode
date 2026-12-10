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
//! undo history (T-0016).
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
//! (T-0014) widens the requested range instead of making additional calls.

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
/// edits. The cap only bounds memory, not correctness (T-0020 Q-T20-5).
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
/// selection, version or undo history (T-0029, Q-T29-1).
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
    /// Display columns of the whole line (ADR-0003 §1); `0` when soft wrap is off.
    pub display_columns: u32,
    /// Visual rows this line occupies after soft wrap; at least 1, and 1 when wrap is off.
    pub visual_rows: u32,
    /// Resume points for a very long line (ADR-0003 §3); empty for normal lines.
    pub wrap_checkpoints: Vec<WrapCheckpoint>,
}

/// Where wrapping of a very long line may resume (ADR-0003 §3).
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

/// Result of [`EditorSession::set_wrap_columns`] (ADR-0003 §5).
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

/// Result of [`EditorSession::set_tab_width`] (ADR-0007 §5).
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

/// Logical line and segment of one visual row (ADR-0003 §6).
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
    /// logical line count when soft wrap is off (ADR-0003 §6).
    pub visual_row_count: u32,
    /// Global visual row of the first segment of [`Self::first_line`].
    pub first_visual_row: u32,
    /// Highlight spans of the returned window only (T-0020 Q-T20-6).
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
/// when opening a file (T-0012) and passed to [`EditorSession::encode`] when saving.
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
    /// Parse/highlight state, serialised by its own lock (T-0020 Q-T20-5).
    ///
    /// Lock order is always `syntax` then `inner`; the editing paths take only
    /// `inner`, and `viewport` takes only `inner`. A long parse therefore never
    /// blocks typing or opening a document.
    syntax: Mutex<SyntaxState>,
    /// Cancellation epoch for [`Self::refresh_highlight`].
    ///
    /// [`Self::cancel_highlight`] increments it without blocking; a running pass
    /// captured the value it started with and stops as soon as it changes, which
    /// limits cancellation to passes that had already started (ADR-0005 §4).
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
    /// whole session, editing is unaffected (Q-T20-9).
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
    /// The engine is process-wide (ADR-0005 §4): compiling every grammar query
    /// once instead of per open document keeps memory flat in the tab count. A
    /// construction failure is cached by [`rcode_syntax::shared_engine`] too, so
    /// every session degrades to no highlighting after the first attempt
    /// (ADR-0004 §7).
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
/// next pass finishes instead of flashing to plain text on every keystroke
/// (T-0020 flicker fix). [`Self::version`] still says which version the offsets
/// came from.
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
/// here (Q-T20-5): `start_position` from the **new** text (the prefix before the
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
    /// Document-wide visual row index after soft wrap (ADR-0003 §3).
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
    /// Edits applied since the last successful refresh, in order (T-0020 Q-T20-5).
    /// They describe the document as it is now, so the worker can replay them onto
    /// the incremental tree without holding this lock during the parse.
    pending_syntax_edits: Vec<SyntaxTextEdit>,
    /// Last complete highlight of the whole document for one version.
    highlight: Option<HighlightCache>,
}

/// `true` when a visual-index rebuild that started from `(version, generation)` may
/// still be installed (ADR-0007 §5).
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
            // every span on each keystroke (T-0020 flicker fix).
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
        // T-0020 Q-T20-2: the language of the previous file must not leak into the
        // new one. The caller sets the new hint after this call; until then the
        // document is plain text. Old spans and queued edits die with the text.
        doc.reset_syntax(None);
        // Same background step as opening: the visual row index must match the new
        // text before the first viewport is served (ADR-0003 §4).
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
    /// text or the undo history, so a drag may call it on every touch move (T-0031).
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
        // An empty insertion is a no-op even with a selection (Q-T16-4): it must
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
    /// Call this after loading or replacing a document's text (T-0011/T-0012):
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
    /// The app sums this value over all open documents for its global undo budget
    /// (ADR-0005 §5); it is cheap and may be called off the UI thread.
    pub fn history_bytes(&self) -> u64 {
        self.lock().history.byte_len() as u64
    }

    /// Drops the oldest closed undo/redo groups until the history holds at most
    /// `max_bytes` text bytes.
    ///
    /// This is the Rust half of the app's global 128 MiB undo budget (ADR-0005 §5):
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
    /// version or the undo history (T-0029, Q-T29-1).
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
    /// copying the text to Kotlin (T-0029, Q-T29-1).
    pub fn byte_length(&self) -> u32 {
        to_u32(self.lock().buffer.len_bytes())
    }

    /// Sets the highlighting language from a file name (T-0020 Q-T20-2).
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

    /// Parses and highlights the document on the calling thread (T-0020).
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
    /// Failures degrade instead of failing the document (ADR-0004 §7): a missing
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
        // affected the pass it was aimed at (ADR-0005 §4).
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
    /// `complete == false` without installing anything into the highlight cache
    /// (ADR-0005 §4). A pass that starts after this call is **not** cancelled, so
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

        // T-0020 Q-T20-6: the spans of exactly the returned window. Taking them from
        // the same lock as `lines` and `version` makes text and highlighting
        // impossible to pair wrongly in the renderer.
        let version = doc.buffer.version();
        let (spans, highlighted_version, highlight_truncated) = match &doc.highlight {
            // Same document generation: the cache may be one version behind after an
            // edit, but `apply_edit` kept its offsets aligned (widening or trimming
            // the spans the edit touched). Serving it keeps the colours stable while
            // the background pass runs (T-0020 flicker fix).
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

    /// Sets the tab display width of the document index (ADR-0007 §5).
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

    /// Sets the soft-wrap width of the document index (ADR-0003 §5–§6).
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
    /// when the user is idle (Q-T34-6).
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

    /// Visual row of the first segment of logical line `line` (ADR-0003 §6).
    ///
    /// Clamped to the document. Does not change the version or any other state.
    pub fn visual_row_of_line(&self, line: u32) -> u32 {
        let doc = self.lock();
        to_u32(fit_usize(doc.visual.visual_row_of_line(line as usize)))
    }

    /// Logical line and segment displayed at visual row `row` (ADR-0003 §6).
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

    /// Number of visual rows in the document (ADR-0003 §6).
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::syntax::HighlightKind;

    fn session_with(text: &str) -> Arc<EditorSession> {
        let session = EditorSession::new();
        session.move_cursor(0);
        let version = session.insert_text(text.to_string());
        assert!(version > 1);
        // Put the caret back at the end of the inserted text.
        session.move_cursor(text.len() as u32);
        session
    }

    #[test]
    fn empty_document_has_one_line_and_caret_at_zero() {
        let session = EditorSession::new();
        assert_eq!(session.text(), "");
        assert_eq!(session.version(), 1);
        assert_eq!(session.line_count(), 1);
        assert_eq!(
            session.cursor(),
            EditorCursor {
                byte_offset: 0,
                line: 0,
                column_bytes: 0
            }
        );
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.line_count, 1);
        assert_eq!(viewport.lines.len(), 1);
        assert_eq!(viewport.lines[0].text, "");
    }

    #[test]
    fn insert_returns_new_version_and_advances_caret() {
        let session = EditorSession::new();
        let v1 = session.version();
        let v2 = session.insert_text("hello".to_string());
        assert!(v2 > v1);
        assert_eq!(session.text(), "hello");
        assert_eq!(session.cursor().byte_offset, 5);
        let v3 = session.insert_text(" world".to_string());
        assert!(v3 > v2);
        assert_eq!(session.text(), "hello world");
        assert_eq!(session.cursor().byte_offset, 11);
    }

    #[test]
    fn multi_byte_insert_and_delete_use_char_boundaries() {
        let session = session_with("a中文🙂");
        assert_eq!(session.cursor().byte_offset, session.text().len() as u32);
        let v = session.delete_backward();
        assert_eq!(session.text(), "a中文");
        assert_eq!(session.cursor().byte_offset, "a中文".len() as u32);
        assert_eq!(session.version(), v);
        session.delete_backward();
        assert_eq!(session.text(), "a中");
        session.move_cursor(1);
        session.delete_forward();
        assert_eq!(session.text(), "a");
    }

    #[test]
    fn delete_at_document_edges_is_noop() {
        let session = EditorSession::new();
        let version = session.version();
        assert_eq!(session.delete_backward(), version);
        assert_eq!(session.delete_forward(), version);
        assert_eq!(session.text(), "");
    }

    #[test]
    fn replace_range_places_caret_after_insertion() {
        let session = session_with("hello world");
        let start = "hello ".len() as u32;
        let end = "hello world".len() as u32;
        let result = session.replace_range(start, end, "中文".to_string());
        assert!(result.is_ok(), "valid range must be accepted: {result:?}");
        let version = result.unwrap_or_default();
        assert_eq!(session.text(), "hello 中文");
        assert_eq!(session.cursor().byte_offset, session.text().len() as u32);
        assert_eq!(session.version(), version);
    }

    #[test]
    fn replace_range_rejects_invalid_offsets() {
        let session = session_with("中");
        let invalid = session.replace_range(1, 3, "x".to_string());
        assert!(matches!(
            invalid,
            Err(EditorError::NotCharBoundary { offset: 1 })
        ));
        let out_of_bounds = session.replace_range(0, 99, "x".to_string());
        assert!(matches!(
            out_of_bounds,
            Err(EditorError::OutOfBounds { .. })
        ));
        let reversed = session.replace_range(3, 0, "x".to_string());
        assert!(matches!(reversed, Err(EditorError::InvalidRange { .. })));
        // The document must be untouched after rejected edits.
        assert_eq!(session.text(), "中");
    }

    #[test]
    fn move_cursor_clamps_and_snaps_to_char_boundary() {
        let session = session_with("a中b");
        assert_eq!(session.move_cursor(2), 1);
        assert_eq!(session.move_cursor(999), 5);
        // Offset 3 is inside the 3-byte CJK character and snaps down to its start.
        assert_eq!(session.move_cursor(3), 1);
    }

    #[test]
    fn horizontal_movement_counts_scalar_values() {
        let session = session_with("a中🙂b");
        session.move_cursor(0);
        assert_eq!(session.move_cursor_horizontal(2), "a中".len() as u32);
        assert_eq!(session.move_cursor_horizontal(1), "a中🙂".len() as u32);
        assert_eq!(session.move_cursor_horizontal(-2), "a".len() as u32);
        assert_eq!(session.move_cursor_horizontal(-50), 0);
        assert_eq!(session.move_cursor_horizontal(50), "a中🙂b".len() as u32);
    }

    #[test]
    fn vertical_movement_preserves_column_and_clamps() {
        let session = session_with("abcdef\nab\nabcdef");
        session.move_cursor(4); // line 0, column 4
        assert_eq!(session.move_cursor_vertical(1), "abcdef\n".len() as u32 + 2);
        let cursor = session.cursor();
        assert_eq!((cursor.line, cursor.column_bytes), (1, 2));
        let end = session.move_cursor_vertical(10);
        assert_eq!(end, "abcdef\nab\n".len() as u32 + 2);
        assert_eq!(session.move_cursor_vertical(-10), 2);
    }

    #[test]
    fn line_edge_offset_reports_line_bounds() {
        let session = session_with("one\ntwo\nthree");
        assert_eq!(session.line_edge_offset(2, LineEdge::Start), 0);
        assert_eq!(session.line_edge_offset(2, LineEdge::End), 3);
        // A newline byte belongs to the line it terminates.
        assert_eq!(session.line_edge_offset(3, LineEdge::End), 3);
        assert_eq!(session.line_edge_offset(5, LineEdge::Start), 4);
        assert_eq!(session.line_edge_offset(5, LineEdge::End), 7);
        // The last line has no terminator.
        assert_eq!(session.line_edge_offset(9, LineEdge::Start), 8);
        assert_eq!(session.line_edge_offset(9, LineEdge::End), 13);
        // Document end and out-of-range offsets clamp to the last line.
        assert_eq!(session.line_edge_offset(13, LineEdge::End), 13);
        assert_eq!(session.line_edge_offset(999, LineEdge::Start), 8);
        assert_eq!(session.line_edge_offset(999, LineEdge::End), 13);
    }

    #[test]
    fn line_edge_offset_handles_empty_and_trailing_newline_documents() {
        let session = EditorSession::new();
        assert_eq!(session.line_edge_offset(0, LineEdge::Start), 0);
        assert_eq!(session.line_edge_offset(0, LineEdge::End), 0);

        let session = session_with("abc\n");
        assert_eq!(session.line_edge_offset(0, LineEdge::End), 3);
        // The empty last line after the final newline.
        assert_eq!(session.line_edge_offset(4, LineEdge::Start), 4);
        assert_eq!(session.line_edge_offset(4, LineEdge::End), 4);
    }

    #[test]
    fn line_edge_offset_snaps_offsets_to_character_boundaries() {
        let session = session_with("中🙂x\nab");
        // "中" = 3 bytes, "🙂" = 4 bytes, "x" = 1: line 0 is 8 bytes long.
        assert_eq!(session.line_edge_offset(1, LineEdge::Start), 0);
        assert_eq!(session.line_edge_offset(1, LineEdge::End), 8);
        assert_eq!(session.line_edge_offset(4, LineEdge::Start), 0);
        assert_eq!(session.line_edge_offset(4, LineEdge::End), 8);
        assert_eq!(session.line_edge_offset(9, LineEdge::Start), 9);
        assert_eq!(session.line_edge_offset(9, LineEdge::End), 11);
    }

    #[test]
    fn line_edge_queries_do_not_change_caret_selection_or_version() {
        let session = session_with("one\ntwo");
        session.set_selection(0, 2);
        let before = (
            session.version(),
            session.cursor(),
            session.selection(),
            session.can_undo(),
            session.can_redo(),
        );
        let _ = session.line_edge_offset(5, LineEdge::Start);
        let _ = session.line_edge_offset(5, LineEdge::End);
        let _ = session.byte_length();
        assert_eq!(
            (
                session.version(),
                session.cursor(),
                session.selection(),
                session.can_undo(),
                session.can_redo(),
            ),
            before
        );
    }

    #[test]
    fn byte_length_counts_utf8_bytes_of_the_buffer() {
        let session = EditorSession::new();
        assert_eq!(session.byte_length(), 0);

        let session = session_with("a中🙂");
        assert_eq!(session.byte_length(), 8);
    }

    #[test]
    fn byte_length_reflects_bom_and_newline_normalization() {
        let session = EditorSession::new();
        let opened = open_ok(&session, b"\xEF\xBB\xBFa\r\nb");
        assert_eq!(opened.version, session.version());
        assert_eq!(session.byte_length(), 3);
        assert_eq!(session.line_edge_offset(0, LineEdge::End), 1);
        assert_eq!(session.line_edge_offset(0, LineEdge::Start), 0);
        assert_eq!(session.line_edge_offset(3, LineEdge::Start), 2);
    }

    #[test]
    fn viewport_reports_lines_and_start_offsets() {
        let session = session_with("one\ntwo\r\nthree\n");
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.line_count, 4);
        assert_eq!(viewport.first_line, 0);
        let texts: Vec<_> = viewport
            .lines
            .iter()
            .map(|line| line.text.as_str())
            .collect();
        assert_eq!(texts, vec!["one", "two", "three", ""]);
        assert_eq!(viewport.lines[1].start_byte, 4);
        assert_eq!(viewport.lines[2].start_byte, 9);
        assert_eq!(viewport.lines[3].start_byte, 15);

        let tail = session.viewport(2, 1);
        assert_eq!(tail.first_line, 2);
        assert_eq!(tail.lines.len(), 1);
        assert_eq!(tail.lines[0].text, "three");

        let clamped = session.viewport(99, 10);
        assert_eq!(clamped.first_line, 3);
        assert_eq!(clamped.lines.len(), 1);
        assert_eq!(clamped.lines[0].text, "");
    }

    #[test]
    fn viewport_is_tied_to_version() {
        let session = session_with("a");
        let before = session.viewport(0, 1);
        session.insert_text("b".to_string());
        let after = session.viewport(0, 1);
        assert!(after.version > before.version);
        assert_eq!(after.lines[0].text, "ab");
    }

    #[test]
    fn soft_wrap_is_off_by_default() {
        let session = session_with("abcdef\ngh");
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.visual_row_count, 2);
        assert_eq!(viewport.first_visual_row, 0);
        for line in &viewport.lines {
            assert_eq!(line.visual_rows, 1);
            assert_eq!(line.display_columns, 0);
            assert!(line.wrap_checkpoints.is_empty());
        }
        assert_eq!(session.visual_row_count(), 2);
        assert_eq!(session.visual_row_of_line(1), 1);
    }

    #[test]
    fn set_wrap_columns_counts_visual_rows_without_touching_the_document() {
        let session = session_with("abcdef\n中文");
        session.set_selection(1, 3);
        let before = (
            session.version(),
            session.cursor(),
            session.selection(),
            session.can_undo(),
            session.can_redo(),
        );
        let result = session.set_wrap_columns(4);
        assert!(result.complete);
        assert_eq!(result.installed_columns_per_row, 4);
        assert_eq!(result.version, before.0);
        assert_eq!(
            (
                session.version(),
                session.cursor(),
                session.selection(),
                session.can_undo(),
                session.can_redo(),
            ),
            before
        );

        let viewport = session.viewport(0, 10);
        // "abcdef" = 2 rows, "中文" = 1 row.
        assert_eq!(viewport.visual_row_count, 3);
        assert_eq!(viewport.lines[0].display_columns, 6);
        assert_eq!(viewport.lines[0].visual_rows, 2);
        assert_eq!(viewport.lines[1].display_columns, 4);
        assert_eq!(viewport.lines[1].visual_rows, 1);
        assert_eq!(session.visual_row_of_line(1), 2);
        assert_eq!(
            session.line_at_visual_row(1),
            VisualRowLocation {
                version: viewport.version,
                line: 0,
                segment: 1,
            }
        );
        assert_eq!(session.line_at_visual_row(99).line, 1);

        let tail = session.viewport(1, 1);
        assert_eq!(tail.first_visual_row, 2);

        // Turning wrap off restores one row per line and drops the columns.
        let off = session.set_wrap_columns(0);
        assert!(off.complete);
        assert_eq!(session.visual_row_count(), 2);
        assert_eq!(session.viewport(0, 10).lines[0].display_columns, 0);
    }

    #[test]
    fn set_tab_width_uses_the_configured_width_without_touching_the_document() {
        let session = session_with("a\tb\n\t\t");
        session.set_selection(1, 2);
        let before = (
            session.version(),
            session.cursor(),
            session.selection(),
            session.can_undo(),
            session.can_redo(),
        );

        // Soft wrap off: only records the width, so no column data is produced yet.
        let result = session.set_tab_width(2);
        assert!(result.complete);
        assert_eq!(result.installed_tab_width, 2);
        assert_eq!(result.version, before.0);
        assert_eq!(session.viewport(0, 10).lines[0].display_columns, 0);

        // Turning wrap on uses the recorded width.
        assert!(session.set_wrap_columns(80).complete);
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.lines[0].display_columns, 1 + 2 + 1);
        assert_eq!(viewport.lines[1].display_columns, 4);

        // Changing the width while wrapped rebuilds the index.
        let result = session.set_tab_width(8);
        assert!(result.complete);
        assert_eq!(result.installed_tab_width, 8);
        assert_eq!(result.version, before.0);
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.lines[0].display_columns, 1 + 8 + 1);
        assert_eq!(viewport.lines[1].display_columns, 16);

        // Idempotent and clamped to 1..=8.
        assert!(session.set_tab_width(8).complete);
        assert_eq!(session.set_tab_width(0).installed_tab_width, 1);
        assert_eq!(session.set_tab_width(99).installed_tab_width, 8);

        assert_eq!(
            (
                session.version(),
                session.cursor(),
                session.selection(),
                session.can_undo(),
                session.can_redo(),
            ),
            before
        );
    }

    #[test]
    fn tab_width_changes_the_visual_rows_of_a_wrapped_line() {
        let session = session_with("\t\t\t\t");
        assert!(session.set_wrap_columns(4).complete);
        // Four tabs at four columns each: four rows.
        assert_eq!(session.visual_row_count(), 4);

        // At two columns each, two tabs fit per row.
        assert!(session.set_tab_width(2).complete);
        assert_eq!(session.visual_row_count(), 2);
        assert_eq!(session.viewport(0, 1).lines[0].display_columns, 8);
        assert_eq!(session.viewport(0, 1).lines[0].visual_rows, 2);

        // The wrap width rebuild keeps the current tab width.
        assert!(session.set_wrap_columns(8).complete);
        assert_eq!(session.visual_row_count(), 1);
        assert_eq!(session.viewport(0, 1).lines[0].display_columns, 8);
    }

    #[test]
    fn a_rebuild_is_discarded_when_the_text_or_a_visual_install_moves_on() {
        assert!(visual_install_is_current(7, 7, 3, 3));
        // Typing during the rebuild.
        assert!(!visual_install_is_current(7, 8, 3, 3));
        // Another set_wrap_columns / set_tab_width installed first.
        assert!(!visual_install_is_current(7, 7, 3, 4));
        // Both moved on.
        assert!(!visual_install_is_current(7, 8, 3, 4));
    }

    #[test]
    fn a_tab_width_rebuild_loses_to_typing_and_reports_incomplete() {
        // Line 0 never changes, so its display width measures the *installed* tab
        // width even while the rest of the document grows.
        let mut text = String::from("\t\t\t\t\n");
        text.push_str(&"\t\t\t\t\n".repeat(5_000));
        let session = session_with(&text);
        assert!(session.set_wrap_columns(80).complete);
        let before = session.viewport(0, 1).lines[0].display_columns;
        assert_eq!(before, 16);

        // Keep the version moving for the whole call, so every rebuild attempt is
        // invalidated between its snapshot and its install. The writer signals that it
        // is already running before the rebuild starts, so the race cannot be missed.
        let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let started = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let writer = {
            let session = Arc::clone(&session);
            let stop = Arc::clone(&stop);
            let started = Arc::clone(&started);
            std::thread::spawn(move || {
                started.store(true, std::sync::atomic::Ordering::SeqCst);
                while !stop.load(std::sync::atomic::Ordering::Relaxed) {
                    // A paired insert/delete keeps the document size (and so the final
                    // rebuild) stable while every edit still bumps the version.
                    session.insert_text("\n".to_string());
                    session.delete_backward();
                }
            })
        };
        while !started.load(std::sync::atomic::Ordering::SeqCst) {
            std::thread::yield_now();
        }
        let result = session.set_tab_width(8);
        stop.store(true, std::sync::atomic::Ordering::Relaxed);
        assert!(writer.join().is_ok(), "the typing thread panicked");

        // No attempt could install: the old width is still the one in effect.
        assert!(!result.complete);
        assert_eq!(result.installed_tab_width, 4);
        assert_eq!(session.viewport(0, 1).lines[0].display_columns, before);

        // The caller retries when idle and that install succeeds.
        assert!(session.set_tab_width(8).complete);
        assert_eq!(session.viewport(0, 1).lines[0].display_columns, 32);
    }

    #[test]
    #[ignore = "manual 10 MB observation (T-0064)"]
    fn observe_ten_megabyte_tab_width_rebuild() {
        let text = "hello\tworld\t中文🙂\n".repeat(450_000);
        let session = session_with(&text);
        assert!(session.set_wrap_columns(80).complete);
        let started = Instant::now();
        let result = session.set_tab_width(8);
        let elapsed = started.elapsed();
        println!(
            "T-0064 10MB tab-width rebuild: {} ms ({} bytes)",
            elapsed.as_millis(),
            text.len()
        );
        assert!(result.complete);
    }

    #[test]
    fn edits_and_history_keep_the_visual_index_in_sync() {
        let session = session_with("abcdef");
        assert!(session.set_wrap_columns(3).complete);
        assert_eq!(session.visual_row_count(), 2);

        session.insert_text("ghi".to_string());
        assert_eq!(session.visual_row_count(), 3);
        // The two inserts merge into one undo group (500 ms window, no newline), so
        // undo removes the whole text and redo brings all of it back.
        session.undo();
        assert_eq!(session.line_count(), 1);
        assert_eq!(session.visual_row_count(), 1);
        session.redo();
        assert_eq!(session.visual_row_count(), 3);

        session
            .replace_range(0, 0, "\n".to_string())
            .unwrap_or_default();
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.line_count, 2);
        assert_eq!(viewport.lines[0].text, "");
        assert_eq!(viewport.lines[1].text, "abcdefghi");
        assert_eq!(session.visual_row_count(), 4);
    }

    #[test]
    fn open_rebuilds_the_visual_index_with_the_current_width() {
        let session = EditorSession::new();
        assert!(session.set_wrap_columns(2).complete);
        open_ok(&session, b"abcd\nef");
        // "abcd" = 2 rows, "ef" = 1 row.
        assert_eq!(session.visual_row_count(), 3);
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.lines[0].visual_rows, 2);
        assert_eq!(viewport.lines[1].visual_rows, 1);
    }

    #[test]
    fn long_lines_report_checkpoints() {
        let session = session_with(&"a".repeat(600));
        assert!(session.set_wrap_columns(5).complete);
        let viewport = session.viewport(0, 1);
        let line = &viewport.lines[0];
        assert_eq!(line.display_columns, 600);
        assert_eq!(line.visual_rows, 120);
        assert_eq!(line.wrap_checkpoints.len(), 1);
        assert_eq!(line.wrap_checkpoints[0].segment, 64);
        assert_eq!(line.wrap_checkpoints[0].utf16_offset, 320);
    }

    #[test]
    fn short_lines_have_no_checkpoints_and_no_extra_rows() {
        let session = session_with("hello world");
        assert!(session.set_wrap_columns(80).complete);
        let viewport = session.viewport(0, 1);
        assert_eq!(viewport.lines[0].visual_rows, 1);
        assert!(viewport.lines[0].wrap_checkpoints.is_empty());
    }

    #[test]
    fn contexts_use_utf16_units() {
        let session = session_with("a中🙂b");
        // Caret sits after "b" because the helper moved it to the end.
        assert_eq!(session.cursor_utf16_offset(), 5);
        assert_eq!(session.context_before_cursor(1), "b");
        assert_eq!(session.context_before_cursor(2), "b");
        assert_eq!(session.context_before_cursor(4), "中🙂b");
        assert_eq!(session.context_before_cursor(5), "a中🙂b");
        assert_eq!(session.context_before_cursor(0), "");

        session.move_cursor(1); // between "a" and "中"
        assert_eq!(session.cursor_utf16_offset(), 1);
        assert_eq!(session.context_before_cursor(10), "a");
        assert_eq!(session.context_after_cursor(1), "中");
        assert_eq!(session.context_after_cursor(3), "中🙂");
        assert_eq!(session.context_after_cursor(99), "中🙂b");
        assert_eq!(session.context_after_cursor(0), "");
    }

    #[test]
    fn cursor_moves_do_not_change_version() {
        let session = session_with("abc");
        let version = session.version();
        session.move_cursor(1);
        session.move_cursor_horizontal(1);
        session.move_cursor_vertical(1);
        assert_eq!(session.version(), version);
    }

    #[test]
    fn empty_edits_do_not_change_the_version() {
        // Deliberate change from M1.0 (T-0007): no-op edits no longer bump the
        // version, so Kotlin does not redraw for nothing.
        let session = session_with("abc");
        let version = session.version();
        assert_eq!(session.insert_text(String::new()), version);
        let replaced = session.replace_range(1, 1, String::new());
        assert!(
            replaced.is_ok(),
            "empty replace must be accepted: {replaced:?}"
        );
        assert_eq!(replaced.unwrap_or_default(), version);
        assert_eq!(session.delete_range(2, 2).unwrap_or_default(), version);
        assert_eq!(session.text(), "abc");
        assert_eq!(session.version(), version);
    }

    fn format(bom: bool, line_ending: LineEnding) -> DocumentFormat {
        DocumentFormat { bom, line_ending }
    }

    #[test]
    fn encode_empty_document() {
        let session = EditorSession::new();
        let plain = session.encode(format(false, LineEnding::Lf));
        assert!(plain.bytes.is_empty());
        assert_eq!(plain.version, session.version());

        let bom = session.encode(format(true, LineEnding::Lf));
        assert_eq!(bom.bytes, [0xEF, 0xBB, 0xBF]);
    }

    #[test]
    fn encode_uses_bom_and_crlf() {
        let session = session_with("a\nb\n");
        let encoded = session.encode(format(true, LineEnding::CrLf));
        assert_eq!(
            encoded.bytes,
            [0xEF, 0xBB, 0xBF, b'a', b'\r', b'\n', b'b', b'\r', b'\n']
        );
        assert_eq!(encoded.version, session.version());
    }

    #[test]
    fn encode_does_not_change_document_state() {
        let session = session_with("a\n中🙂");
        session.move_cursor(2);
        let text = session.text();
        let cursor = session.cursor();
        let version = session.version();

        let encoded = session.encode(format(true, LineEnding::CrLf));

        assert_eq!(encoded.version, version);
        assert_eq!(session.text(), text);
        assert_eq!(session.cursor(), cursor);
        assert_eq!(session.version(), version);
    }

    #[test]
    fn encode_version_matches_the_encoded_text() {
        let session = session_with("old");
        let first = session.encode(format(false, LineEnding::Lf));
        assert_eq!(first.bytes, b"old");

        session.insert_text(" new".to_string());
        let second = session.encode(format(false, LineEnding::Lf));
        assert!(second.version > first.version);
        assert_eq!(first.bytes, b"old");
        assert_eq!(second.bytes, b"old new");
    }

    #[test]
    fn format_mapping_round_trips() {
        for bom in [false, true] {
            for line_ending in [LineEnding::Lf, LineEnding::CrLf] {
                let ffi = format(bom, line_ending);
                let codec_format: codec::DocumentFormat = ffi.into();
                assert_eq!(DocumentFormat::from(codec_format), ffi);
            }
        }
        assert_eq!(
            codec::LineEnding::from(LineEnding::CrLf),
            codec::LineEnding::CrLf
        );
        assert_eq!(LineEnding::from(codec::LineEnding::Lf), LineEnding::Lf);
    }

    #[test]
    fn undo_and_redo_restore_text_and_caret() {
        let session = EditorSession::new();
        assert_eq!(session.undo(), None);
        assert_eq!(session.redo(), None);
        assert!(!session.can_undo());
        assert!(!session.can_redo());
        let version = session.version();
        assert_eq!(session.undo(), None);
        assert_eq!(session.version(), version);

        session.insert_text("ab".to_string());
        session.end_composition();
        session.move_cursor(0);
        let inserted_version = session.insert_text("X".to_string());
        assert_eq!(session.text(), "Xab");
        session.move_cursor(2);

        let undo_version = session.undo();
        assert!(undo_version.is_some_and(|version| version > inserted_version));
        assert_eq!(session.text(), "ab");
        // The group recorded the caret before its edit (offset 0).
        assert_eq!(session.cursor().byte_offset, 0);
        assert!(session.can_redo());
        assert!(session.can_undo());

        let redo_version = session.redo();
        assert!(redo_version.is_some_and(|version| version > inserted_version));
        assert_eq!(session.text(), "Xab");
        // Redo puts the caret just past the redone text.
        assert_eq!(session.cursor().byte_offset, 1);
        assert!(!session.can_redo());

        // Version is unchanged when there is nothing to undo.
        let version = session.version();
        session.move_cursor(0);
        session.insert_text("Q".to_string());
        session.undo();
        session.redo();
        assert_eq!(session.text(), "QXab");
        assert!(session.version() > version);
    }

    #[test]
    fn undo_then_new_edit_clears_redo() {
        let session = EditorSession::new();
        session.insert_text("a".to_string());
        session.end_composition();
        session.insert_text("b".to_string());
        session.end_composition();
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "a");
        assert!(session.can_redo());

        session.insert_text("c".to_string());
        assert_eq!(session.text(), "ac");
        assert!(!session.can_redo());
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "a");
    }

    #[test]
    fn a_composition_sequence_undoes_as_one_word() {
        let session = EditorSession::new();
        session.begin_composition();
        session.begin_composition();
        let _ = session.replace_range(0, 0, "n".to_string());
        let _ = session.replace_range(1, 1, "i".to_string());
        let _ = session.replace_range(2, 2, "h".to_string());
        let _ = session.replace_range(3, 3, "a".to_string());
        let _ = session.replace_range(4, 4, "o".to_string());
        // Commit: replace the whole composing span with the chosen word.
        let _ = session.replace_range(0, 5, "你好".to_string());
        session.end_composition();
        assert_eq!(session.text(), "你好");
        assert_eq!(session.cursor().byte_offset, "你好".len() as u32);

        let version = session.undo();
        assert!(version.is_some());
        assert_eq!(session.text(), "");
        assert_eq!(session.cursor().byte_offset, 0);
        assert!(!session.can_undo());
    }

    #[test]
    fn cancelled_composition_leaves_no_undo_step() {
        let session = EditorSession::new();
        session.begin_composition();
        let _ = session.replace_range(0, 0, "ni".to_string());
        let _ = session.replace_range(0, 2, String::new());
        session.end_composition();
        assert_eq!(session.text(), "");
        assert!(!session.can_undo());
        assert_eq!(session.undo(), None);
    }

    #[test]
    fn clear_history_makes_the_current_text_the_base() {
        let session = EditorSession::new();
        session.insert_text("abc".to_string());
        let version = session.version();
        session.clear_history();
        assert!(!session.can_undo());
        assert!(!session.can_redo());
        assert_eq!(session.undo(), None);
        assert_eq!(session.version(), version);
        assert_eq!(session.text(), "abc");
    }

    #[test]
    fn undo_and_redo_a_megabyte_group() {
        let session = EditorSession::new();
        let text = "a".repeat(1024 * 1024);
        session.insert_text(text.clone());
        session.end_composition();
        assert_eq!(session.text().len(), text.len());
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "");
        assert_eq!(session.cursor().byte_offset, 0);
        assert!(session.redo().is_some());
        assert_eq!(session.text(), text);
        assert_eq!(session.cursor().byte_offset, text.len() as u32);
    }

    /// A6: every T-0009 fixture round-trips through
    /// `open -> encode(format())`. Mixed line endings are excluded by
    /// Q-T9-2, so all twelve fixtures here have uniform endings.
    #[test]
    fn a6_fixtures_round_trip_through_the_session() {
        const UTF8_BOM: &[u8] = &[0xEF, 0xBB, 0xBF];
        let mut bom_lf = UTF8_BOM.to_vec();
        bom_lf.extend_from_slice(b"line one\nline two\n");
        let mut bom_crlf = UTF8_BOM.to_vec();
        bom_crlf.extend_from_slice(b"line one\r\nline two\r\n");
        let mut bom_emoji = UTF8_BOM.to_vec();
        bom_emoji.extend_from_slice("中文🙂\r\n日本語🚀\r\n".as_bytes());

        let fixtures: [(&str, &[u8]); 12] = [
            ("utf8_lf", b"line one\nline two\n"),
            ("utf8_crlf", b"line one\r\nline two\r\n"),
            ("bom_lf", &bom_lf),
            ("bom_crlf", &bom_crlf),
            ("bom_cjk_and_emoji", &bom_emoji),
            ("no_trailing_newline", b"line one\r\nline two"),
            ("empty", b""),
            ("only_lf", b"\n\n\n"),
            ("only_crlf", b"\r\n\r\n\r\n"),
            ("lone_cr", b"a\rb\r"),
            ("cjk_and_emoji", "中文🙂\r\n🙂🙂\r\n".as_bytes()),
            ("cr_before_crlf", b"a\r\r\nb\r\n"),
        ];
        for (name, bytes) in fixtures {
            let session = EditorSession::new();
            let opened = open_ok(&session, bytes);
            let encoded = session.encode(session.format());
            assert_eq!(encoded.version, opened.version);
            assert_eq!(
                encoded.bytes, bytes,
                "fixture {name} did not round-trip through the session"
            );
            // The format is the decoded one, and it is what `format()` reports.
            assert_eq!(opened.format, session.format());
        }
    }

    // Test helper: fails the test if opening unexpectedly errors.
    #[allow(clippy::panic)]
    fn open_ok(session: &EditorSession, bytes: &[u8]) -> OpenedDocument {
        match session.open(bytes.to_vec()) {
            Ok(opened) => opened,
            Err(error) => panic!("open failed: {error}"),
        }
    }

    #[test]
    fn a_new_session_is_an_empty_untitled_document() {
        let session = EditorSession::new();
        assert_eq!(session.format(), format(false, LineEnding::Lf));
        assert_eq!(session.text(), "");
        assert_eq!(session.line_count(), 1);
        assert_eq!(session.cursor().byte_offset, 0);
        assert!(!session.can_undo());
        assert!(!session.can_redo());
    }

    #[test]
    fn open_normalizes_crlf_and_strips_the_bom() {
        let session = EditorSession::new();
        let opened = open_ok(&session, b"\xEF\xBB\xBFone\r\ntwo\r\n");
        assert_eq!(session.text(), "one\ntwo\n");
        assert_eq!(opened.line_count, 3);
        assert_eq!(session.line_count(), 3);
        assert_eq!(opened.format, format(true, LineEnding::CrLf));
        assert_eq!(session.format(), format(true, LineEnding::CrLf));
        assert_eq!(opened.cursor, session.cursor());
        assert_eq!(opened.cursor.byte_offset, 0);
        assert_eq!((opened.cursor.line, opened.cursor.column_bytes), (0, 0));
        assert_eq!(opened.version, session.version());
    }

    #[test]
    fn open_reports_lf_empty_and_unterminated_files() {
        let session = EditorSession::new();
        let opened = open_ok(&session, b"one\ntwo");
        assert_eq!(session.text(), "one\ntwo");
        assert_eq!(opened.line_count, 2);
        assert_eq!(opened.format, format(false, LineEnding::Lf));

        let opened = open_ok(&session, b"");
        assert_eq!(session.text(), "");
        assert_eq!(opened.line_count, 1);
        assert_eq!(opened.format, format(false, LineEnding::Lf));
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.line_count, 1);
        assert_eq!(viewport.lines[0].text, "");

        // A file without a trailing newline has no extra empty last line.
        let opened = open_ok(&session, b"a\nb");
        assert_eq!(opened.line_count, 2);
        assert_eq!(session.viewport(0, 10).lines[1].text, "b");
    }

    #[test]
    fn open_discards_edits_history_and_caret() {
        let session = EditorSession::new();
        session.insert_text("draft".to_string());
        session.end_composition();
        let before = session.version();
        assert!(session.can_undo());
        session.move_cursor(2);

        let opened = open_ok(&session, b"loaded\nfile\n");
        assert!(opened.version > before);
        assert_eq!(opened.version, session.version());
        assert_eq!(session.text(), "loaded\nfile\n");
        assert_eq!(session.cursor().byte_offset, 0);
        assert!(!session.can_undo(), "opening must not be undoable");
        assert!(!session.can_redo());
        assert_eq!(session.undo(), None);
        assert_eq!(session.redo(), None);
    }

    #[test]
    fn opening_identical_bytes_still_bumps_the_version() {
        let session = EditorSession::new();
        let first = open_ok(&session, b"same\n");
        let second = open_ok(&session, b"same\n");
        assert_eq!(second.version, first.version + 1);
        assert_eq!(session.version(), second.version);
        assert_eq!(session.text(), "same\n");
    }

    #[test]
    fn open_reports_the_offset_of_invalid_utf8() {
        let session = EditorSession::new();
        let result = session.open(b"ok\xFFbad".to_vec());
        assert!(
            matches!(result, Err(EditorError::NotUtf8 { offset: 2 })),
            "expected NotUtf8 at offset 2, got {result:?}"
        );
    }

    #[test]
    fn open_rejects_unsupported_encodings_and_binary() {
        let session = EditorSession::new();
        let cases: [(&[u8], UnsupportedEncodingKind); 5] = [
            (&[0xFF, 0xFE, b'a', 0x00], UnsupportedEncodingKind::Utf16Le),
            (&[0xFE, 0xFF, 0x00, b'a'], UnsupportedEncodingKind::Utf16Be),
            (&[0xFF, 0xFE, 0x00, 0x00], UnsupportedEncodingKind::Utf32Le),
            (&[0x00, 0x00, 0xFE, 0xFF], UnsupportedEncodingKind::Utf32Be),
            (
                b"binary\x00data",
                UnsupportedEncodingKind::Binary { nul_offset: 6 },
            ),
        ];
        for (bytes, expected) in cases {
            let kind = match session.open(bytes.to_vec()) {
                Err(EditorError::UnsupportedEncoding { kind }) => Some(kind),
                _ => None,
            };
            assert_eq!(kind, Some(expected), "input {expected:?} must be rejected");
        }
    }

    #[test]
    fn failed_open_keeps_text_format_caret_version_and_history() {
        let session = EditorSession::new();
        open_ok(&session, b"\xEF\xBB\xBFkeep\r\nme\r\n");
        session.end_composition();
        session.insert_text("!".to_string());
        session.end_composition();
        session.move_cursor(1);

        let text = session.text();
        let format = session.format();
        let cursor = session.cursor();
        let version = session.version();
        assert!(session.can_undo());

        for bad in [
            b"\xFF".to_vec(),
            vec![0xFF, 0xFE, 0x00, 0x00],
            b"nul\x00".to_vec(),
        ] {
            assert!(session.open(bad).is_err());
            assert_eq!(session.text(), text);
            assert_eq!(session.format(), format);
            assert_eq!(session.cursor(), cursor);
            assert_eq!(session.version(), version);
            assert!(session.can_undo());
        }

        // The history still belongs to the document that was open before.
        assert_eq!(session.undo(), Some(version + 1));
    }

    #[test]
    fn open_handles_a_megabyte_document() {
        let session = EditorSession::new();
        let text = "a\n中🙂".repeat(256 * 1024);
        let opened = open_ok(&session, text.as_bytes());
        assert_eq!(opened.line_count as usize, 256 * 1024 + 1);
        assert_eq!(session.text(), text);
        assert_eq!(session.viewport(0, 2).lines[0].text, "a");
    }

    // ------------------------------------------------------------ selection

    // Test helper: asserts the normalized selection returned by the session.
    #[track_caller]
    fn assert_selection(session: &EditorSession, start: usize, end: usize) {
        assert_selection_value(session.selection(), start, end);
    }

    #[track_caller]
    fn assert_selection_value(selection: EditorSelection, start: usize, end: usize) {
        assert_eq!(
            (selection.start_byte as usize, selection.end_byte as usize),
            (start, end)
        );
        assert_eq!(selection.is_empty, start == end);
    }

    // Test helper: byte offset of `needle` in `text`, for readable fixtures.
    #[allow(clippy::panic)]
    fn find(text: &str, needle: &str) -> u32 {
        match text.find(needle) {
            Some(index) => index as u32,
            None => panic!("needle {needle:?} is not in {text:?}"),
        }
    }

    #[test]
    fn a_new_selection_is_empty_and_follows_the_caret() {
        let session = EditorSession::new();
        assert_selection(&session, 0, 0);

        let session = session_with("abc");
        // The fixture leaves the caret at the end of the text.
        assert_selection(&session, 3, 3);
        session.move_cursor(1);
        assert_selection(&session, 1, 1);
    }

    /// S1: endpoints are clamped, snapped and normalized; the focus becomes the caret.
    #[test]
    fn set_selection_normalizes_clamps_and_snaps_endpoints() {
        let session = session_with("a中🙂b");
        let end = session.text().len();

        // Reversed endpoints are normalized; the focus (1) becomes the caret.
        assert_selection_value(session.set_selection(end as u32, 1), 1, end);
        assert_eq!(session.cursor().byte_offset, 1);

        // Out-of-bounds endpoints are clamped to the document length.
        assert_selection_value(session.set_selection(0, u32::MAX), 0, end);
        assert_eq!(session.cursor().byte_offset, end as u32);

        // Offsets inside a multi-byte character snap down to its start: 2 → 1, 5 → 4.
        assert_selection_value(session.set_selection(2, 5), 1, 4);
        assert_eq!(session.cursor().byte_offset, 4);
        // Both endpoints may snap onto the same boundary, which empties the selection.
        assert_selection_value(session.set_selection(2, 3), 1, 1);

        // The returned endpoints are always character boundaries.
        let text = session.text();
        let selection = session.set_selection(u32::MAX, 6);
        assert!(text.is_char_boundary(selection.start_byte as usize));
        assert!(text.is_char_boundary(selection.end_byte as usize));

        let empty = EditorSession::new();
        assert_selection_value(empty.set_selection(u32::MAX, u32::MAX), 0, 0);
        assert_selection_value(empty.set_selection(0, 7), 0, 0);
    }

    /// S2: `select_word_at` uses the buffer's word boundaries and the caret rules.
    #[test]
    fn select_word_at_selects_words_and_folds_on_whitespace() {
        let text = "foo_bar\n$var 中文连续汉字 a+b 123\n";
        let cases: [(&str, &str); 6] = [
            ("bar", "foo_bar"),
            ("$var", "$var"),
            ("中", "中文连续汉字"),
            ("+", "+"),
            ("12", "123"),
            ("_b", "foo_bar"),
        ];
        for (needle, word) in cases {
            let session = session_with(text);
            let at = find(text, needle);
            let start = find(text, word);
            assert_selection_value(
                session.select_word_at(at),
                start as usize,
                (start + word.len() as u32) as usize,
            );
            // The focus end of the selection is the caret.
            assert_eq!(session.cursor().byte_offset, start + word.len() as u32);
        }
    }

    #[test]
    fn select_word_at_on_whitespace_only_moves_the_caret() {
        let text = "foo_bar\n$var 中文连续汉字 a+b 123\n";
        let session = session_with(text);

        // On the newline after `foo_bar`.
        let newline = find(text, "\n");
        assert_selection_value(
            session.select_word_at(newline),
            newline as usize,
            newline as usize,
        );
        assert_eq!(session.cursor().byte_offset, newline);

        // On the space after `$var`.
        let space = find(text, "$var ") + 4;
        assert_selection_value(
            session.select_word_at(space),
            space as usize,
            space as usize,
        );
        assert_eq!(session.cursor().byte_offset, space);

        // The trailing newline and past-the-end offsets also fold at the end.
        let end = text.len() as u32;
        assert_selection_value(session.select_word_at(end), end as usize, end as usize);
        assert_selection_value(session.select_word_at(u32::MAX), end as usize, end as usize);

        // An empty document has nothing to select.
        let empty = EditorSession::new();
        assert_selection_value(empty.select_word_at(0), 0, 0);
        assert_selection_value(empty.select_word_at(u32::MAX), 0, 0);
    }

    /// S3: `selected_text` copies at most `max_bytes` and never splits a character.
    #[test]
    fn selected_text_truncates_on_character_boundaries() {
        let session = session_with("a中🙂b");
        session.set_selection(1, 9);

        assert_eq!(session.selected_text(100), "中🙂b");
        assert_eq!(session.selected_text(8), "中🙂b");
        assert_eq!(session.selected_text(7), "中🙂");
        assert_eq!(session.selected_text(4), "中");
        // Two of the three bytes of the first character do not fit.
        assert_eq!(session.selected_text(2), "");
        assert_eq!(session.selected_text(0), "");

        // Whole document, including the `u32::MAX` upper bound.
        session.set_selection(0, u32::MAX);
        assert_eq!(session.selected_text(u32::MAX), "a中🙂b");

        // No selection: empty string, not the caret character.
        session.move_cursor(2);
        assert_selection(&session, 1, 1);
        assert_eq!(session.selected_text(10), "");
    }

    /// S4: caret-relative edits replace the selection in exactly one undo step.
    #[test]
    fn insert_text_replaces_the_selection_in_one_undo_step() {
        let session = session_with("hello world");
        session.clear_history();
        session.set_selection(6, 11);

        let version = session.insert_text("there".to_string());
        assert_eq!(session.text(), "hello there");
        assert_eq!(session.version(), version);
        assert_eq!(session.cursor().byte_offset, 11);
        assert_selection(&session, 11, 11);

        assert!(session.undo().is_some());
        assert_eq!(session.text(), "hello world");
        assert!(
            !session.can_undo(),
            "replacing a selection must be one step"
        );

        // Redo brings the replacement back and clears the selection.
        session.set_selection(6, 11);
        assert!(session.redo().is_some());
        assert_eq!(session.text(), "hello there");
        assert_selection(&session, 11, 11);
    }

    #[test]
    fn delete_backward_and_forward_delete_only_the_selection() {
        let session = session_with("abcdef");
        session.clear_history();
        session.set_selection(2, 5);
        session.delete_backward();
        assert_eq!(session.text(), "abf");
        assert_eq!(session.cursor().byte_offset, 2);
        assert_selection(&session, 2, 2);
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "abcdef");
        assert!(!session.can_undo());

        let session = session_with("abcdef");
        session.clear_history();
        session.set_selection(1, 4);
        session.delete_forward();
        assert_eq!(session.text(), "aef");
        assert_eq!(session.cursor().byte_offset, 1);
        assert_selection(&session, 1, 1);
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "abcdef");
        assert!(!session.can_undo());
    }

    /// S4 / Q-T16-5: explicit-range edits use the passed range and collapse afterwards.
    #[test]
    fn explicit_range_edits_ignore_the_current_selection() {
        let session = session_with("abcdef");
        session.clear_history();
        session.set_selection(0, 2);
        // Cutting the selection deletes exactly `4..6`, not the selection as well.
        assert!(session.delete_range(4, 6).is_ok());
        assert_eq!(session.text(), "abcd");
        assert_eq!(session.cursor().byte_offset, 4);
        assert_selection(&session, 4, 4);

        session.undo();
        assert_eq!(session.text(), "abcdef");

        session.set_selection(0, 1);
        assert!(session.replace_range(2, 3, "X".to_string()).is_ok());
        assert_eq!(session.text(), "abXdef");
        assert_selection(&session, 3, 3);
    }

    #[test]
    fn noop_edits_keep_the_selection_and_the_version() {
        let session = session_with("abcdef");
        session.set_selection(1, 3);
        let version = session.version();

        assert_eq!(session.insert_text(String::new()), version);
        assert_eq!(
            session
                .replace_range(1, 1, String::new())
                .unwrap_or_default(),
            version
        );
        assert_eq!(session.delete_range(4, 4).unwrap_or_default(), version);
        assert_eq!(session.version(), version);
        assert_eq!(session.text(), "abcdef");
        assert_selection(&session, 1, 3);
    }

    /// S5: selection-only calls leave the version alone.
    #[test]
    fn selection_changes_do_not_change_the_version() {
        let session = session_with("foo bar\nbaz qux");
        session.clear_history();
        let version = session.version();

        session.set_selection(0, 3);
        session.select_word_at(9);
        session.selection();
        session.set_selection(u32::MAX, 0);
        session.select_word_at(u32::MAX);
        let _ = session.selected_text(4);

        assert_eq!(session.version(), version);
        assert!(!session.can_undo(), "the fixture history was cleared");
    }

    /// S5: moving, opening, undoing and redoing clear the selection.
    #[test]
    fn navigation_and_history_clear_the_selection() {
        let session = session_with("abc\ndef");
        session.set_selection(0, 3);
        session.move_cursor(1);
        assert_selection(&session, 1, 1);

        session.set_selection(0, 3);
        session.move_cursor_horizontal(2);
        assert_selection(&session, 5, 5);

        session.set_selection(0, 3);
        session.move_cursor_vertical(1);
        assert_selection(&session, 7, 7);

        session.move_cursor(3);
        session.clear_history();
        session.insert_text("X".to_string());
        session.set_selection(0, 1);
        assert!(session.undo().is_some());
        // Undo restores the caret recorded before the group's edit (3).
        assert_selection(&session, 3, 3);
        session.set_selection(0, 1);
        assert!(session.redo().is_some());
        // Redo leaves the caret just past the redone text (3 + 1).
        assert_selection(&session, 4, 4);

        session.set_selection(0, 3);
        open_ok(&session, b"loaded\n");
        assert_selection(&session, 0, 0);
    }

    /// S5: the viewport carries the selection of the same snapshot.
    #[test]
    fn viewport_selection_matches_lines_cursor_and_version() {
        let session = session_with("one\ntwo\nthree\n");
        session.clear_history();
        session.set_selection(4, 13);

        // The viewport starts on a line after the first selected line.
        let viewport = session.viewport(2, 1);
        assert_eq!(viewport.first_line, 2);
        assert_eq!(viewport.lines[0].text, "three");
        assert_eq!(viewport.version, session.version());
        assert_eq!(viewport.cursor.byte_offset, 13);
        assert_selection_value(viewport.selection, 4, 13);

        session.move_cursor(0);
        let viewport = session.viewport(0, 1);
        assert_eq!(viewport.selection.start_byte, 0);
        assert!(viewport.selection.is_empty);
    }

    /// S6: selection edits inside an IME composition stay one undo group.
    #[test]
    fn composition_grouping_survives_selection_edits() {
        let session = session_with("abc");
        session.clear_history();
        session.begin_composition();
        session.set_selection(1, 3);
        session.insert_text("XY".to_string());
        assert_eq!(session.text(), "aXY");
        assert_selection(&session, 3, 3);
        session.end_composition();

        assert!(session.undo().is_some());
        assert_eq!(session.text(), "abc");
        assert!(!session.can_undo());

        // A selection replaced during a composition keeps merging into the group.
        let session = session_with("abc");
        session.clear_history();
        session.begin_composition();
        session.set_selection(0, 1);
        session.insert_text("XY".to_string());
        session.insert_text("Z".to_string());
        session.end_composition();
        assert_eq!(session.text(), "XYZbc");
        assert!(session.undo().is_some());
        assert_eq!(session.text(), "abc");
    }

    /// S7: extreme inputs are clamped instead of panicking, and stay on boundaries.
    #[test]
    fn selection_calls_never_panic_on_extreme_inputs() {
        let session = EditorSession::new();
        session.set_selection(u32::MAX, 0);
        session.select_word_at(u32::MAX);
        session.selected_text(u32::MAX);
        assert_eq!(session.viewport(u32::MAX, u32::MAX).lines.len(), 1);

        let session = session_with("中🙂");
        let text = session.text();
        for (anchor, focus) in [(u32::MAX, 0), (1, u32::MAX), (u32::MAX, u32::MAX)] {
            let selection = session.set_selection(anchor, focus);
            assert!(selection.start_byte <= selection.end_byte);
            assert!(selection.end_byte as usize <= text.len());
            assert!(text.is_char_boundary(selection.start_byte as usize));
            assert!(text.is_char_boundary(selection.end_byte as usize));
        }
        let word = session.select_word_at(1);
        assert_selection_value(word, 0, 3);
        assert_eq!(session.selected_text(u32::MAX), "中");
    }

    #[test]
    fn failed_open_keeps_the_selection() {
        let session = session_with("keep me");
        session.set_selection(0, 4);
        assert!(session.open(b"\xFF".to_vec()).is_err());
        assert_selection(&session, 0, 4);
        assert_eq!(session.text(), "keep me");
    }

    // ------------------------------------------------- syntax / highlight (T-0020)

    /// Takes the queued edits so a test can assert one edit at a time.
    fn take_syntax_edits(session: &EditorSession) -> Vec<SyntaxTextEdit> {
        std::mem::take(&mut session.lock().pending_syntax_edits)
    }

    #[allow(clippy::panic)]
    fn refresh_now(session: &EditorSession) -> HighlightRefresh {
        match session.refresh_highlight() {
            Ok(refresh) => refresh,
            Err(error) => panic!("refresh_highlight failed: {error}"),
        }
    }

    #[test]
    fn text_edit_positions_cover_insert_replace_delete_and_multibyte() {
        let session = EditorSession::new();
        session.insert_text("ab\ncd\nef".to_string());
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 0,
                old_end_byte: 0,
                new_end_byte: 8,
                start_position: rcode_syntax::Point::new(0, 0),
                old_end_position: rcode_syntax::Point::new(0, 0),
                new_end_position: rcode_syntax::Point::new(2, 2),
            }]
        );

        // Insertion at the start of line 1: the prefix is unchanged, so the start
        // position is the same in the old and the new text.
        session.move_cursor(3);
        session.insert_text("X".to_string());
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 3,
                old_end_byte: 3,
                new_end_byte: 4,
                start_position: rcode_syntax::Point::new(1, 0),
                old_end_position: rcode_syntax::Point::new(1, 0),
                new_end_position: rcode_syntax::Point::new(1, 1),
            }]
        );

        // Deleting it again: `old_end_position` advances over the removed text.
        session.delete_backward();
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 3,
                old_end_byte: 4,
                new_end_byte: 3,
                start_position: rcode_syntax::Point::new(1, 0),
                old_end_position: rcode_syntax::Point::new(1, 1),
                new_end_position: rcode_syntax::Point::new(1, 0),
            }]
        );

        // Replacement by CJK + emoji: byte columns, not character columns.
        let replaced = session.replace_range(3, 5, "中🙂".to_string());
        assert!(replaced.is_ok(), "valid range: {replaced:?}");
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 3,
                old_end_byte: 5,
                new_end_byte: 10,
                start_position: rcode_syntax::Point::new(1, 0),
                old_end_position: rcode_syntax::Point::new(1, 2),
                new_end_position: rcode_syntax::Point::new(1, 7),
            }]
        );
        assert_eq!(session.text(), "ab\n中🙂\nef");
    }

    #[test]
    fn text_edit_positions_cover_multiline_removal_and_empty_lines() {
        let session = EditorSession::new();
        open_ok(&session, b"one\n\ntwo\n");
        assert_eq!(session.text(), "one\n\ntwo\n");

        // Remove "\n\ntwo" starting at the end of line 0: the removed text spans two
        // line breaks, so the old end row is start.row + 2 and its column is the
        // byte count after the last newline.
        let removed = session.delete_range(3, 8);
        assert!(removed.is_ok(), "valid range: {removed:?}");
        assert_eq!(session.text(), "one\n");
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 3,
                old_end_byte: 8,
                new_end_byte: 3,
                start_position: rcode_syntax::Point::new(0, 3),
                old_end_position: rcode_syntax::Point::new(2, 3),
                new_end_position: rcode_syntax::Point::new(0, 3),
            }]
        );

        // Editing an empty line: the edit stays on its own row.
        let inserted = session.replace_range(4, 4, "x".to_string());
        assert!(inserted.is_ok(), "empty range: {inserted:?}");
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 4,
                old_end_byte: 4,
                new_end_byte: 5,
                start_position: rcode_syntax::Point::new(1, 0),
                old_end_position: rcode_syntax::Point::new(1, 0),
                new_end_position: rcode_syntax::Point::new(1, 1),
            }]
        );
    }

    #[test]
    fn undo_and_redo_queue_their_edits() {
        let session = EditorSession::new();
        session.insert_text("abc".to_string());
        session.end_composition();
        let _ = take_syntax_edits(&session);

        assert!(session.undo().is_some());
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 0,
                old_end_byte: 3,
                new_end_byte: 0,
                start_position: rcode_syntax::Point::new(0, 0),
                old_end_position: rcode_syntax::Point::new(0, 3),
                new_end_position: rcode_syntax::Point::new(0, 0),
            }]
        );

        assert!(session.redo().is_some());
        assert_eq!(
            take_syntax_edits(&session),
            vec![SyntaxTextEdit {
                start_byte: 0,
                old_end_byte: 0,
                new_end_byte: 3,
                start_position: rcode_syntax::Point::new(0, 0),
                old_end_position: rcode_syntax::Point::new(0, 0),
                new_end_position: rcode_syntax::Point::new(0, 3),
            }]
        );
    }

    #[test]
    fn noop_edits_queue_nothing() {
        let session = session_with("abc");
        let _ = take_syntax_edits(&session);
        assert_eq!(session.insert_text(String::new()), session.version());
        assert_eq!(
            session.delete_range(1, 1).unwrap_or_default(),
            session.version()
        );
        assert!(take_syntax_edits(&session).is_empty());
    }

    #[test]
    fn open_clears_language_edits_cache_and_generation() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() {}\n");
        assert_eq!(
            session.set_language_hint(Some("main.rs".to_string())),
            Some(SyntaxLanguage::Rust)
        );
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert!(refresh.span_count > 0);
        let before = session.viewport(0, 10);
        assert_eq!(before.highlighted_version, before.version);
        assert!(!before.spans.is_empty());

        session.insert_text("// x".to_string());
        assert!(!session.lock().pending_syntax_edits.is_empty());
        let generation = session.lock().syntax_generation;

        open_ok(&session, b"{\"k\": 1}\n");
        let doc = session.lock();
        assert_eq!(doc.syntax_language, None, "a new file starts as plain text");
        assert!(doc.pending_syntax_edits.is_empty());
        assert!(doc.highlight.is_none());
        assert!(doc.syntax_generation > generation);
        drop(doc);

        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.highlighted_version, 0);
        assert!(viewport.spans.is_empty());
    }

    #[test]
    fn language_hint_maps_extensions_and_none_is_plain_text() {
        let session = EditorSession::new();
        assert_eq!(session.set_language_hint(None), None);
        assert_eq!(session.set_language_hint(Some("README".to_string())), None);
        assert_eq!(session.set_language_hint(Some("a.txt".to_string())), None);
        assert_eq!(
            session.set_language_hint(Some("Main.KT".to_string())),
            Some(SyntaxLanguage::Kotlin)
        );
        assert_eq!(
            session.set_language_hint(Some("a.test.py".to_string())),
            Some(SyntaxLanguage::Python)
        );
        assert_eq!(
            session.set_language_hint(Some("notes.md".to_string())),
            Some(SyntaxLanguage::Markdown)
        );
        assert_eq!(
            session.set_language_hint(Some("data.json".to_string())),
            Some(SyntaxLanguage::Json)
        );

        // Plain text: a refresh is a cheap no-op with an empty cache.
        session.set_language_hint(None);
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert_eq!(refresh.span_count, 0);
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.highlighted_version, 0);
        assert!(viewport.spans.is_empty());
    }

    #[test]
    fn language_hint_does_not_change_text_caret_or_version() {
        let session = session_with("fn main() {}\n");
        session.set_selection(0, 2);
        let before = (
            session.text(),
            session.version(),
            session.cursor(),
            session.selection(),
            session.can_undo(),
        );
        assert_eq!(
            session.set_language_hint(Some("main.rs".to_string())),
            Some(SyntaxLanguage::Rust)
        );
        assert_eq!(
            (
                session.text(),
                session.version(),
                session.cursor(),
                session.selection(),
                session.can_undo(),
            ),
            before
        );
    }

    #[test]
    fn refresh_applies_the_queue_and_serves_window_spans() {
        let session = EditorSession::new();
        let text = "fn one() {}\nfn two() {}\nfn three() {}\n".to_string();
        open_ok(&session, text.as_bytes());
        assert_eq!(
            session.set_language_hint(Some("main.rs".to_string())),
            Some(SyntaxLanguage::Rust)
        );

        let first = refresh_now(&session);
        assert!(first.complete, "no edit while parsing");
        assert!(first.span_count > 0);
        assert!(!first.fallback_full);

        let all = session.viewport(0, 10);
        assert_eq!(all.highlighted_version, all.version);
        assert_eq!(all.spans.len(), first.span_count as usize);
        assert_spans_are_sorted_and_inside(&all.spans, 0, text.len() as u32);

        // A window that starts on line 1 only returns spans of that window.
        let window = session.viewport(1, 1);
        assert_eq!(window.highlighted_version, window.version);
        let start = window.lines[0].start_byte;
        let end = start + window.lines[0].text.len() as u32 + 1;
        assert_spans_are_sorted_and_inside(&window.spans, start, end);
        assert!(
            all.spans.len() > window.spans.len(),
            "the full window has more spans than one line"
        );

        // Edits are applied by the next refresh; the result is complete again.
        session.move_cursor(0);
        session.insert_text("// comment\n".to_string());
        let second = refresh_now(&session);
        assert!(second.complete);
        assert_eq!(
            session.viewport(0, 10).highlighted_version,
            session.version()
        );
        let after = session.viewport(0, 1);
        assert!(
            after
                .spans
                .iter()
                .any(|span| span.kind == HighlightKind::Comment),
            "the new comment must be highlighted: {:?}",
            after.spans
        );
    }

    #[test]
    fn edits_keep_the_previous_spans_until_the_next_pass() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() {}\n");
        session.set_language_hint(Some("main.rs".to_string()));
        let first = refresh_now(&session);
        assert!(first.complete);
        let previous = session.version();
        assert!(!session.viewport(0, 10).spans.is_empty());

        // Typing inside the function name widens that token's span; every span stays
        // aligned and is served one version behind, so the screen does not flash to
        // plain text while the background pass runs (T-0020 flicker fix).
        let at = session.text().find("main").unwrap_or(3) as u32 + 1;
        session.move_cursor(at);
        session.insert_text("x".to_string());
        let viewport = session.viewport(0, 10);
        assert_eq!(viewport.highlighted_version, previous);
        assert!(!viewport.spans.is_empty());
        assert!(
            viewport
                .spans
                .iter()
                .any(|span| span.start_byte <= at && at < span.end_byte),
            "the edited token keeps its colour: {:?}",
            viewport.spans
        );
        assert_spans_are_sorted_and_inside(&viewport.spans, 0, session.byte_length());

        // The next completed pass replaces the shifted cache.
        let second = refresh_now(&session);
        assert!(second.complete);
        assert_eq!(session.viewport(0, 10).highlighted_version, second.version);
    }

    #[test]
    fn undo_and_redo_shift_the_cached_spans() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() {}\nfn other() {}\n");
        session.set_language_hint(Some("main.rs".to_string()));
        assert!(refresh_now(&session).complete);
        let version = session.version();
        let before = session.viewport(0, 10).spans;

        // Insert a whole line at the top: every span shifts by its byte length.
        session.move_cursor(0);
        session.insert_text("// added\n".to_string());
        let shifted = session.viewport(0, 10);
        assert_eq!(shifted.highlighted_version, version);
        assert_eq!(shifted.spans.len(), before.len());
        assert_spans_are_sorted_and_inside(&shifted.spans, 0, session.byte_length());

        // Undo removes it again; the cache shifts back.
        assert!(session.undo().is_some());
        let restored = session.viewport(0, 10);
        assert_eq!(restored.highlighted_version, version);
        assert_eq!(restored.spans, before);
    }

    #[test]
    fn invalid_queued_edit_degrades_to_a_full_pass() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() {}\n");
        session.set_language_hint(Some("main.rs".to_string()));
        assert!(refresh_now(&session).complete);

        // A bogus edit (start > old_end) must be logged and dropped, not panic.
        session.lock().pending_syntax_edits.push(SyntaxTextEdit {
            start_byte: 5,
            old_end_byte: 1,
            new_end_byte: 5,
            start_position: rcode_syntax::Point::new(0, 5),
            old_end_position: rcode_syntax::Point::new(0, 1),
            new_end_position: rcode_syntax::Point::new(0, 5),
        });
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert!(refresh.span_count > 0, "the full pass still highlights");
        assert!(take_syntax_edits(&session).is_empty());
    }

    #[test]
    fn incremental_refresh_reports_incremental_stats() {
        let session = EditorSession::new();
        let text = "fn handler(value: usize) -> usize { value + 1 }\n".repeat(100);
        open_ok(&session, text.as_bytes());
        session.set_language_hint(Some("bench.rs".to_string()));
        assert!(refresh_now(&session).complete);

        // Insert inside an identifier, which keeps the document valid Rust.
        let at = text.find("handler").unwrap_or(3) + 1;
        session.move_cursor(at as u32);
        session.insert_text("x".to_string());
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert!(
            !refresh.fallback_full,
            "an ordinary edit must stay incremental"
        );
        let stats = session
            .syntax_lock()
            .session
            .as_ref()
            .map(|session| session.stats());
        assert!(stats.is_some_and(|stats| stats.queried_bytes < text.len() as u64));
    }

    #[test]
    fn appending_a_comment_stays_incremental() {
        let session = EditorSession::new();
        let text = "fn handler(value: usize) -> usize { value + 1 }\n".repeat(100);
        open_ok(&session, text.as_bytes());
        session.set_language_hint(Some("bench.rs".to_string()));
        assert!(refresh_now(&session).complete);

        // The caret is at the end after `open`; append a comment, which keeps the
        // document valid.
        session.insert_text("// note\n".to_string());
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert!(!refresh.fallback_full, "appending must stay incremental");
        let stats = session
            .syntax_lock()
            .session
            .as_ref()
            .map(|session| session.stats());
        assert!(stats.is_some_and(|stats| stats.queried_bytes < text.len() as u64));
    }

    #[test]
    fn viewport_truncates_a_window_with_too_many_spans() {
        let session = EditorSession::new();
        let text = "a".repeat(2 * (MAX_WINDOW_SPANS + 10));
        open_ok(&session, text.as_bytes());
        let version = session.version();
        let generation = session.lock().syntax_generation;
        let spans = (0..MAX_WINDOW_SPANS + 10)
            .map(|index| HighlightSpan {
                start_byte: index as u32 * 2,
                end_byte: index as u32 * 2 + 1,
                kind: HighlightKind::Other,
            })
            .collect();
        session.lock().highlight = Some(HighlightCache {
            generation,
            version,
            spans,
        });

        let viewport = session.viewport(0, 1);
        assert!(viewport.highlight_truncated);
        assert_eq!(viewport.spans.len(), MAX_WINDOW_SPANS);
        assert_eq!(viewport.highlighted_version, version);
        assert_spans_are_sorted_and_inside(&viewport.spans, 0, text.len() as u32);
    }

    #[test]
    fn viewport_clips_spans_that_straddle_the_window() {
        let session = EditorSession::new();
        open_ok(&session, b"abcdefghij\n");
        let version = session.version();
        let generation = session.lock().syntax_generation;
        session.lock().highlight = Some(HighlightCache {
            generation,
            version,
            spans: vec![
                HighlightSpan {
                    start_byte: 0,
                    end_byte: 4,
                    kind: HighlightKind::Keyword,
                },
                HighlightSpan {
                    start_byte: 7,
                    end_byte: 11,
                    kind: HighlightKind::String,
                },
            ],
        });
        // Line 0 covers bytes 0..=11 (text 10 bytes + newline): both spans fit.
        let full = session.viewport(0, 1);
        assert_eq!(full.spans.len(), 2);
        assert_eq!((full.spans[0].start_byte, full.spans[0].end_byte), (0, 4));
        assert_eq!((full.spans[1].start_byte, full.spans[1].end_byte), (7, 11));

        // A window that starts at byte 6 (line 1) clips a span straddling its left
        // edge and drops anything outside it.
        open_ok(&session, b"abcde\nfghij\n");
        let version = session.version();
        let generation = session.lock().syntax_generation;
        session.lock().highlight = Some(HighlightCache {
            generation,
            version,
            spans: vec![HighlightSpan {
                start_byte: 2,
                end_byte: 9,
                kind: HighlightKind::Keyword,
            }],
        });
        let window = session.viewport(1, 1);
        assert_eq!(window.lines[0].start_byte, 6);
        assert_eq!(window.spans.len(), 1);
        assert_eq!(
            (window.spans[0].start_byte, window.spans[0].end_byte),
            (6, 9),
            "the span is clipped to the window start"
        );
    }

    #[test]
    fn history_bytes_does_not_change_the_document() {
        let session = EditorSession::new();
        assert_eq!(session.history_bytes(), 0);
        session.insert_text("abc".into());
        session.end_composition();
        let version = session.version();
        let cursor = session.cursor();
        let selection = session.selection();
        let format = session.format();
        assert_eq!(session.history_bytes(), 3);
        assert_eq!(session.version(), version);
        assert_eq!(session.cursor(), cursor);
        assert_eq!(session.selection(), selection);
        assert_eq!(session.format(), format);
        assert_eq!(session.text(), "abc");
    }

    #[test]
    fn trim_history_to_above_the_current_size_is_a_noop() {
        let session = EditorSession::new();
        session.insert_text("abc".into());
        session.end_composition();
        session.insert_text("de".into());
        session.end_composition();
        let before = session.history_bytes();
        let trim = session.trim_history_to(before);
        assert_eq!(
            trim,
            HistoryTrim {
                remaining_bytes: before,
                groups_removed: 0,
            }
        );
        assert_eq!(session.history_bytes(), before);
    }

    #[test]
    fn trim_history_to_zero_drops_the_oldest_groups_only() {
        let session = EditorSession::new();
        session.insert_text("abc".into());
        session.end_composition();
        session.insert_text("de".into());
        session.end_composition();
        let version = session.version();
        let format = session.format();
        session.set_selection(1, 4);
        let cursor = session.cursor();
        let selection = session.selection();

        let trim = session.trim_history_to(0);
        assert_eq!(trim.groups_removed, 1);
        assert_eq!(trim.remaining_bytes, 2);
        assert_eq!(session.history_bytes(), 2);
        // Only the history changed.
        assert_eq!(session.text(), "abcde");
        assert_eq!(session.version(), version);
        assert_eq!(session.cursor(), cursor);
        assert_eq!(session.selection(), selection);
        assert_eq!(session.format(), format);
        // The newest group is still undoable; the dropped one is gone.
        assert!(session.can_undo());
        assert_eq!(session.undo(), Some(version + 1));
        assert_eq!(session.text(), "abc");
        assert!(!session.can_undo());
    }

    #[test]
    fn trim_history_to_zero_keeps_the_newest_single_group() {
        let session = EditorSession::new();
        session.insert_text("abc".into());
        session.end_composition();
        let trim = session.trim_history_to(0);
        assert_eq!(trim.groups_removed, 0);
        assert_eq!(trim.remaining_bytes, 3);
        assert!(session.can_undo());
    }

    #[test]
    fn trim_history_counts_redo_groups_and_keeps_the_newest() {
        let session = EditorSession::new();
        session.insert_text("abc".into());
        session.end_composition();
        session.insert_text("de".into());
        session.end_composition();
        let after_two = session.version();
        assert_eq!(session.undo(), Some(after_two + 1));
        assert_eq!(session.text(), "abc");
        assert!(session.can_redo());
        assert!(session.can_undo());

        let trim = session.trim_history_to(0);
        assert_eq!(trim.groups_removed, 1);
        assert_eq!(trim.remaining_bytes, 2);
        assert!(!session.can_undo());
        assert!(session.can_redo());
        assert_eq!(session.redo(), Some(after_two + 2));
        assert_eq!(session.text(), "abcde");
    }

    #[test]
    fn trim_history_keeps_the_open_composition_group() {
        let session = EditorSession::new();
        session.begin_composition();
        session.insert_text("ab".into());
        // Still composing: the group is open and must not be dropped.
        let trim = session.trim_history_to(0);
        assert_eq!(trim.groups_removed, 0);
        assert_eq!(trim.remaining_bytes, 2);
        session.insert_text("c".into());
        session.end_composition();
        assert!(session.can_undo());
        let version = session.version();
        assert_eq!(session.undo(), Some(version + 1));
        assert_eq!(session.text(), "");
    }

    #[test]
    #[allow(clippy::panic)]
    fn sessions_share_one_process_wide_engine() {
        let first = EditorSession::new();
        let second = EditorSession::new();
        let engine_a = match first.syntax_lock().engine() {
            Ok(engine) => engine,
            Err(error) => panic!("engine unavailable: {error}"),
        };
        let engine_b = match second.syntax_lock().engine() {
            Ok(engine) => engine,
            Err(error) => panic!("engine unavailable: {error}"),
        };
        assert!(Arc::ptr_eq(&engine_a, &engine_b));
    }

    #[test]
    fn release_highlight_keeps_or_drops_the_span_cache() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() { let x = 1; }\n");
        session.set_language_hint(Some("main.rs".to_string()));
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        let version = session.version();
        let generation = session.lock().syntax_generation;
        let spans_before = session.viewport(0, 1).spans.len();
        assert!(spans_before > 0, "the fixture must produce spans");
        let text = session.text();

        // keep_span_cache = true: the tree is gone, the old colours survive and
        // the generation is untouched (Q17).
        session.release_highlight(true);
        assert!(session.syntax_lock().session.is_none());
        assert_eq!(session.lock().syntax_generation, generation);
        assert!(session.lock().highlight.is_some());
        let kept = session.viewport(0, 1);
        assert_eq!(kept.highlighted_version, version);
        assert_eq!(kept.spans.len(), spans_before);
        assert_eq!(session.text(), text);
        assert_eq!(session.version(), version);

        // The next refresh rebuilds the incremental tree from a full parse.
        let again = refresh_now(&session);
        assert!(again.complete);

        // keep_span_cache = false: the cache and its generation are invalidated.
        session.release_highlight(false);
        assert!(session.syntax_lock().session.is_none());
        assert!(session.lock().highlight.is_none());
        assert_ne!(session.lock().syntax_generation, generation);
        assert_eq!(session.viewport(0, 1).highlighted_version, 0);
        assert_eq!(session.text(), text);
        assert_eq!(session.version(), version);
    }

    #[test]
    fn cancel_highlight_does_not_cancel_a_later_pass() {
        let session = EditorSession::new();
        open_ok(&session, b"fn main() {}\n");
        session.set_language_hint(Some("main.rs".to_string()));
        session.cancel_highlight();
        let refresh = refresh_now(&session);
        assert!(refresh.complete);
        assert!(refresh.span_count > 0);
    }

    #[test]
    #[allow(clippy::panic)]
    fn cancel_highlight_stops_a_running_pass_and_the_next_one_completes() {
        let session = EditorSession::new();
        let text = "fn main() { let x = 1; }\n".repeat(40_000);
        open_ok(&session, text.as_bytes());
        session.set_language_hint(Some("main.rs".to_string()));
        let version = session.version();

        let worker = Arc::clone(&session);
        let handle = std::thread::spawn(move || worker.refresh_highlight());
        // Long enough that the worker has taken the epoch and started parsing; a
        // 1 MB debug parse cannot finish this quickly.
        std::thread::sleep(std::time::Duration::from_millis(100));
        let cancel_started = Instant::now();
        session.cancel_highlight();
        let result = match handle.join() {
            Ok(Ok(refresh)) => refresh,
            Ok(Err(error)) => panic!("refresh_highlight failed: {error}"),
            Err(_) => panic!("the highlight worker panicked"),
        };
        let latency = cancel_started.elapsed();
        eprintln!("cancel latency: {latency:?}");

        assert!(!result.complete, "the cancelled pass must not complete");
        assert_eq!(result.span_count, 0);
        assert_eq!(session.version(), version);
        assert!(
            latency < std::time::Duration::from_millis(1_000),
            "cancellation took {latency:?}"
        );

        // The cancelled tree was dropped; the next pass is a complete full parse.
        let next = refresh_now(&session);
        assert!(next.complete);
        assert!(next.span_count > 0);
    }

    #[track_caller]
    fn assert_spans_are_sorted_and_inside(spans: &[HighlightSpan], start: u32, end: u32) {
        let mut previous_end = start;
        for span in spans {
            assert!(span.start_byte < span.end_byte, "empty span {span:?}");
            assert!(span.start_byte >= start, "span before the window: {span:?}");
            assert!(span.end_byte <= end, "span past the window: {span:?}");
            assert!(span.start_byte >= previous_end, "spans overlap: {span:?}");
            previous_end = span.end_byte;
        }
    }
}
