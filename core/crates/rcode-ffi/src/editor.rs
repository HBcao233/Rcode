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
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Instant;

use rcode_buffer::{BufferError, History, TextBuffer, VisualIndex};
use rcode_fs::codec;

/// Upper bound for one viewport request, so a bad caller cannot allocate without limit.
const MAX_VIEWPORT_LINES: u32 = 10_000;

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
    /// `false` when the text changed during every rebuild attempt; the caller keeps
    /// the old index and retries with the same value when the user is idle.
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

/// One editing session for a single document. Thread-safe; created from Kotlin as
/// `EditorSession()`, which starts with an empty `untitled.txt`.
#[derive(uniffi::Object)]
pub struct EditorSession {
    inner: Mutex<Doc>,
}

/// Number of bytes above which an `usize` length or offset is reported as
/// `u32::MAX`. M1 files are far below 4 GiB; saturating keeps the mapping
/// total without silently wrapping.
fn to_u32(value: usize) -> u32 {
    value.min(u32::MAX as usize) as u32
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
    /// width changes.
    visual: VisualIndex,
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
        }
    }

    /// Records a successful edit; `caret_before` is the caret before the edit.
    fn record(&mut self, edit: &rcode_buffer::Edit, inserted: &str, caret_before: usize) {
        self.history
            .record(edit, inserted, caret_before, Instant::now());
        self.visual.apply_edit(&self.buffer, edit);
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
            .collect();
        EditorViewport {
            version: doc.buffer.version(),
            line_count: to_u32(line_count),
            first_line: to_u32(first),
            lines,
            cursor: doc.cursor_info(),
            selection: doc.selection_info(),
            visual_row_count: to_u32(fit_usize(doc.visual.rows())),
            first_visual_row: to_u32(fit_usize(doc.visual.visual_row_of_line(first))),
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
    /// only when the version did not change, so typing never blocks. If the text moved
    /// on during all three attempts, `complete == false` is returned and the caller
    /// should retry with the same value when the user is idle (Q-T34-6).
    ///
    /// **Never call this on the main thread.**
    pub fn set_wrap_columns(&self, columns_per_row: u32) -> WrapUpdateResult {
        const ATTEMPTS: usize = 3;
        for _ in 0..ATTEMPTS {
            let (snapshot, version) = {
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
                (doc.buffer.clone(), doc.buffer.version())
            };
            let mut rebuilt = VisualIndex::new(columns_per_row);
            rebuilt.rebuild(&snapshot);
            drop(snapshot);
            let mut doc = self.lock();
            if doc.buffer.version() != version {
                // Typing happened during the rebuild: discard and try again.
                continue;
            }
            doc.visual = rebuilt;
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
}

#[cfg(test)]
mod tests {
    use super::*;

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
}
