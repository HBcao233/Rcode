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
