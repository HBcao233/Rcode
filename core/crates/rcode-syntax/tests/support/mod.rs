//! Shared helpers for the `rcode-syntax` integration tests.
//!
//! Each integration-test binary compiles its own copy, so helpers used by only
//! some of them must not warn as dead code in the others.
#![allow(dead_code)]

use rcode_syntax::{Point, Span, TextEdit};

/// Render spans as one reviewable line per span: offsets, category, and the
/// exact source text the span covers (escaped), so a snapshot diff is readable.
pub fn render(text: &str, spans: &[Span]) -> String {
    let mut out = String::new();
    for span in spans {
        let start = span.start_byte as usize;
        let end = span.end_byte as usize;
        let slice = text.get(start..end).unwrap_or("<invalid range>");
        let category = format!("{:?}", span.category);
        out.push_str(&format!(
            "{:>4}..{:<4} {:<14} {:?}\n",
            span.start_byte, span.end_byte, category, slice
        ));
    }
    out
}

/// Byte offsets of every character boundary of `text`, including the end.
pub fn char_boundaries(text: &str) -> Vec<usize> {
    let mut boundaries: Vec<usize> = text.char_indices().map(|(offset, _)| offset).collect();
    boundaries.push(text.len());
    boundaries
}

/// `Point` of `offset`, which must be a character boundary.
pub fn point_at(text: &str, offset: usize) -> Point {
    let prefix = &text[..offset];
    let row = prefix.matches('\n').count();
    let column = prefix.len() - prefix.rfind('\n').map_or(0, |index| index + 1);
    Point::new(row, column)
}

/// Replace `old[start..old_end]` with `insert` and describe the edit.
pub fn apply(old: &str, start: usize, old_end: usize, insert: &str) -> (String, TextEdit) {
    let start_position = point_at(old, start);
    let old_end_position = point_at(old, old_end);
    let mut text = String::with_capacity(old.len() - (old_end - start) + insert.len());
    text.push_str(&old[..start]);
    text.push_str(insert);
    text.push_str(&old[old_end..]);
    let new_end = start + insert.len();
    let edit = TextEdit {
        start_byte: start as u32,
        old_end_byte: old_end as u32,
        new_end_byte: new_end as u32,
        start_position,
        old_end_position,
        new_end_position: point_at(&text, new_end),
    };
    (text, edit)
}
