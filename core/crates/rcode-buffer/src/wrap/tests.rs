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
    // known limitation: 3 emoji scalars = 6 columns, ZWJ = 0.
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
    // Four spaces are four columns no matter how wide a tab is.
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
