//! Display-column model and soft-wrap segmentation (ADR-0003 §1–§2).
//!
//! Soft wrap turns one logical line into one or more **segments** (visual rows). The
//! rules are normative for both sides of the FFI: Kotlin's `SoftWrap` implements the
//! same algorithm with `android.icu`, and the shared fixtures in
//! `core/tests/fixtures/soft-wrap/` pin the two together.
//!
//! Units: a *column* is one display cell of a monospace font, not a byte, a UTF-16
//! unit or a Unicode scalar. A tab advances the configured `tab_width` columns
//! (default 4; ADR-0007 replaces the fixed-width rule of ADR-0003 §1); East Asian Wide
//! (W) and Fullwidth (F) scalars take two; combining marks, format characters and
//! control characters take none; everything else (ambiguity included) takes one. A
//! space always takes one column, whatever `tab_width` is. A grapheme cluster is the
//! atomic unit of a line break: a break never splits a surrogate pair, a ZWJ sequence
//! or a base character plus its combining marks.
//!
//! Known limitation (ADR-0003 §1): a ZWJ emoji sequence counts every emoji scalar as
//! two columns, so it may wrap earlier than it is drawn.

use std::ops::Range;

use unicode_general_category::GeneralCategory;
use unicode_general_category::get_general_category;
use unicode_width::UnicodeWidthChar;

/// Default columns a `\t` expands to (ADR-0007; mirrors Kotlin
/// `EditorViewSettings.DEFAULT_TAB_WIDTH`).
pub const DEFAULT_TAB_WIDTH: u32 = 4;

/// Lower bound of the tab width setting (ADR-0007).
pub const MIN_TAB_WIDTH: u32 = 1;

/// Upper bound of the tab width setting (ADR-0007).
pub const MAX_TAB_WIDTH: u32 = 8;

/// Clamps a requested tab width into [`MIN_TAB_WIDTH`]..=[`MAX_TAB_WIDTH`].
pub fn clamp_tab_width(tab_width: u32) -> u32 {
    tab_width.clamp(MIN_TAB_WIDTH, MAX_TAB_WIDTH)
}

/// How many code points the fallback search may retreat (ADR-0003 §2.2).
pub const FALLBACK_CODE_POINTS: usize = 8;

/// Segment interval between two [`WrapCheckpoint`]s of a very long line (ADR-0003 §3).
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
/// segment stays bounded (ADR-0003 §3).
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

/// Display columns of one scalar (ADR-0003 §1, tab width ADR-0007).
///
/// Only `\t` uses `tab_width` (clamped to 1..=8); a space is always one column.
pub fn char_columns(ch: char, tab_width: u32) -> u32 {
    if ch == '\t' {
        return clamp_tab_width(tab_width);
    }
    match ch.width() {
        Some(width) => width as u32,
        // Control characters have no advance (ADR-0003 §1: `Cc` counts 0).
        None => 0,
    }
}

/// Display columns of `text` (ADR-0003 §1), saturating at [`u32::MAX`].
pub fn display_columns(text: &str, tab_width: u32) -> u32 {
    text.chars().fold(0u32, |total, ch| {
        total.saturating_add(char_columns(ch, tab_width))
    })
}

/// `true` when a line break may be placed after a cluster ending in `ch`.
///
/// Whitespace (`White_Space`, which includes `\t`) and punctuation (general category
/// `P*`) qualify (ADR-0003 §2.2).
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
/// Implements ADR-0003 §2: greedy fill, a whitespace/punctuation fallback that may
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

#[cfg(test)]
mod tests {
    use super::*;

    fn pieces(text: &str, columns_per_row: u32, tab_width: u32) -> Vec<&str> {
        wrap_line(text, columns_per_row, tab_width)
            .iter()
            .map(|segment| &text[segment.range()])
            .collect()
    }

    fn pieces_default(text: &str, columns_per_row: u32) -> Vec<&str> {
        pieces(text, columns_per_row, DEFAULT_TAB_WIDTH)
    }

    #[test]
    fn empty_line_is_one_empty_segment() {
        assert_eq!(
            wrap_line("", 10, DEFAULT_TAB_WIDTH),
            vec![Segment {
                start_byte: 0,
                end_byte: 0
            }]
        );
        assert_eq!(wrap_line_metrics("", 10, DEFAULT_TAB_WIDTH).rows, 1);
    }

    #[test]
    fn line_exactly_as_wide_as_the_row_has_no_empty_tail() {
        assert_eq!(wrap_line("abcd", 4, DEFAULT_TAB_WIDTH).len(), 1);
        assert_eq!(wrap_line_metrics("abcd", 4, DEFAULT_TAB_WIDTH).rows, 1);
    }

    #[test]
    fn ascii_line_is_split_at_the_column_limit() {
        assert_eq!(pieces_default("abcdefghij", 4), vec!["abcd", "efgh", "ij"]);
        assert_eq!(
            wrap_line("abcdefghij", 4, DEFAULT_TAB_WIDTH),
            vec![
                Segment {
                    start_byte: 0,
                    end_byte: 4
                },
                Segment {
                    start_byte: 4,
                    end_byte: 8
                },
                Segment {
                    start_byte: 8,
                    end_byte: 10
                }
            ]
        );
    }

    #[test]
    fn wide_characters_count_two_columns() {
        assert_eq!(display_columns("中文", DEFAULT_TAB_WIDTH), 4);
        assert_eq!(pieces_default("中文", 3), vec!["中", "文"]);
        assert_eq!(pieces_default("中文", 4), vec!["中文"]);
    }

    #[test]
    fn astral_emoji_is_two_columns_and_never_split() {
        assert_eq!(display_columns("🙂", DEFAULT_TAB_WIDTH), 2);
        assert_eq!(pieces_default("🙂🙂", 2), vec!["🙂", "🙂"]);
        // Each emoji is four UTF-8 bytes; the segment boundary stays on a boundary.
        assert_eq!(
            wrap_line("🙂🙂", 2, DEFAULT_TAB_WIDTH),
            vec![
                Segment {
                    start_byte: 0,
                    end_byte: 4
                },
                Segment {
                    start_byte: 4,
                    end_byte: 8
                }
            ]
        );
    }

    #[test]
    fn zwj_sequences_count_every_emoji_scalar_but_stay_one_cluster() {
        // ADR-0003 §1 known limitation: 3 emoji scalars = 6 columns, ZWJ = 0.
        let family = "👨\u{200D}👩\u{200D}👧";
        assert_eq!(display_columns(family, DEFAULT_TAB_WIDTH), 6);
        assert_eq!(pieces_default(family, 6), vec![family]);
        // A cluster wider than the row gets its own segment and overflows.
        assert_eq!(pieces_default(family, 2), vec![family]);
    }

    #[test]
    fn combining_marks_stay_with_their_base() {
        let text = "e\u{301}e\u{301}";
        assert_eq!(display_columns(text, DEFAULT_TAB_WIDTH), 2);
        assert_eq!(pieces_default(text, 1), vec!["e\u{301}", "e\u{301}"]);
        assert_eq!(pieces_default(text, 2), vec![text]);
    }

    #[test]
    fn tab_width_defaults_to_four_and_clamps_to_one_through_eight() {
        assert_eq!(DEFAULT_TAB_WIDTH, 4);
        assert_eq!(MIN_TAB_WIDTH, 1);
        assert_eq!(MAX_TAB_WIDTH, 8);
        assert_eq!(clamp_tab_width(0), 1);
        assert_eq!(clamp_tab_width(9), 8);
        assert_eq!(clamp_tab_width(u32::MAX), 8);
        for width in MIN_TAB_WIDTH..=MAX_TAB_WIDTH {
            assert_eq!(char_columns('\t', width), width);
            assert_eq!(display_columns("\ta", width), width + 1);
        }
        assert_eq!(char_columns('\t', 0), 1);
        assert_eq!(char_columns('\t', 9), 8);
    }

    #[test]
    fn only_tabs_use_the_configured_width() {
        // Four spaces are four columns no matter how wide a tab is (ADR-0007 §1).
        for width in MIN_TAB_WIDTH..=MAX_TAB_WIDTH {
            assert_eq!(display_columns("    ", width), 4);
            assert_eq!(pieces("    ab", 4, width), vec!["    ", "ab"]);
        }
    }

    #[test]
    fn tab_width_moves_the_wrap_boundary() {
        // The tab is a break opportunity, so the fallback may retreat to after it.
        assert_eq!(pieces("\tab", 4, 4), vec!["\t", "ab"]);
        assert_eq!(pieces("a\tb", 5, 4), vec!["a\t", "b"]);
        assert_eq!(pieces("a\tb", 5, 2), vec!["a\tb"]);
        assert_eq!(pieces("a\tb", 5, 8), vec!["a", "\t", "b"]);
    }

    #[test]
    fn mixed_cjk_emoji_and_tab_use_the_configured_width() {
        let text = "中\t🙂x";
        for width in MIN_TAB_WIDTH..=MAX_TAB_WIDTH {
            assert_eq!(display_columns(text, width), 2 + width + 2 + 1);
            let segments = wrap_line(text, 4, width);
            assert_eq!(segments.first().map(|segment| segment.start_byte), Some(0));
            assert_eq!(
                segments.last().map(|segment| segment.end_byte),
                Some(text.len())
            );
            for pair in segments.windows(2) {
                assert_eq!(pair[0].end_byte, pair[1].start_byte);
            }
            assert_eq!(
                wrap_line_metrics(text, 4, width).rows as usize,
                segments.len()
            );
        }
    }

    #[test]
    fn tab_width_parity_cases_with_cjk_and_emoji() {
        // Mirrored by Kotlin `TabWidthParityTest`: same text, columns and widths.
        let text = "中\t🙂x";
        let expected: &[(u32, &[&str])] = &[
            (1, &["中\t🙂x"]),
            (2, &["中\t", "🙂x"]),
            (3, &["中\t", "🙂x"]),
            (4, &["中\t", "🙂x"]),
            (5, &["中", "\t", "🙂x"]),
            (6, &["中", "\t", "🙂x"]),
            (7, &["中", "\t", "🙂x"]),
            (8, &["中", "\t", "🙂x"]),
        ];
        for (width, expected_pieces) in expected {
            assert_eq!(&pieces(text, 6, *width), expected_pieces);
        }
    }

    #[test]
    fn punctuation_is_a_break_opportunity() {
        assert!(is_break_character(','));
        assert!(is_break_character('。'));
        assert!(is_break_character('_'));
        assert!(is_break_character(' '));
        assert!(is_break_character('\t'));
        assert!(!is_break_character('a'));
        assert_eq!(pieces_default("ab,cde", 3), vec!["ab,", "cde"]);
    }

    #[test]
    fn fallback_retreats_to_whitespace_within_eight_code_points() {
        assert_eq!(pieces_default("a bcdefghij", 10), vec!["a ", "bcdefghij"]);
    }

    #[test]
    fn fallback_does_not_retreat_farther_than_eight_code_points() {
        assert_eq!(
            pieces_default("a bcdefghijklm", 12),
            vec!["a bcdefghijk", "lm"]
        );
    }

    #[test]
    fn long_token_without_a_break_is_hard_broken() {
        assert_eq!(pieces_default("abcdefghi", 4), vec!["abcd", "efgh", "i"]);
    }

    #[test]
    fn columns_per_row_below_one_is_clamped() {
        assert_eq!(pieces_default("ab", 0), vec!["a", "b"]);
    }

    #[test]
    fn segments_cover_the_line_without_gaps_or_splits() {
        let text = "the quick brown fox jumps over the lazy dog 中文 🙂 e\u{301} 🚀\tend";
        for width in MIN_TAB_WIDTH..=MAX_TAB_WIDTH {
            for columns in 1..24 {
                let segments = wrap_line(text, columns, width);
                assert_eq!(segments.first().map(|segment| segment.start_byte), Some(0));
                assert_eq!(
                    segments.last().map(|segment| segment.end_byte),
                    Some(text.len())
                );
                for pair in segments.windows(2) {
                    assert_eq!(pair[0].end_byte, pair[1].start_byte);
                }
                for segment in &segments {
                    assert!(text.is_char_boundary(segment.start_byte));
                    assert!(text.is_char_boundary(segment.end_byte));
                    assert!(segment.end_byte >= segment.start_byte);
                }
                assert_eq!(
                    wrap_line_metrics(text, columns, width).rows as usize,
                    segments.len()
                );
            }
        }
    }

    #[test]
    fn metrics_checkpoint_a_very_long_line() {
        let text = "a".repeat(1_000);
        let wrap = wrap_line_metrics(&text, 5, DEFAULT_TAB_WIDTH);
        assert_eq!(wrap.display_columns, 1_000);
        assert_eq!(wrap.rows, 200);
        assert_eq!(wrap.checkpoints.len(), 3);
        assert_eq!(wrap.checkpoints[0].segment, 64);
        assert_eq!(wrap.checkpoints[0].utf16_offset, 64 * 5);
        assert_eq!(wrap.checkpoints[2].segment, 192);
        assert_eq!(wrap.checkpoints[2].utf16_offset, 192 * 5);
    }

    #[test]
    fn checkpoints_use_utf16_offsets_and_the_configured_tab_width() {
        // 中文 is two columns and two UTF-16 units per character.
        let text = "中".repeat(200);
        let wrap = wrap_line_metrics(&text, 4, DEFAULT_TAB_WIDTH);
        // Two characters per row: 100 rows, so a checkpoint only at segment 64.
        assert_eq!(wrap.rows, 100);
        assert_eq!(wrap.display_columns, 400);
        assert_eq!(wrap.checkpoints.len(), 1);
        assert_eq!(wrap.checkpoints[0].segment, 64);
        assert_eq!(wrap.checkpoints[0].utf16_offset, 128);

        // A tab counts one UTF-16 unit but `tab_width` columns.
        let text = "\t".repeat(400);
        let wrap = wrap_line_metrics(&text, 8, 2);
        assert_eq!(wrap.display_columns, 800);
        assert_eq!(wrap.rows, 100);
        assert_eq!(wrap.checkpoints.len(), 1);
        assert_eq!(wrap.checkpoints[0].segment, 64);
        assert_eq!(wrap.checkpoints[0].utf16_offset, 256);
    }

    #[test]
    fn short_lines_have_no_checkpoints() {
        assert!(
            wrap_line_metrics("hello world", 4, DEFAULT_TAB_WIDTH)
                .checkpoints
                .is_empty()
        );
    }
}
