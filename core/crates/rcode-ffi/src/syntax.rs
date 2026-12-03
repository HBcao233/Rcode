//! FFI types for syntax highlighting (T-0020).
//!
//! The highlighting engine itself lives in `rcode-syntax`; this module only
//! mirrors the frozen [`Category`] vocabulary and the language set across the
//! FFI boundary and defines the records returned by
//! [`EditorSession::refresh_highlight`] and [`EditorSession::viewport`].
//!
//! Units: every byte offset is a **UTF-8 byte offset relative to the start of
//! the document**, the same unit as the rest of the editing session. Ranges are
//! half-open (`start_byte < end_byte`). Colours and fonts stay in Kotlin
//! (ADR-0004 §3).
//!
//! [`EditorSession::refresh_highlight`]: crate::EditorSession::refresh_highlight
//! [`EditorSession::viewport`]: crate::EditorSession::viewport

use rcode_syntax::{Category, Language};

/// Upper bound for the spans one [`viewport`](crate::EditorSession::viewport)
/// call returns.
///
/// A pathological single line (one huge string or comment) can produce far more
/// spans than the screen needs. Above this limit the window is truncated and
/// `highlight_truncated` is set; the rest is simply not painted.
pub(crate) const MAX_WINDOW_SPANS: usize = 20_000;

/// A language with a compiled grammar, passed to
/// [`EditorSession::set_language_hint`](crate::EditorSession::set_language_hint).
///
/// One-to-one with [`rcode_syntax::Language`]. `None` (no hint, or an unknown
/// file extension) means "plain text": editing works normally and no spans are
/// produced.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum SyntaxLanguage {
    /// JSON.
    Json,
    /// Markdown.
    Markdown,
    /// Kotlin.
    Kotlin,
    /// Python.
    Python,
    /// Rust.
    Rust,
}

impl From<Language> for SyntaxLanguage {
    fn from(language: Language) -> Self {
        match language {
            Language::Json => Self::Json,
            Language::Markdown => Self::Markdown,
            Language::Kotlin => Self::Kotlin,
            Language::Python => Self::Python,
            Language::Rust => Self::Rust,
        }
    }
}

impl From<SyntaxLanguage> for Language {
    fn from(language: SyntaxLanguage) -> Self {
        match language {
            SyntaxLanguage::Json => Self::Json,
            SyntaxLanguage::Markdown => Self::Markdown,
            SyntaxLanguage::Kotlin => Self::Kotlin,
            SyntaxLanguage::Python => Self::Python,
            SyntaxLanguage::Rust => Self::Rust,
        }
    }
}

/// What to paint a [`HighlightSpan`] as.
///
/// One-to-one with the frozen 18-value [`rcode_syntax::Category`] (ADR-0004 §3).
/// The variant set may only grow; Kotlin maps every variant to a theme colour
/// with an exhaustive `when`, so adding one here is a compile error there.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum HighlightKind {
    /// Keywords (`fn`, `if`, `return`, …).
    Keyword,
    /// String and character literals.
    String,
    /// Numeric literals.
    Number,
    /// Line and block comments.
    Comment,
    /// `true` / `false` / `null` and similar built-in constants.
    Constant,
    /// Function and method names.
    Function,
    /// Type names.
    Type,
    /// Variables, including parameters and built-ins.
    Variable,
    /// Object keys, struct fields and other properties.
    Property,
    /// Operators.
    Operator,
    /// Delimiters, brackets, separators and list markers.
    Punctuation,
    /// Markup tags.
    Tag,
    /// Markup attributes and attribute values.
    Attribute,
    /// Markup headings, markers included.
    MarkupHeading,
    /// Markup links: label, destination and autolinks.
    MarkupLink,
    /// Inline code and fenced code blocks.
    MarkupCode,
    /// Markup emphasis (bold and italic share this kind in M1).
    MarkupEmphasis,
    /// Highlighted text with no better category.
    Other,
}

impl From<Category> for HighlightKind {
    fn from(category: Category) -> Self {
        match category {
            Category::Keyword => Self::Keyword,
            Category::String => Self::String,
            Category::Number => Self::Number,
            Category::Comment => Self::Comment,
            Category::Constant => Self::Constant,
            Category::Function => Self::Function,
            Category::Type => Self::Type,
            Category::Variable => Self::Variable,
            Category::Property => Self::Property,
            Category::Operator => Self::Operator,
            Category::Punctuation => Self::Punctuation,
            Category::Tag => Self::Tag,
            Category::Attribute => Self::Attribute,
            Category::MarkupHeading => Self::MarkupHeading,
            Category::MarkupLink => Self::MarkupLink,
            Category::MarkupCode => Self::MarkupCode,
            Category::MarkupEmphasis => Self::MarkupEmphasis,
            Category::Other => Self::Other,
        }
    }
}

/// One highlighted half-open byte range, clipped to the requested window.
///
/// Offsets are UTF-8 bytes from the start of the document; the list returned by
/// [`viewport`](crate::EditorSession::viewport) is sorted by `start_byte` and
/// never overlaps.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct HighlightSpan {
    /// Inclusive start, in UTF-8 bytes from the document start.
    pub start_byte: u32,
    /// Exclusive end, in UTF-8 bytes from the document start.
    pub end_byte: u32,
    /// What to paint the range as.
    pub kind: HighlightKind,
}

impl From<&rcode_syntax::Span> for HighlightSpan {
    fn from(span: &rcode_syntax::Span) -> Self {
        Self {
            start_byte: span.start_byte,
            end_byte: span.end_byte,
            kind: span.category.into(),
        }
    }
}

/// Result of [`EditorSession::refresh_highlight`](crate::EditorSession::refresh_highlight).
///
/// Highlighting failures do not surface as errors: they are logged in Rust and
/// reported through [`Self::complete`] (ADR-0004 §7). The caller retries later;
/// opening, editing and saving are never blocked.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct HighlightRefresh {
    /// Document version this pass started from.
    pub version: u64,
    /// Number of cached spans for the whole document (not just the window).
    pub span_count: u32,
    /// `false` when the text (or the language) changed while parsing: the
    /// result was discarded and the caller should retry after the next edit.
    ///
    /// `true` also when the document has no language (plain text): there is
    /// nothing to do.
    pub complete: bool,
    /// `true` when this pass had to re-highlight the whole text after tree-sitter
    /// produced an error tree (T-0019 D1) even though edits had been applied.
    pub fallback_full: bool,
    /// Time spent in the parse + query call, in milliseconds (logs and
    /// benchmarks only; never a UI value).
    pub elapsed_millis: u32,
}

impl HighlightRefresh {
    /// A degraded result: nothing parsed, nothing cached.
    pub(crate) fn empty(version: u64, complete: bool) -> Self {
        Self {
            version,
            span_count: 0,
            complete,
            fallback_full: false,
            elapsed_millis: 0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_category_maps_to_a_kind() {
        // Exhaustive by construction; this only pins the count so a new category
        // cannot be added silently (the compiler catches the `match`).
        let categories = [
            Category::Keyword,
            Category::String,
            Category::Number,
            Category::Comment,
            Category::Constant,
            Category::Function,
            Category::Type,
            Category::Variable,
            Category::Property,
            Category::Operator,
            Category::Punctuation,
            Category::Tag,
            Category::Attribute,
            Category::MarkupHeading,
            Category::MarkupLink,
            Category::MarkupCode,
            Category::MarkupEmphasis,
            Category::Other,
        ];
        assert_eq!(categories.len(), 18);
        let mut kinds = Vec::new();
        for category in categories {
            kinds.push(HighlightKind::from(category));
        }
        kinds.sort_by_key(|kind| format!("{kind:?}"));
        kinds.dedup();
        assert_eq!(kinds.len(), 18);
    }

    #[test]
    fn every_language_round_trips() {
        for language in Language::ALL {
            let ffi = SyntaxLanguage::from(*language);
            assert_eq!(Language::from(ffi), *language);
        }
    }
}
