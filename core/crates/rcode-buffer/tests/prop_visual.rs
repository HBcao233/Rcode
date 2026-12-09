//! Property tests for the soft-wrap index (T-0034, ADR-0003 §10).
//!
//! The incremental [`VisualIndex`] must always equal a full rebuild: after every
//! random edit the text is indexed twice (incrementally and from scratch) and every
//! observable value is compared, including per-line metrics, row lookups and the
//! checkpoints of very long lines. A second property checks that wrapping never
//! loses bytes, never splits a character and reports as many rows as it returns
//! segments.
//!
//! Failing seeds are written to `core/tests/regressions/prop_visual.txt` (see
//! `.agents/skills/testing-qa/SKILL.md`) and must be committed.

use proptest::prelude::*;
use proptest::test_runner::{Config, FileFailurePersistence};
use rcode_buffer::{TextBuffer, VisualIndex, clamp_tab_width, wrap_line, wrap_line_metrics};

/// Character pool: ASCII, whitespace, punctuation, CJK, astral emoji, combining marks
/// and both line endings the codec produces.
const PIECES: &[&str] = &[
    "a", "Z", "0", " ", "\t", "\n", "\r\n", ",", "。", "中", "文字", "🙂", "e\u{301}", "",
];

fn piece_strategy() -> impl Strategy<Value = String> {
    prop::collection::vec(prop::sample::select(PIECES), 0..4).prop_map(|pieces| pieces.concat())
}

/// An edit request in permille of the current document, resolved per step.
#[derive(Debug, Clone)]
enum RawOp {
    Insert { at: u32, text: String },
    Delete { start: u32, end: u32 },
}

fn op_strategy() -> impl Strategy<Value = RawOp> {
    prop_oneof![
        (0u32..=1_000, piece_strategy()).prop_map(|(at, text)| RawOp::Insert { at, text }),
        (0u32..=1_000, 0u32..=1_000).prop_map(|(start, end)| RawOp::Delete { start, end }),
    ]
}

fn width_strategy() -> impl Strategy<Value = u32> {
    prop_oneof![Just(0u32), 1u32..=24]
}

fn tab_width_strategy() -> impl Strategy<Value = u32> {
    prop_oneof![Just(0u32), Just(9u32), 1u32..=8]
}

/// Resolves a permille position to a character boundary of `buffer`.
fn boundary_at(buffer: &TextBuffer, permille: u32) -> usize {
    let len = buffer.len_bytes();
    let rough = ((len as u64 * permille as u64) / 1_000) as usize;
    buffer.floor_char_boundary(rough)
}

proptest! {
    #![proptest_config(Config {
        cases: 300,
        // `Direct` is relative to the crate root, i.e. `core/crates/rcode-buffer`.
        failure_persistence: Some(Box::new(FileFailurePersistence::Direct(
            "../../tests/regressions/prop_visual.txt",
        ))),
        ..Config::default()
    })]

    #[test]
    fn incremental_index_equals_a_full_rebuild(
        initial in prop::collection::vec(prop::sample::select(PIECES), 0..10),
        columns in width_strategy(),
        tab_width in tab_width_strategy(),
        ops in prop::collection::vec(op_strategy(), 1..12),
    ) {
        let mut buffer = TextBuffer::from_str(&initial.concat());
        let mut index = VisualIndex::new_with_tab_width(columns, tab_width);
        index.rebuild(&buffer);

        for op in ops {
            match op {
                RawOp::Insert { at, text } => {
                    let offset = boundary_at(&buffer, at);
                    if let Ok(edit) = buffer.insert(offset, &text) {
                        index.apply_edit(&buffer, &edit);
                    }
                }
                RawOp::Delete { start, end } => {
                    let from = boundary_at(&buffer, start);
                    let to = boundary_at(&buffer, end);
                    let range = from.min(to)..from.max(to);
                    if let Ok(edit) = buffer.delete(range) {
                        index.apply_edit(&buffer, &edit);
                    }
                }
            }
            let mut fresh = VisualIndex::new_with_tab_width(columns, tab_width);
            fresh.rebuild(&buffer);
            prop_assert_eq!(fresh.line_count(), index.line_count());
            prop_assert_eq!(fresh.rows(), index.rows());
            prop_assert_eq!(fresh.long_line_count(), index.long_line_count());
            for line in 0..index.line_count() {
                prop_assert_eq!(fresh.line_metrics(line), index.line_metrics(line));
                prop_assert_eq!(fresh.visual_row_of_line(line), index.visual_row_of_line(line));
                prop_assert_eq!(fresh.checkpoints(line), index.checkpoints(line));
            }
            for row in 0..index.rows() {
                prop_assert_eq!(fresh.line_at_visual_row(row), index.line_at_visual_row(row));
            }
        }
    }

    #[test]
    fn wrapping_covers_the_line_without_splitting_characters(
        text in prop::collection::vec(prop::sample::select(PIECES), 0..12)
            .prop_map(|pieces| pieces.concat()),
        columns in width_strategy(),
        tab_width in tab_width_strategy(),
    ) {
        let segments = wrap_line(&text, columns, tab_width);
        prop_assert!(!segments.is_empty());
        prop_assert_eq!(segments.first().map(|segment| segment.start_byte), Some(0));
        prop_assert_eq!(segments.last().map(|segment| segment.end_byte), Some(text.len()));
        for pair in segments.windows(2) {
            prop_assert_eq!(pair[0].end_byte, pair[1].start_byte);
        }
        for segment in &segments {
            prop_assert!(text.is_char_boundary(segment.start_byte));
            prop_assert!(text.is_char_boundary(segment.end_byte));
            prop_assert!(segment.end_byte >= segment.start_byte);
        }
        let metrics = wrap_line_metrics(&text, columns, tab_width);
        prop_assert_eq!(metrics.rows as usize, segments.len());
        prop_assert!(metrics.rows >= 1);
        prop_assert_eq!(
            metrics.display_columns,
            rcode_buffer::wrap::display_columns(&text, clamp_tab_width(tab_width)),
        );
    }
}
