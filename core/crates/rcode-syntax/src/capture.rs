//! Capture name → [`Category`] mapping.
//!
//! The queries in `queries/` are vendored (ADR-0004 §2), so this table is the
//! single place where the capture vocabulary of the pinned grammars meets the
//! frozen category set. Every capture name that appears in a vendored query
//! must have an explicit entry here, including the ones that are deliberately
//! not highlighted — see the audit in `README.md` and the
//! `every_query_capture_is_audited` unit test.

use crate::Category;

/// Captures that are explicitly mapped to a paint category.
///
/// This is the audited table required by ADR-0004 §8 / T-0017 V13. Adding a
/// language means adding its capture names here; the audit test fails if a
/// vendored query uses a capture this table does not list.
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
];

/// Captures that are known but must not produce a span.
///
/// `none` is the upstream convention for "explicitly leave this node alone"
/// (for example `code_fence_content` in Markdown, Q-T17-3). Injection and
/// local-variable captures are consumed by tree-sitter-highlight itself and are
/// not paint instructions; they are listed for completeness because the
/// vendored queries do not use them today but an upgrade might.
const NOT_HIGHLIGHTED: &[&str] = &[
    "none",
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
/// vendored query; relying on the `Other` fallback is exactly what V13 forbids.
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
        assert_eq!(category_for("function"), Some(Category::Other));
        assert!(!is_explicitly_audited("function"));
    }
}
