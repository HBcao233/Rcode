//! Highlight spans.

use crate::Category;

/// One highlighted byte range.
///
/// # Units
///
/// `start_byte` and `end_byte` are **UTF-8 byte offsets relative to the start
/// of the text that was passed to [`SyntaxEngine::highlight`]**, forming a
/// half-open interval `[start_byte, end_byte)`. They are not character,
/// column or line numbers.
///
/// # Invariants
///
/// The [`SyntaxEngine`] guarantees, for every returned vector:
///
/// - `start_byte < end_byte <= text.len()`;
/// - both offsets lie on a UTF-8 character boundary (`str::is_char_boundary`);
/// - spans are sorted by `start_byte` in strictly ascending order and do not
///   overlap, so `previous.end_byte <= next.start_byte`;
/// - empty text yields an empty vector.
///
/// [`SyntaxEngine`]: crate::SyntaxEngine
/// [`SyntaxEngine::highlight`]: crate::SyntaxEngine::highlight
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Span {
    /// Inclusive start offset, in UTF-8 bytes from the start of the text.
    pub start_byte: u32,
    /// Exclusive end offset, in UTF-8 bytes from the start of the text.
    pub end_byte: u32,
    /// What to paint the range as.
    pub category: Category,
}
