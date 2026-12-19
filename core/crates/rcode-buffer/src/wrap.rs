//! Display-column model and soft-wrap segmentation.
//!
//! Soft wrap turns one logical line into one or more **segments** (visual rows). The
//! rules are normative for both sides of the FFI: Kotlin's `SoftWrap` implements the
//! same algorithm with `android.icu`, and the shared fixtures in
//! `core/tests/fixtures/soft-wrap/` pin the two together.
//!
//! Units: a *column* is one display cell of a monospace font, not a byte, a UTF-16
//! unit or a Unicode scalar. A tab advances the configured `tab_width` columns
//! (default 4; replaces the fixed-width rule of §1); East Asian Wide
//! (W) and Fullwidth (F) scalars take two; combining marks, format characters and
//! control characters take none; everything else (ambiguity included) takes one. A
//! space always takes one column, whatever `tab_width` is. A grapheme cluster is the
//! atomic unit of a line break: a break never splits a surrogate pair, a ZWJ sequence
//! or a base character plus its combining marks.
//!
//! Known limitation: a ZWJ emoji sequence counts every emoji scalar as
//! two columns, so it may wrap earlier than it is drawn.

#[cfg(test)]
mod tests;

use std::ops::Range;

use unicode_general_category::GeneralCategory;
use unicode_general_category::get_general_category;
use unicode_width::UnicodeWidthChar;

/// Default columns a `\t` expands to (mirrors Kotlin
/// `EditorViewSettings.DEFAULT_TAB_WIDTH`).
pub const DEFAULT_TAB_WIDTH: u32 = 4;

/// Lower bound of the tab width setting.
pub const MIN_TAB_WIDTH: u32 = 1;

/// Upper bound of the tab width setting.
pub const MAX_TAB_WIDTH: u32 = 8;

/// Clamps a requested tab width into [`MIN_TAB_WIDTH`]..=[`MAX_TAB_WIDTH`].
pub fn clamp_tab_width(tab_width: u32) -> u32 {
    tab_width.clamp(MIN_TAB_WIDTH, MAX_TAB_WIDTH)
}

/// How many code points the fallback search may retreat.
pub const FALLBACK_CODE_POINTS: usize = 8;

/// Segment interval between two [`WrapCheckpoint`]s of a very long line.
pub const CHECKPOINT_SEGMENTS: u32 = 64;

/// One wrapped segment of a logical line: a UTF-8 byte range inside that line.
///
/// `start_byte == end_byte` for the single segment of an empty line. Ranges are
/// half-open and never split a grapheme cluster.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Segment {
    /// First byte of the segment, relative to the start of the logical line.
    pub start_byte: usize,
    /// Byte just past the segment, relative to the start of the logical line.
    pub end_byte: usize,
}

impl Segment {
    /// Byte range of the segment.
    pub fn range(&self) -> Range<usize> {
        self.start_byte..self.end_byte
    }
}

/// Where wrapping of a very long line may resume without scanning from its start.
///
/// Produced when a line has more than [`CHECKPOINT_SEGMENTS`] segments: every
/// [`CHECKPOINT_SEGMENTS`]-th segment start gets one entry. Renderers wrap from the
/// latest checkpoint at or before the target segment, so the cost of reaching a deep
/// segment stays bounded.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WrapCheckpoint {
    /// Segment index this checkpoint starts at (a multiple of [`CHECKPOINT_SEGMENTS`]).
    pub segment: u32,
    /// UTF-16 offset of the segment start inside the line.
    pub utf16_offset: u32,
}

/// Wrapping result for one logical line: columns, visual rows and checkpoints.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LineWrap {
    /// Display columns of the whole line (0 when wrapping is off).
    pub display_columns: u32,
    /// Number of visual rows, always at least 1.
    pub rows: u32,
    /// Resume points for a very long line, ascending by segment; empty for normal lines.
    pub checkpoints: Box<[WrapCheckpoint]>,
}

/// Display columns of one scalar.
///
/// Only `\t` uses `tab_width` (clamped to 1..=8); a space is always one column.
pub fn char_columns(ch: char, tab_width: u32) -> u32 {
    if ch == '\t' {
        return clamp_tab_width(tab_width);
    }
    match ch.width() {
        Some(width) => width as u32,
        // Control characters have no advance (`Cc` counts 0).
        None => 0,
    }
}

/// Display columns of `text`, saturating at [`u32::MAX`].
pub fn display_columns(text: &str, tab_width: u32) -> u32 {
    text.chars().fold(0u32, |total, ch| {
        total.saturating_add(char_columns(ch, tab_width))
    })
}

/// `true` when a line break may be placed after a cluster ending in `ch`.
///
/// Whitespace (`White_Space`, which includes `\t`) and punctuation (general category
/// `P*`) qualify.
pub fn is_break_character(ch: char) -> bool {
    if ch.is_whitespace() {
        return true;
    }
    matches!(
        get_general_category(ch),
        GeneralCategory::ConnectorPunctuation
            | GeneralCategory::DashPunctuation
            | GeneralCategory::OpenPunctuation
            | GeneralCategory::ClosePunctuation
            | GeneralCategory::InitialPunctuation
            | GeneralCategory::FinalPunctuation
            | GeneralCategory::OtherPunctuation
    )
}

/// Columns of one grapheme cluster: the sum of its scalars' columns.
fn cluster_columns(cluster: &str, tab_width: u32) -> u32 {
    cluster.chars().fold(0u32, |total, ch| {
        total.saturating_add(char_columns(ch, tab_width))
    })
}

/// `true` when a break may follow `cluster`: its last scalar is a break character.
fn cluster_breaks_after(cluster: &str) -> bool {
    cluster.chars().next_back().is_some_and(is_break_character)
}

/// Scans one segment starting at the grapheme boundary `start`.
///
/// Returns the segment end (the next segment's start byte), its display columns, the
/// UTF-16 offset at that end, and whether the line continues past it. A fallback split
/// point is only used when the clusters after it total at most
/// [`FALLBACK_CODE_POINTS`] code points.
fn scan_segment(
    text: &str,
    start: usize,
    start_utf16: u32,
    columns_per_row: u32,
    tab_width: u32,
) -> (usize, u32, u32, bool) {
    let mut cursor = unicode_segmentation::GraphemeCursor::new(start, text.len(), true);
    let mut previous = start;
    let mut column = 0u32;
    let mut utf16 = start_utf16;
    // Last place a break may go: end byte, columns up to it, UTF-16 offset, and the
    // code points scanned after it.
    let mut break_point: Option<(usize, u32, u32)> = None;
    let mut code_points_after_break = 0u32;

    while let Ok(Some(next)) = cursor.next_boundary(text, 0) {
        let cluster = &text[previous..next];
        let columns = cluster_columns(cluster, tab_width);
        let code_points = cluster.chars().count() as u32;
        if column.saturating_add(columns) > columns_per_row && previous > start {
            // The cluster at `previous` does not fit: break before it, or earlier at
            // the most recent whitespace/punctuation cluster within the window.
            let (end, end_columns, end_utf16) = match break_point {
                Some((byte, columns, utf16))
                    if code_points_after_break <= FALLBACK_CODE_POINTS as u32 =>
                {
                    (byte, columns, utf16)
                }
                _ => (previous, column, utf16),
            };
            return (end, end_columns, end_utf16, true);
        }
        column = column.saturating_add(columns);
        utf16 = utf16.saturating_add(cluster.chars().map(char::len_utf16).sum::<usize>() as u32);
        let breaks_after = cluster_breaks_after(cluster);
        if breaks_after {
            break_point = Some((next, column, utf16));
            code_points_after_break = 0;
        } else {
            code_points_after_break = code_points_after_break.saturating_add(code_points);
        }
        previous = next;
    }
    (text.len(), column, utf16, false)
}

/// Calls `visit(start_byte, end_byte, start_column, start_utf16)` for every segment.
fn visit_segments(
    text: &str,
    columns_per_row: u32,
    tab_width: u32,
    mut visit: impl FnMut(usize, usize, u32, u32),
) {
    let columns = columns_per_row.max(1);
    if text.is_empty() {
        visit(0, 0, 0, 0);
        return;
    }
    let mut start = 0usize;
    let mut start_utf16 = 0u32;
    let mut start_column = 0u32;
    loop {
        let (end, segment_columns, end_utf16, continues) =
            scan_segment(text, start, start_utf16, columns, tab_width);
        visit(start, end, start_column, start_utf16);
        if !continues {
            break;
        }
        start = end;
        start_utf16 = end_utf16;
        start_column = start_column.saturating_add(segment_columns);
    }
}

/// Splits `text` into visual segments for `columns_per_row` columns per row.
///
/// Implements: greedy fill, a whitespace/punctuation fallback that may
/// retreat at most [`FALLBACK_CODE_POINTS`] code points, a hard break otherwise, one
/// empty segment for an empty line and no empty trailing segment when the line is
/// exactly as wide as the row. `columns_per_row` is clamped to at least 1; `tab_width`
/// is clamped to [`MIN_TAB_WIDTH`]..=[`MAX_TAB_WIDTH`] and only affects `\t`.
pub fn wrap_line(text: &str, columns_per_row: u32, tab_width: u32) -> Vec<Segment> {
    let mut segments = Vec::new();
    visit_segments(
        text,
        columns_per_row,
        clamp_tab_width(tab_width),
        |start, end, _, _| {
            segments.push(Segment {
                start_byte: start,
                end_byte: end,
            });
        },
    );
    segments
}

/// Measures one line for the document index: columns, rows and checkpoints.
///
/// Equivalent to [`wrap_line`] plus a checkpoint every [`CHECKPOINT_SEGMENTS`] segments,
/// but without allocating a segment list, so a full rebuild of a large document stays
/// cheap.
pub fn wrap_line_metrics(text: &str, columns_per_row: u32, tab_width: u32) -> LineWrap {
    let tab_width = clamp_tab_width(tab_width);
    let mut rows = 0u32;
    let mut checkpoints = Vec::new();
    visit_segments(text, columns_per_row, tab_width, |_, _, _, utf16| {
        if rows > 0 && rows.is_multiple_of(CHECKPOINT_SEGMENTS) {
            checkpoints.push(WrapCheckpoint {
                segment: rows,
                utf16_offset: utf16,
            });
        }
        rows = rows.saturating_add(1);
    });
    LineWrap {
        display_columns: display_columns(text, tab_width),
        rows: rows.max(1),
        checkpoints: checkpoints.into_boxed_slice(),
    }
}
