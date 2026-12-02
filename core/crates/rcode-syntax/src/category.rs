//! Highlight categories.
//!
//! The category set is frozen by ADR-0004 §3: it is the only highlighting
//! semantic that crosses the Rust/Kotlin boundary. Adding a variant is a
//! compatible change; renaming or removing one is not.

/// What a [`Span`](crate::Span) should be painted as.
///
/// The enum is deliberately coarse: it carries no colours, fonts or theme
/// information (those live in Kotlin), and it does not mirror the tree-sitter
/// capture vocabulary one-to-one. See the capture table in this crate's
/// `README.md` for the exact capture → category mapping.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Category {
    /// Language keywords (`fn`, `if`, `return`, …).
    Keyword,
    /// String and character literals, including escape sequences.
    String,
    /// Numeric literals.
    Number,
    /// Line and block comments.
    Comment,
    /// `true` / `false` / `null` / `nil` and other built-in constants.
    Constant,
    /// Function and method names.
    Function,
    /// Type names.
    Type,
    /// Variables, including built-in and parameter variables.
    Variable,
    /// Object keys, struct fields and other properties.
    Property,
    /// Operators.
    Operator,
    /// Punctuation: delimiters, brackets, separators, list markers.
    Punctuation,
    /// Markup tags.
    Tag,
    /// Markup attributes and attribute values.
    Attribute,
    /// Markup headings, including their markers.
    MarkupHeading,
    /// Markup links: label, destination and autolinks.
    MarkupLink,
    /// Inline code spans, fenced code blocks and other verbatim text.
    MarkupCode,
    /// Markup emphasis: bold and italic share this category in M1.
    MarkupEmphasis,
    /// Anything highlighted that has no better category.
    Other,
}
