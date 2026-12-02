//! Shared generators for the in-crate property tests.
//!
//! Integration tests cannot use this module (it only exists under
//! `cfg(test)`), so `tests/support/mod.rs` keeps its own copy for the
//! public-API property tests.

use proptest::prelude::*;

/// Characters and short runs that exercise all five grammars: JSON punctuation,
/// Markdown markers, Kotlin/Python/Rust keywords, escapes, CJK, astral-plane
/// emoji, a combining mark, a zero-width space and an HTML entity.
pub(crate) const PIECES: &[&str] = &[
    "a", "Z", "0", " ", "\t", "\n", "\r\n", "\r", "{", "}", "[", "]", ":", ",", "\"", "\\", "\\n",
    "#", "*", "_", "`", "```", "-", ">", "(", ")", "|", "<", ">", "中", "文字", "🙂", "🚀",
    "e\u{301}", "\u{200b}", "&amp;", "'", "$", "@", "//", "/*", "*/", "fun ", "val ", "def ",
    "fn ", "let ", "->", "=>",
];

pub(crate) fn piece_text() -> impl Strategy<Value = String> {
    prop::collection::vec(prop::sample::select(PIECES), 0..64).prop_map(|pieces| pieces.concat())
}

/// Byte offsets of every character boundary of `text`, including the end.
pub(crate) fn char_boundaries(text: &str) -> Vec<usize> {
    let mut boundaries: Vec<usize> = text.char_indices().map(|(offset, _)| offset).collect();
    boundaries.push(text.len());
    boundaries
}

/// `tree_sitter::Point` of `offset`, which must be a character boundary.
pub(crate) fn point_at(text: &str, offset: usize) -> tree_sitter::Point {
    let prefix = &text[..offset];
    let row = prefix.matches('\n').count();
    let column = prefix.len() - prefix.rfind('\n').map_or(0, |index| index + 1);
    tree_sitter::Point::new(row, column)
}

/// Replace `old[start..old_end]` with `insert` and describe the edit.
pub(crate) fn apply(
    old: &str,
    start: usize,
    old_end: usize,
    insert: &str,
) -> (String, crate::TextEdit) {
    let start_position = point_at(old, start);
    let old_end_position = point_at(old, old_end);
    let mut text = String::with_capacity(old.len() - (old_end - start) + insert.len());
    text.push_str(&old[..start]);
    text.push_str(insert);
    text.push_str(&old[old_end..]);
    let new_end = start + insert.len();
    let edit = crate::TextEdit {
        start_byte: start as u32,
        old_end_byte: old_end as u32,
        new_end_byte: new_end as u32,
        start_position,
        old_end_position,
        new_end_position: point_at(&text, new_end),
    };
    (text, edit)
}
