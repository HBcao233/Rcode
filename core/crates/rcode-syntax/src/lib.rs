//! Syntax highlighting for Rcode: tree-sitter grammars in, flat byte spans out.
//!
//! The engine owns no text and keeps no state between calls: callers pass a
//! `&str` and get back [`Span`]s whose offsets are UTF-8 bytes relative to that
//! string. Colours and themes stay in Kotlin (ADR-0004 §3).
//!
//! ```no_run
//! use rcode_syntax::{Language, SyntaxEngine};
//!
//! let engine = SyntaxEngine::new()?;
//! let spans = engine.highlight(Language::Json, "{\"key\": 1}")?;
//! # Ok::<(), rcode_syntax::SyntaxError>(())
//! ```
//!
//! See `README.md` for the span contract, the pinned grammar/query versions and
//! the capture audit.

mod capture;
mod category;
mod engine;
mod error;
mod language;
mod span;

pub use category::Category;
pub use engine::SyntaxEngine;
pub use error::SyntaxError;
pub use language::Language;
pub use span::Span;
