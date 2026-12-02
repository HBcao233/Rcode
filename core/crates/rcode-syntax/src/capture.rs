//! Capture name → [`Category`] mapping.
//!
//! The queries in `queries/` are vendored (ADR-0004 §2), so this table is the
//! single place where the capture vocabulary of the pinned grammars meets the
//! frozen category set. Every capture name that appears in a vendored query
//! must have an explicit entry here, including the ones that are deliberately
//! not highlighted — see the audit in `README.md` and the
//! `every_query_capture_is_audited` unit test.
//!
//! The table is the **union** of the capture names of all five grammars
//! (ADR-0004 §3): the same name always paints the same category, whichever
//! grammar produced it.

use crate::Category;

/// Captures that are explicitly mapped to a paint category.
///
/// This is the audited table required by ADR-0004 §8 / T-0017 V13 / T-0018 V6.
/// Adding a language means adding its capture names here; the audit test fails
/// if a vendored query uses a capture this table does not list.
pub(crate) const MAPPED: &[(&str, Category)] = &[
    // JSON (tree-sitter-json 0.24.8, queries/highlights.scm).
    ("string.special.key", Category::Property),
    ("string", Category::String),
    ("escape", Category::String),
    ("number", Category::Number),
    ("constant.builtin", Category::Constant),
    ("comment", Category::Comment),
    // Markdown block grammar (tree-sitter-md 0.5.4, tree-sitter-markdown/queries).
    ("text.title", Category::MarkupHeading),
    ("text.literal", Category::MarkupCode),
    ("text.uri", Category::MarkupLink),
    ("text.reference", Category::MarkupLink),
    ("punctuation.special", Category::Punctuation),
    ("punctuation.delimiter", Category::Punctuation),
    ("string.escape", Category::String),
    // Markdown inline grammar (tree-sitter-md 0.5.4,
    // tree-sitter-markdown-inline/queries). Bold and italic share a category
    // in M1 (ADR-0004 §3).
    ("text.emphasis", Category::MarkupEmphasis),
    ("text.strong", Category::MarkupEmphasis),
    // Kotlin / Python / Rust (T-0018). `keyword.*`, `function.*`, `type.*` and
    // `variable.*` are collapsed onto their base category: the 18-category set
    // has no separate slots for modifiers, methods or builtins (ADR-0004 §3).
    ("keyword", Category::Keyword),
    ("keyword.conditional", Category::Keyword),
    ("keyword.coroutine", Category::Keyword),
    ("keyword.directive", Category::Keyword),
    ("keyword.exception", Category::Keyword),
    ("keyword.function", Category::Keyword),
    ("keyword.import", Category::Keyword),
    ("keyword.modifier", Category::Keyword),
    ("keyword.repeat", Category::Keyword),
    ("keyword.return", Category::Keyword),
    ("keyword.type", Category::Keyword),
    ("function", Category::Function),
    ("function.builtin", Category::Function),
    ("function.call", Category::Function),
    ("function.macro", Category::Function),
    ("function.method", Category::Function),
    ("type", Category::Type),
    ("type.builtin", Category::Type),
    ("type.definition", Category::Type),
    // No dedicated category for labels/lifetimes in M1; they are painted like
    // types, which is how most editors theme Rust lifetimes.
    ("label", Category::Type),
    // Constructors (Kotlin `primary_constructor`, upper-case Python and Rust
    // identifiers) name a type, so they share `Type`.
    ("constructor", Category::Type),
    // Kotlin package segments (`package_header`); no namespace category in M1.
    ("module", Category::Type),
    ("variable", Category::Variable),
    ("variable.builtin", Category::Variable),
    ("variable.parameter", Category::Variable),
    // `variable.member` is a class parameter or a `a.b.c` member access, i.e.
    // the same thing as `field_identifier`/`attribute`, so it paints Property.
    ("variable.member", Category::Property),
    ("property", Category::Property),
    ("constant", Category::Constant),
    // Kotlin booleans and null are captured as `@boolean`; there is no
    // separate null category, both are `Constant`.
    ("boolean", Category::Constant),
    ("number.float", Category::Number),
    ("comment.documentation", Category::Comment),
    // Character literals are one-character strings for painting purposes; M1
    // has no `Character` category.
    ("character", Category::String),
    // Kotlin's wildcard import `*` and its nullable `?` marker; neither is an
    // operator, both are syntax punctuation.
    ("character.special", Category::Punctuation),
    ("string.regexp", Category::String),
    ("operator", Category::Operator),
    ("punctuation.bracket", Category::Punctuation),
    ("attribute", Category::Attribute),
];

/// Captures that are known but must not produce a span.
///
/// This is the explicit "deliberately not highlighted" half of the audit
/// (ADR-0004 §8). `none` is the upstream convention for "explicitly leave this
/// node alone" (for example `code_fence_content` in Markdown, Q-T17-3, and the
/// interpolated identifier inside a Kotlin string). Injection and local-variable
/// captures are consumed by tree-sitter-highlight itself and are not paint
/// instructions; the vendored queries do not use them today but an upgrade
/// might.
const NOT_HIGHLIGHTED: &[&str] = &[
    "none",
    // Neovim-only marker for "leave spelling to the spell checker"; it carries
    // no paint instruction.
    "spell",
    // Neovim-only marker for embedded/injected languages. M1 has no injections
    // (Q-T18-4); painting the whole interpolation would overpaint the braces
    // and the identifier inside.
    "embedded",
    // Private helper captures of the Kotlin query: they only exist to feed a
    // `#match?`/`#eq?` predicate, never to paint (see `category_for`).
    "_class",
    "_function",
    "_import",
    "injection.content",
    "injection.language",
    "local.definition",
    "local.definition-value",
    "local.reference",
    "local.scope",
];

/// Map a capture name to the category it paints.
///
/// Returns `None` for captures that are deliberately not highlighted. Capture
/// names that are neither mapped nor skipped fall back to [`Category::Other`]
/// (ADR-0004 §3) — except private `_`-prefixed captures, which are internals of
/// a query and never paint.
#[must_use]
pub(crate) fn category_for(capture: &str) -> Option<Category> {
    if NOT_HIGHLIGHTED.contains(&capture) || capture.starts_with('_') {
        return None;
    }
    if let Some((_, category)) = MAPPED.iter().find(|(name, _)| *name == capture) {
        return Some(*category);
    }
    Some(Category::Other)
}

/// Whether a capture has an explicit row in [`MAPPED`] or [`NOT_HIGHLIGHTED`].
///
/// The audit test requires this to be `true` for every capture used by a
/// vendored query; relying on the `Other` fallback is exactly what V13/V6
/// forbid.
#[cfg(test)]
pub(crate) fn is_explicitly_audited(capture: &str) -> bool {
    NOT_HIGHLIGHTED.contains(&capture) || MAPPED.iter().any(|(name, _)| *name == capture)
}

#[cfg(test)]
mod tests {
    use super::{MAPPED, NOT_HIGHLIGHTED, category_for, is_explicitly_audited};
    use crate::Category;

    #[test]
    fn known_captures_map_to_their_category() {
        let expected = [
            ("string.special.key", Category::Property),
            ("string", Category::String),
            ("number", Category::Number),
            ("constant.builtin", Category::Constant),
            ("comment", Category::Comment),
            ("escape", Category::String),
            ("text.title", Category::MarkupHeading),
            ("text.literal", Category::MarkupCode),
            ("text.uri", Category::MarkupLink),
            ("text.reference", Category::MarkupLink),
            ("punctuation.special", Category::Punctuation),
            ("punctuation.delimiter", Category::Punctuation),
            ("string.escape", Category::String),
            ("text.emphasis", Category::MarkupEmphasis),
            ("text.strong", Category::MarkupEmphasis),
            ("keyword", Category::Keyword),
            ("keyword.conditional", Category::Keyword),
            ("keyword.coroutine", Category::Keyword),
            ("keyword.directive", Category::Keyword),
            ("keyword.exception", Category::Keyword),
            ("keyword.function", Category::Keyword),
            ("keyword.import", Category::Keyword),
            ("keyword.modifier", Category::Keyword),
            ("keyword.repeat", Category::Keyword),
            ("keyword.return", Category::Keyword),
            ("keyword.type", Category::Keyword),
            ("function", Category::Function),
            ("function.builtin", Category::Function),
            ("function.call", Category::Function),
            ("function.macro", Category::Function),
            ("function.method", Category::Function),
            ("type", Category::Type),
            ("type.builtin", Category::Type),
            ("type.definition", Category::Type),
            ("label", Category::Type),
            ("constructor", Category::Type),
            ("module", Category::Type),
            ("variable", Category::Variable),
            ("variable.builtin", Category::Variable),
            ("variable.parameter", Category::Variable),
            ("variable.member", Category::Property),
            ("property", Category::Property),
            ("constant", Category::Constant),
            ("boolean", Category::Constant),
            ("number.float", Category::Number),
            ("comment.documentation", Category::Comment),
            ("character", Category::String),
            ("character.special", Category::Punctuation),
            ("string.regexp", Category::String),
            ("operator", Category::Operator),
            ("punctuation.bracket", Category::Punctuation),
            ("attribute", Category::Attribute),
        ];
        for (capture, category) in expected {
            assert_eq!(category_for(capture), Some(category), "capture {capture}");
        }
        assert_eq!(MAPPED.len(), expected.len());
    }

    #[test]
    fn skip_list_is_never_highlighted() {
        for capture in NOT_HIGHLIGHTED {
            assert_eq!(category_for(capture), None, "capture {capture}");
            assert!(is_explicitly_audited(capture), "capture {capture}");
        }
    }

    #[test]
    fn private_captures_and_unknown_captures() {
        assert_eq!(category_for("_helper"), None);
        assert!(!is_explicitly_audited("_helper"));
        assert_eq!(category_for("function"), Some(Category::Function));
        assert!(is_explicitly_audited("function"));
        assert_eq!(category_for("not_in_any_query"), Some(Category::Other));
        assert!(!is_explicitly_audited("not_in_any_query"));
    }
}
