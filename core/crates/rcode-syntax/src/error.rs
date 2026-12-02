//! Errors returned by [`SyntaxEngine`](crate::SyntaxEngine).

use crate::Language;

/// A failure to build the engine or to run a highlight pass.
///
/// Parse errors in the *document* are not errors: tree-sitter turns them into
/// `ERROR`/missing nodes and the engine still returns the spans it found. Only
/// configuration or internal failures end up here, and callers are expected to
/// degrade to "no highlighting for this pass" rather than block editing.
#[derive(Debug, thiserror::Error)]
pub enum SyntaxError {
    /// The grammar could not be loaded into a parser.
    #[error("failed to load the {language} grammar: {source}")]
    Language {
        /// Language whose grammar failed to load.
        language: Language,
        /// Underlying tree-sitter error.
        #[source]
        source: tree_sitter::LanguageError,
    },

    /// A highlight or injection query did not compile against its grammar.
    ///
    /// Query text is pinned with the grammar version (ADR-0004 §2), so this is
    /// a programming or dependency-upgrade error, not a user input error.
    #[error("failed to compile the {language} highlight query: {source}")]
    Query {
        /// Language whose query failed to compile.
        language: Language,
        /// Underlying query error, with the offending pattern and byte range.
        #[source]
        source: tree_sitter::QueryError,
    },

    /// tree-sitter produced no tree for the input.
    #[error("tree-sitter returned no parse tree for {language}")]
    ParseFailed {
        /// Language that was being parsed.
        language: Language,
    },

    /// A highlight pass failed after the tree was parsed.
    #[error("highlighting {language} failed: {source}")]
    Highlight {
        /// Language that was being highlighted.
        language: Language,
        /// Underlying tree-sitter-highlight error.
        #[source]
        source: tree_sitter_highlight::Error,
    },

    /// The text is too large for the `u32` span offsets.
    ///
    /// Opening is capped at 64 MiB (Q-T12-3), so this can only be hit by a
    /// caller that bypassed the cap; it is reported instead of truncating.
    #[error("text is {len} bytes; highlight offsets are u32")]
    TextTooLarge {
        /// Length of the rejected text, in bytes.
        len: usize,
    },
}
