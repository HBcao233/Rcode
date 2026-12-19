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
#[ignore = "manual 10 MB observation"]
fn observe_ten_megabyte_tab_width_rebuild() {
    let text = "hello\tworld\t中文🙂\n".repeat(450_000);
    let session = session_with(&text);
    assert!(session.set_wrap_columns(80).complete);
    let started = Instant::now();
    let result = session.set_tab_width(8);
    let elapsed = started.elapsed();
    println!(
        "10MB tab-width rebuild: {} ms ({} bytes)",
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
    // Deliberate change from M1.0: no-op edits no longer bump the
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

/// A6: every fixture round-trips through
/// `open -> encode(format())`. Mixed line endings are excluded,
/// so all twelve fixtures here have uniform endings.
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

/// Explicit-range edits use the passed range and collapse afterwards.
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

// ------------------------------------------------- syntax / highlight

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
    // plain text while the background pass runs.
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
