//! Syntax highlighting for Rcode: tree-sitter grammars in, flat byte spans out.
//!
//! Two entry points, one span contract:
//!
//! - [`SyntaxEngine::highlight`] parses and highlights the whole text. Use it
//!   for the first frame, for tests, and as the degraded path when incremental
//!   state was lost.
//! - [`SyntaxSession`] owns the incremental tree of one document: describe each
//!   edit with [`TextEdit`], then call [`SyntaxSession::highlight`] and only the
//!   changed byte ranges are re-parsed and re-queried.
//!
//! Neither entry point owns or copies the text: callers pass a `&str` and get
//! back [`Span`]s whose offsets are UTF-8 bytes relative to that string. Colours
//! and themes stay in Kotlin (ADR-0004 §3).
//!
//! ```
//! use std::sync::Arc;
//!
//! use rcode_syntax::{Language, SyntaxEngine, SyntaxSession};
//!
//! let engine = Arc::new(SyntaxEngine::new()?);
//! let mut session = SyntaxSession::with_engine(engine, Language::Json);
//! let spans = session.highlight("{\"key\": 1}")?;
//! assert!(!spans.is_empty());
//! # Ok::<(), rcode_syntax::SyntaxError>(())
//! ```
//!
//! See `README.md` for the span contract, the incremental model, the pinned
//! grammar/query versions and the capture audit.

mod capture;
mod category;
mod engine;
mod error;
mod language;
mod session;
mod span;

#[cfg(test)]
mod test_text;

pub use category::Category;
pub use engine::SyntaxEngine;
pub use error::SyntaxError;
pub use language::Language;
pub use session::{HighlightStats, SyntaxSession, TextEdit};
pub use span::Span;
pub use tree_sitter::Point;

/// Cooperative cancellation check for one highlight pass.
///
/// Implementations return `true` once the caller wants the pass to stop. The
/// engine checks it in tree-sitter's parse and query progress callbacks, so a
/// cancelled pass returns [`SyntaxError::Cancelled`] quickly and never installs
/// partial results. `None` runs the pass without cancellation checks.
pub type CancelCheck<'a> = &'a dyn Fn() -> bool;

use std::sync::{Arc, OnceLock};

/// Process-wide compiled engine, built on first use.
///
/// Building the engine compiles every grammar query, so sharing one instance
/// keeps the cost and the memory constant in the number of open documents
/// (ADR-0005 §4). The result, including a construction failure, is cached: a
/// broken engine is reported by every caller instead of being retried per
/// document, and callers degrade to no highlighting (ADR-0004 §7).
///
/// # Errors
///
/// The engine's error message when the grammars or queries failed to compile.
pub fn shared_engine() -> Result<Arc<SyntaxEngine>, String> {
    static SHARED: OnceLock<Result<Arc<SyntaxEngine>, String>> = OnceLock::new();
    SHARED
        .get_or_init(|| {
            SyntaxEngine::new()
                .map(Arc::new)
                .map_err(|error| error.to_string())
        })
        .clone()
}
