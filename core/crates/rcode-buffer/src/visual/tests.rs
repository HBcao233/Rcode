use super::*;

fn buffer(text: &str) -> TextBuffer {
    TextBuffer::from_str(text)
}

/// Every observable value of `index` must equal a full rebuild.
fn assert_matches_rebuild(index: &VisualIndex, buffer: &TextBuffer) {
    let mut fresh = VisualIndex::new_with_tab_width(index.columns_per_row(), index.tab_width());
    fresh.rebuild(buffer);
    assert_eq!(fresh.line_count(), index.line_count(), "line count");
    assert_eq!(fresh.rows(), index.rows(), "row count");
    assert_eq!(fresh.long_line_count(), index.long_line_count());
    for line in 0..index.line_count() {
        assert_eq!(
            fresh.line_metrics(line),
            index.line_metrics(line),
            "metrics of line {line}"
        );
        assert_eq!(
            fresh.visual_row_of_line(line),
            index.visual_row_of_line(line),
            "first row of line {line}"
        );
        assert_eq!(
            fresh.checkpoints(line),
            index.checkpoints(line),
            "checkpoints of line {line}"
        );
    }
    for row in 0..index.rows() {
        assert_eq!(
            fresh.line_at_visual_row(row),
            index.line_at_visual_row(row),
            "location of row {row}"
        );
    }
}

#[test]
fn new_index_has_one_unwrapped_line() {
    let index = VisualIndex::new(0);
    assert_eq!(index.line_count(), 1);
    assert_eq!(index.rows(), 1);
    assert_eq!(
        index.line_metrics(0),
        LineMetrics {
            display_columns: 0,
            rows: 1
        }
    );
}

#[test]
fn wrapping_off_counts_one_row_per_line_without_columns() {
    let buffer = buffer("abcdef\n中文\n\n");
    let mut index = VisualIndex::new(0);
    index.rebuild(&buffer);
    assert_eq!(index.line_count(), 4);
    assert_eq!(index.rows(), 4);
    for line in 0..4 {
        assert_eq!(index.line_metrics(line).rows, 1);
        assert_eq!(index.line_metrics(line).display_columns, 0);
    }
    assert_eq!(index.visual_row_of_line(2), 2);
}

#[test]
fn wrapping_counts_visual_rows_per_line() {
    let buffer = buffer("abcdef\n中文\n");
    let mut index = VisualIndex::new(4);
    index.rebuild(&buffer);
    // "abcdef" = 2 rows, "中文" = 1 row, "" = 1 row.
    assert_eq!(index.line_count(), 3);
    assert_eq!(index.rows(), 4);
    assert_eq!(index.visual_row_of_line(0), 0);
    assert_eq!(index.visual_row_of_line(1), 2);
    assert_eq!(index.visual_row_of_line(2), 3);
    assert_eq!(
        index.line_at_visual_row(1),
        VisualRowLocation {
            line: 0,
            segment: 1
        }
    );
    assert_eq!(
        index.line_at_visual_row(3),
        VisualRowLocation {
            line: 2,
            segment: 0
        }
    );
}

#[test]
fn crlf_terminators_are_not_part_of_the_line() {
    let buffer = buffer("ab\r\ncd");
    let mut index = VisualIndex::new(4);
    index.rebuild(&buffer);
    assert_eq!(index.line_metrics(0).display_columns, 2);
    assert_eq!(index.line_metrics(1).display_columns, 2);
}

#[test]
fn lookups_clamp_to_the_document() {
    let buffer = buffer("ab\ncd");
    let mut index = VisualIndex::new(1);
    index.rebuild(&buffer);
    assert_eq!(index.rows(), 4);
    assert_eq!(
        index.line_at_visual_row(99),
        VisualRowLocation {
            line: 1,
            segment: 1
        }
    );
    assert_eq!(index.visual_row_of_line(99), 2);
    assert_eq!(index.line_metrics(99).rows, 2);
}

#[test]
fn insert_inside_a_line_matches_a_rebuild() {
    let mut buffer = buffer("abcdef\nghi");
    let mut index = VisualIndex::new(3);
    index.rebuild(&buffer);
    let edit = buffer.insert(2, "XYZ").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
}

#[test]
fn inserting_a_newline_matches_a_rebuild() {
    let mut buffer = buffer("abcdef");
    let mut index = VisualIndex::new(4);
    index.rebuild(&buffer);
    let edit = buffer.insert(3, "\n").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_count(), 2);
    assert_eq!(index.line_metrics(0).display_columns, 3);
    assert_eq!(index.line_metrics(1).display_columns, 3);
}

#[test]
fn deleting_a_newline_merges_lines_in_the_index() {
    let mut buffer = buffer("ab\ncd");
    let mut index = VisualIndex::new(2);
    index.rebuild(&buffer);
    let edit = buffer.delete(2..3).unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_count(), 1);
    assert_eq!(index.line_metrics(0).display_columns, 4);
    assert_eq!(index.rows(), 2);
}

#[test]
fn appending_a_newline_adds_a_line() {
    let mut buffer = buffer("abc");
    let mut index = VisualIndex::new(10);
    index.rebuild(&buffer);
    let edit = buffer.insert(3, "\n").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_count(), 2);
    assert_eq!(index.rows(), 2);
}

#[test]
fn deleting_the_last_newline_removes_a_line() {
    let mut buffer = buffer("abc\n");
    let mut index = VisualIndex::new(10);
    index.rebuild(&buffer);
    let edit = buffer.delete(3..4).unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_count(), 1);
}

#[test]
fn edits_at_the_document_edges_match_a_rebuild() {
    let mut buffer = buffer("one\ntwo");
    let mut index = VisualIndex::new(2);
    index.rebuild(&buffer);
    let edit = buffer.insert(0, "\n").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    let edit = buffer
        .insert(buffer.len_bytes(), "XYZ\n")
        .unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    let edit = buffer
        .delete(0..buffer.len_bytes())
        .unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_count(), 1);
    assert_eq!(index.rows(), 1);
}

#[test]
fn blocks_stay_within_bounds_and_lookups_stay_correct() {
    let text: String = (0..2_000)
        .map(|line| format!("line {line} with some text\n"))
        .collect();
    let mut buffer = buffer(&text);
    let mut index = VisualIndex::new(12);
    index.rebuild(&buffer);
    assert_eq!(index.line_count(), 2_001);
    for round in 0..40 {
        let byte = (round * 97) % buffer.len_bytes();
        let edit = buffer
            .insert(byte, "wrapped text ")
            .unwrap_or_else(|_| unreachable!());
        index.apply_edit(&buffer, &edit);
    }
    assert_matches_rebuild(&index, &buffer);
    for block in &index.blocks[..index.blocks.len() - 1] {
        assert!(
            block.lines.len() >= MIN_BLOCK_LINES && block.lines.len() <= MAX_BLOCK_LINES,
            "block size {}",
            block.lines.len()
        );
    }
}

#[test]
fn checkpoints_follow_edits() {
    let long = "a".repeat(600);
    let text = format!("short\n{long}");
    let mut buffer = buffer(&text);
    let mut index = VisualIndex::new(5);
    index.rebuild(&buffer);
    assert_eq!(index.long_line_count(), 1);
    assert_eq!(index.checkpoints(1).len(), 1);
    // Insert a line above the long one: the checkpoint must move with it.
    let edit = buffer
        .insert(0, "new line\n")
        .unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.checkpoints(2).len(), 1);
    assert!(index.checkpoints(1).is_empty());
}

#[test]
fn switching_the_wrap_width_rebuilds() {
    let buffer = buffer("abcdefgh\nij");
    let mut index = VisualIndex::new(0);
    index.rebuild(&buffer);
    assert_eq!(index.rows(), 2);
    assert!(index.set_columns_per_row(4, &buffer));
    assert_eq!(index.rows(), 3);
    assert!(!index.set_columns_per_row(4, &buffer));
    assert!(index.set_columns_per_row(0, &buffer));
    assert_eq!(index.rows(), 2);
}

#[test]
fn tab_width_defaults_to_four_and_is_clamped() {
    let index = VisualIndex::new(0);
    assert_eq!(index.tab_width(), DEFAULT_TAB_WIDTH);
    assert_eq!(VisualIndex::new_with_tab_width(0, 0).tab_width(), 1);
    assert_eq!(VisualIndex::new_with_tab_width(0, 9).tab_width(), 8);
    assert_eq!(VisualIndex::new_with_tab_width(0, u32::MAX).tab_width(), 8);
}

#[test]
fn set_tab_width_while_wrap_is_off_only_records_the_value() {
    let buffer = buffer("\tab\n\t\t");
    let mut index = VisualIndex::new(0);
    index.rebuild(&buffer);
    assert_eq!(index.rows(), 2);
    assert_eq!(index.line_metrics(0).display_columns, 0);

    for width in 1..=8 {
        let previous = index.tab_width();
        assert_eq!(index.set_tab_width(width, &buffer), width != previous);
        assert_eq!(index.tab_width(), width);
        assert_eq!(index.rows(), 2);
        assert_eq!(index.line_metrics(0).display_columns, 0);
        assert_eq!(index.line_metrics(1).display_columns, 0);
    }
    // The recorded width is used when wrapping is turned on later.
    assert!(index.set_columns_per_row(80, &buffer));
    assert_eq!(index.line_metrics(0).display_columns, 8 + 2);
    assert_eq!(index.line_metrics(1).display_columns, 16);
}

#[test]
fn changing_the_tab_width_rebuilds_a_wrapped_index() {
    let buffer = buffer("\tab\n中文\tX");
    let mut index = VisualIndex::new_with_tab_width(80, 2);
    index.rebuild(&buffer);
    assert_eq!(index.line_metrics(0).display_columns, 2 + 2);
    assert_eq!(index.line_metrics(1).display_columns, 4 + 2 + 1);

    assert!(index.set_tab_width(8, &buffer));
    assert_eq!(index.tab_width(), 8);
    assert_eq!(index.line_metrics(0).display_columns, 8 + 2);
    assert_eq!(index.line_metrics(1).display_columns, 4 + 8 + 1);
    assert_matches_rebuild(&index, &buffer);
}

#[test]
fn set_tab_width_is_idempotent_and_clamps_before_comparing() {
    let buffer = buffer("a\tb\tc");
    let mut index = VisualIndex::new_with_tab_width(4, 4);
    index.rebuild(&buffer);
    let columns_at_four = index.line_metrics(0).display_columns;
    assert!(!index.set_tab_width(4, &buffer));
    assert!(index.set_tab_width(9, &buffer));
    assert_eq!(index.tab_width(), 8);
    assert_eq!(
        index.line_metrics(0).display_columns,
        columns_at_four + 4 * 2
    );
    assert!(!index.set_tab_width(8, &buffer));
}

#[test]
fn tab_width_and_wrap_width_work_together_through_edits() {
    let mut buffer = buffer("\tabc\ndef");
    let mut index = VisualIndex::new_with_tab_width(4, 2);
    index.rebuild(&buffer);
    assert_matches_rebuild(&index, &buffer);

    let edit = buffer.insert(0, "中").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);

    assert!(index.set_tab_width(7, &buffer));
    assert_matches_rebuild(&index, &buffer);
    assert_eq!(index.line_metrics(0).display_columns, 2 + 7 + 3);

    assert!(index.set_columns_per_row(3, &buffer));
    assert_matches_rebuild(&index, &buffer);
    let edit = buffer.delete(0..3).unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_matches_rebuild(&index, &buffer);
}

#[test]
fn no_op_edits_leave_the_index_alone() {
    let mut buffer = buffer("abc");
    let mut index = VisualIndex::new(2);
    index.rebuild(&buffer);
    let before = (index.rows(), index.line_count());
    let edit = buffer.replace(1..1, "").unwrap_or_else(|_| unreachable!());
    index.apply_edit(&buffer, &edit);
    assert_eq!((index.rows(), index.line_count()), before);
}
