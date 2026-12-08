//! Errors returned by [`SyntaxEngine`](crate::SyntaxEngine) and
//! [`SyntaxSession`](crate::SyntaxSession).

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

    /// The caller cancelled the pass through [`CancelCheck`](crate::CancelCheck).
    ///
    /// No result was installed: the document keeps whatever state it had before
    /// the pass, and the tree may have to be rebuilt by the next call.
    #[error("the highlight pass was cancelled")]
    Cancelled,

    /// An edit handed to [`SyntaxSession::edit`](crate::SyntaxSession::edit)
    /// is not a valid edit of the text the session knows about.
    ///
    /// Rejected edits do not change the session state. Reasons include inverted
    /// offsets and an edit past the end of the document.
    #[error("invalid edit: {reason}")]
    InvalidEdit {
        /// Short, stable description of what is wrong.
        reason: &'static str,
    },

    /// The text passed to [`SyntaxSession::highlight`](crate::SyntaxSession::highlight)
    /// has a different length than the edits imply.
    ///
    /// This catches callers that changed their text without calling
    /// [`SyntaxSession::edit`](crate::SyntaxSession::edit) (or the reverse).
    #[error("text is {actual} bytes but the edits imply {expected} bytes")]
    LengthMismatch {
        /// Length implied by the edits applied since the last highlight.
        expected: u32,
        /// Length of the text that was passed in.
        actual: u32,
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
