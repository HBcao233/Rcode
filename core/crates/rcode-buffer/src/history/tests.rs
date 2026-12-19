use super::*;
use crate::TextBuffer;

// Test helper: fails the test if the edit unexpectedly errors.
#[allow(clippy::panic)]
fn edit(result: Result<Edit, BufferError>) -> Edit {
    match result {
        Ok(edit) => edit,
        Err(error) => panic!("edit failed: {error}"),
    }
}

/// Applies a buffer edit and records it with `caret_before`.
fn apply(
    history: &mut History,
    buffer: &mut TextBuffer,
    range: Range<usize>,
    text: &str,
    caret_before: usize,
    now: Instant,
) -> Edit {
    let edit = edit(buffer.replace(range, text));
    history.record(&edit, text, caret_before, now);
    edit
}

fn undo_one(history: &mut History, buffer: &mut TextBuffer) -> Option<usize> {
    match history.undo(|group| {
        buffer
            .replace(group.undo_range(), &group.removed)
            .map(|_| ())
    }) {
        Ok(cursor) => cursor,
        Err(error) => {
            #[allow(clippy::panic)]
            {
                panic!("undo failed: {error}");
            }
        }
    }
}

fn redo_one(history: &mut History, buffer: &mut TextBuffer) -> Option<usize> {
    match history.redo(|group| {
        buffer
            .replace(group.redo_range(), &group.inserted)
            .map(|_| ())
    }) {
        Ok(cursor) => cursor,
        Err(error) => {
            #[allow(clippy::panic)]
            {
                panic!("redo failed: {error}");
            }
        }
    }
}

fn setup(text: &str) -> (TextBuffer, History, Instant) {
    (
        TextBuffer::from_str(text),
        History::new(UNDO_BYTE_LIMIT),
        Instant::now(),
    )
}

#[test]
fn single_insert_undoes_and_redoes() {
    let (mut buffer, mut history, now) = setup("ab");
    apply(&mut history, &mut buffer, 1..1, "X", 1, now);
    assert_eq!(buffer.to_string(), "aXb");
    assert!(history.can_undo());
    assert!(!history.can_redo());

    assert_eq!(undo_one(&mut history, &mut buffer), Some(1));
    assert_eq!(buffer.to_string(), "ab");
    assert!(!history.can_undo());
    assert!(history.can_redo());

    assert_eq!(redo_one(&mut history, &mut buffer), Some(2));
    assert_eq!(buffer.to_string(), "aXb");
    assert!(history.can_undo());
    assert!(!history.can_redo());
}

#[test]
fn single_delete_and_replace_undo_and_redo() {
    let (mut buffer, mut history, now) = setup("abcd");
    apply(&mut history, &mut buffer, 1..3, "", 1, now);
    assert_eq!(buffer.to_string(), "ad");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(1));
    assert_eq!(buffer.to_string(), "abcd");
    assert_eq!(redo_one(&mut history, &mut buffer), Some(1));
    assert_eq!(buffer.to_string(), "ad");

    apply(
        &mut history,
        &mut buffer,
        0..1,
        "Z",
        0,
        now + MERGE_WINDOW * 2,
    );
    assert_eq!(buffer.to_string(), "Zd");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(0));
    assert_eq!(buffer.to_string(), "ad");
    assert_eq!(redo_one(&mut history, &mut buffer), Some(1));
    assert_eq!(buffer.to_string(), "Zd");
}

#[test]
fn undo_then_new_edit_clears_redo() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "b",
        1,
        now + MERGE_WINDOW * 2,
    );
    assert_eq!(undo_one(&mut history, &mut buffer), Some(1));
    assert!(history.can_redo());

    apply(
        &mut history,
        &mut buffer,
        1..1,
        "c",
        1,
        now + MERGE_WINDOW * 4,
    );
    assert!(!history.can_redo());
    assert_eq!(buffer.to_string(), "ac");
}

#[test]
fn insert_merges_within_the_window_and_breaks_after_it() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "b",
        1,
        now + Duration::from_millis(499),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");
    assert!(!history.can_undo());

    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "b",
        1,
        now + Duration::from_millis(501),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "a");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(0));
    assert_eq!(buffer.to_string(), "");
}

#[test]
fn newline_and_caret_jumps_break_insert_groups() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "\n",
        1,
        now + Duration::from_millis(1),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "a");
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");

    // A newline-containing group stays closed: a following insert does not join.
    apply(&mut history, &mut buffer, 0..0, "x\ny", 0, now);
    apply(
        &mut history,
        &mut buffer,
        3..3,
        "z",
        3,
        now + Duration::from_millis(1),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "x\ny");
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");

    // Caret moved elsewhere: new group even though the edit is adjacent.
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "b",
        0,
        now + Duration::from_millis(1),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "a");
}

#[test]
fn replace_never_merges() {
    let (mut buffer, mut history, now) = setup("ab");
    apply(&mut history, &mut buffer, 0..1, "x", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..2,
        "y",
        1,
        now + Duration::from_millis(1),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "xb");
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "ab");
}

#[test]
fn backward_and_forward_deletes_merge() {
    let (mut buffer, mut history, now) = setup("abcd");
    // Backspace twice from the caret at 3: range 2..3 then 1..2.
    apply(&mut history, &mut buffer, 2..3, "", 3, now);
    apply(
        &mut history,
        &mut buffer,
        1..2,
        "",
        2,
        now + Duration::from_millis(1),
    );
    assert_eq!(buffer.to_string(), "ad");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(3));
    assert_eq!(buffer.to_string(), "abcd");

    // Forward delete twice from the start: range 0..1 then 0..1 again.
    let (mut buffer, mut history, now) = setup("abcd");
    apply(&mut history, &mut buffer, 0..1, "", 0, now);
    apply(
        &mut history,
        &mut buffer,
        0..1,
        "",
        0,
        now + Duration::from_millis(1),
    );
    assert_eq!(buffer.to_string(), "cd");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(0));
    assert_eq!(buffer.to_string(), "abcd");
}

#[test]
fn merge_group_byte_limit_breaks_the_group() {
    let limit = History::new(UNDO_BYTE_LIMIT);
    assert!(limit.can_undo().eq(&false));
    let (mut buffer, mut history, now) = setup("");
    let chunk = "x".repeat(MERGE_GROUP_BYTE_LIMIT / 2);
    apply(&mut history, &mut buffer, 0..0, &chunk, 0, now);
    apply(
        &mut history,
        &mut buffer,
        chunk.len()..chunk.len(),
        &chunk,
        chunk.len(),
        now,
    );
    let double = format!("{chunk}{chunk}");
    assert_eq!(buffer.to_string(), double);
    // The merged group is exactly at the limit, so the third insert starts a new group.
    apply(
        &mut history,
        &mut buffer,
        double.len()..double.len(),
        "z",
        double.len(),
        now,
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), double);
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");
}

#[test]
fn noop_group_is_discarded_and_identical_rewrite_leaves_no_step() {
    let (mut buffer, mut history, now) = setup("a");
    // Replace "a" with "a": changed edit, but the group is net-empty.
    apply(&mut history, &mut buffer, 0..1, "a", 0, now);
    assert!(!history.can_undo());
    history.end_composition();
    assert!(!history.can_undo());
    assert_eq!(history.byte_len(), 0);
    assert!(!history.can_redo());
}

#[test]
fn composition_groups_fast_and_slow_sequences() {
    let (mut buffer, mut history, now) = setup("");
    history.begin_composition();
    apply(&mut history, &mut buffer, 0..0, "n", 0, now);
    apply(
        &mut history,
        &mut buffer,
        1..1,
        "i",
        1,
        now + MERGE_WINDOW * 3,
    );
    apply(
        &mut history,
        &mut buffer,
        2..2,
        "h",
        2,
        now + MERGE_WINDOW * 6,
    );
    apply(
        &mut history,
        &mut buffer,
        0..3,
        "你好",
        3,
        now + MERGE_WINDOW * 9,
    );
    history.end_composition();
    assert_eq!(buffer.to_string(), "你好");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(0));
    assert_eq!(buffer.to_string(), "");
    assert!(!history.can_undo());
}

#[test]
fn cancelled_composition_leaves_no_step() {
    let (mut buffer, mut history, now) = setup("");
    history.begin_composition();
    apply(&mut history, &mut buffer, 0..0, "n", 0, now);
    apply(&mut history, &mut buffer, 1..1, "i", 1, now);
    apply(&mut history, &mut buffer, 0..2, "", 2, now);
    history.end_composition();
    assert_eq!(buffer.to_string(), "");
    assert!(!history.can_undo());
    assert_eq!(history.byte_len(), 0);
}

#[test]
fn begin_composition_is_idempotent_and_ends_open_groups() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    history.begin_composition();
    history.begin_composition();
    apply(&mut history, &mut buffer, 1..1, "b", 1, now);
    history.end_composition();
    history.end_composition();
    assert_eq!(buffer.to_string(), "ab");
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "a");
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");
}

#[test]
fn undo_and_redo_restore_the_documented_carets() {
    let (mut buffer, mut history, now) = setup("abc");
    apply(&mut history, &mut buffer, 1..1, "中", 1, now);
    assert_eq!(buffer.to_string(), "a中bc");
    assert_eq!(undo_one(&mut history, &mut buffer), Some(1));
    assert_eq!(buffer.to_string(), "abc");
    assert_eq!(redo_one(&mut history, &mut buffer), Some("a中".len()));
    assert_eq!(buffer.to_string(), "a中bc");
}

#[test]
fn byte_limit_drops_oldest_but_keeps_newest() {
    let mut buffer = TextBuffer::from_str("abcdef");
    let mut history = History::new(2);
    let mut now = Instant::now();
    // Each delete removes one byte; a limit of 2 bytes keeps 2 groups.
    apply(&mut history, &mut buffer, 0..1, "", 0, now);
    now += MERGE_WINDOW * 2;
    apply(&mut history, &mut buffer, 0..1, "", 0, now);
    now += MERGE_WINDOW * 2;
    apply(&mut history, &mut buffer, 0..1, "", 0, now);
    assert!(history.byte_len() <= 2);
    // The newest group is still open; two groups remain in total.
    assert_eq!(history.undo_len(), 1);
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert!(!history.can_undo());
    assert_eq!(buffer.to_string(), "bcdef");
}

#[test]
fn newest_group_larger_than_the_limit_is_kept() {
    let mut buffer = TextBuffer::from_str("");
    let mut history = History::new(4);
    let now = Instant::now();
    apply(
        &mut history,
        &mut buffer,
        0..0,
        "0123456789",
        0,
        now + MERGE_WINDOW,
    );
    assert!(history.byte_len() > 4);
    assert!(history.can_undo());
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");
}

#[test]
fn clear_resets_everything() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "a", 0, now);
    history.clear();
    assert!(!history.can_undo());
    assert!(!history.can_redo());
    assert_eq!(history.byte_len(), 0);
    assert_eq!(history.undo_len(), 0);
    assert_eq!(history.redo_len(), 0);
}

#[test]
fn trim_on_empty_history_is_a_noop() {
    let mut history = History::new(UNDO_BYTE_LIMIT);
    let trim = history.trim_to(0);
    assert_eq!(
        trim,
        HistoryTrim {
            remaining_bytes: 0,
            groups_removed: 0,
        }
    );
}

#[test]
fn trim_above_current_size_is_a_noop() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "abcd", 0, now);
    let before = history.byte_len();
    let trim = history.trim_to(before + 100);
    assert_eq!(trim.remaining_bytes, before);
    assert_eq!(trim.groups_removed, 0);
    assert_eq!(history.byte_len(), before);
}

#[test]
fn trim_keeps_the_newest_group() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "abc", 0, now);
    history.end_composition();
    let trim = history.trim_to(0);
    assert!(trim.remaining_bytes > 0);
    assert_eq!(trim.groups_removed, 0);
    assert!(history.can_undo());
    assert_eq!(history.byte_len(), trim.remaining_bytes);
}

#[test]
fn trim_drops_the_oldest_closed_groups_first() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "old", 0, now);
    history.end_composition();
    apply(
        &mut history,
        &mut buffer,
        3..3,
        "middle",
        3,
        now + MERGE_WINDOW * 2,
    );
    history.end_composition();
    apply(
        &mut history,
        &mut buffer,
        9..9,
        "new",
        9,
        now + MERGE_WINDOW * 4,
    );
    history.end_composition();
    assert_eq!(history.undo_len(), 3);

    let trim = history.trim_to("new".len());
    assert_eq!(trim.groups_removed, 2);
    assert_eq!(trim.remaining_bytes, "new".len());
    assert_eq!(history.undo_len(), 1);
    assert_eq!(history.byte_len(), trim.remaining_bytes);

    // The surviving group is the newest edit.
    assert_eq!(undo_one(&mut history, &mut buffer), Some(9));
    assert_eq!(buffer.to_string(), "oldmiddle");
    assert!(!history.can_undo());
}

#[test]
fn trim_counts_redo_groups_after_the_undo_stack_is_empty() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "one", 0, now);
    history.end_composition();
    apply(
        &mut history,
        &mut buffer,
        3..3,
        "two",
        3,
        now + MERGE_WINDOW * 2,
    );
    history.end_composition();
    // Undo the newest group: undo = ["one"], redo = ["two"].
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(history.undo_len(), 1);
    assert_eq!(history.redo_len(), 1);

    let trim = history.trim_to(0);
    assert_eq!(trim.groups_removed, 1);
    // The newest group overall (the redo one) is kept.
    assert_eq!(trim.remaining_bytes, "two".len());
    assert!(history.can_redo());
    assert!(!history.can_undo());
    assert_eq!(redo_one(&mut history, &mut buffer), Some(6));
    assert_eq!(buffer.to_string(), "onetwo");
}

#[test]
fn trim_keeps_the_open_group_and_does_not_close_it() {
    let (mut buffer, mut history, now) = setup("");
    apply(&mut history, &mut buffer, 0..0, "ab", 0, now);
    // The group is still open and may merge with the next edit.
    let trim = history.trim_to(0);
    assert_eq!(trim.groups_removed, 0);
    assert_eq!(trim.remaining_bytes, 2);
    apply(
        &mut history,
        &mut buffer,
        2..2,
        "c",
        2,
        now + Duration::from_millis(1),
    );
    assert!(undo_one(&mut history, &mut buffer).is_some());
    assert_eq!(buffer.to_string(), "");
}

#[test]
fn trim_result_matches_byte_len_afterwards() {
    let (mut buffer, mut history, now) = setup("");
    for (index, text) in ["aa", "bbbb", "cccccc"].into_iter().enumerate() {
        let at = buffer.len_bytes();
        apply(
            &mut history,
            &mut buffer,
            at..at,
            text,
            at,
            now + MERGE_WINDOW * (index as u32 * 2 + 1),
        );
        history.end_composition();
    }
    for budget in [0, 2, 4, 7, 11, 100] {
        let trim = history.trim_to(budget);
        assert_eq!(history.byte_len(), trim.remaining_bytes);
        let trim_again = history.trim_to(budget);
        assert_eq!(trim_again.groups_removed, 0);
        assert_eq!(trim_again.remaining_bytes, trim.remaining_bytes);
    }
}

#[test]
fn failed_replay_leaves_the_stacks_unchanged() {
    let (mut buffer, mut history, now) = setup("a");
    apply(&mut history, &mut buffer, 0..0, "x", 0, now);
    history.end_composition();
    let before_len = history.undo_len();
    let result = history.undo(|_| Err(BufferError::InvalidRange { start: 3, end: 1 }));
    assert!(result.is_err());
    assert_eq!(history.undo_len(), before_len);
    assert_eq!(buffer.to_string(), "xa");
}
