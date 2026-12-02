//! Languages understood by the syntax engine.
//!
//! T-0017 ships JSON and Markdown only; T-0018 adds Kotlin, Python and Rust and
//! the file-extension mapping.

use core::fmt;

/// A language with a grammar registered in [`SyntaxEngine`](crate::SyntaxEngine).
///
/// The language is always passed explicitly: mapping a file name or extension
/// to a language is T-0018's job, not the engine's.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Language {
    /// JSON.
    Json,
    /// Markdown (block grammar plus the inline grammar).
    Markdown,
}

impl Language {
    /// Stable lowercase name, used in diagnostics and error messages.
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Json => "json",
            Self::Markdown => "markdown",
        }
    }
}

impl fmt::Display for Language {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}
