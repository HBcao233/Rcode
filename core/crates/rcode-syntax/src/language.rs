//! Languages understood by the syntax engine.
//!
//! T-0017 shipped JSON and Markdown; T-0018 adds Kotlin, Python and Rust plus
//! the file-extension mapping. The engine itself never guesses a language: it
//! always receives one, and [`Language::from_path`] is the only place where a
//! file name is turned into a language.

use core::fmt;

/// A language with a grammar registered in [`SyntaxEngine`](crate::SyntaxEngine).
///
/// The language is always passed explicitly: mapping a file name or extension
/// to a language is [`Language::from_path`]'s job, not the engine's.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Language {
    /// JSON.
    Json,
    /// Kotlin.
    Kotlin,
    /// Markdown (block grammar plus the inline grammar).
    Markdown,
    /// Python.
    Python,
    /// Rust.
    Rust,
}

impl Language {
    /// Every registered language, in the order the engine compiles them.
    ///
    /// Used by the property tests to assert the span contract for all
    /// grammars instead of a hand-maintained list.
    pub const ALL: &'static [Self] = &[
        Self::Json,
        Self::Kotlin,
        Self::Markdown,
        Self::Python,
        Self::Rust,
    ];

    /// Stable lowercase name, used in diagnostics and error messages.
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Json => "json",
            Self::Kotlin => "kotlin",
            Self::Markdown => "markdown",
            Self::Python => "python",
            Self::Rust => "rust",
        }
    }

    /// Map a file name or path to a language by its extension.
    ///
    /// Case-insensitive (`.KT` is Kotlin), uses the **last** extension
    /// (`a.test.py` is Python) and looks at the last path segment only
    /// (`/a/b/c.rs` is Rust). There is no content sniffing: a file without a
    /// known extension returns `None`, including a bare name (`Makefile`), a
    /// trailing dot (`notes.`) and a dot-file whose whole name is the
    /// extension (`​.py`, `.kts`), which the platform also treats as having no
    /// extension.
    ///
    /// The function is pure, allocates nothing and touches no files; the
    /// Kotlin side passes the SAF display name without reading the document
    /// (T-0020 wiring).
    ///
    /// ```
    /// use rcode_syntax::Language;
    ///
    /// assert_eq!(Language::from_path("/sdcard/Main.KT"), Some(Language::Kotlin));
    /// assert_eq!(Language::from_path("a.test.py"), Some(Language::Python));
    /// assert_eq!(Language::from_path("README"), None);
    /// ```
    #[must_use]
    pub fn from_path(path: &str) -> Option<Self> {
        let file_name = path.rsplit('/').next()?;
        let (stem, extension) = file_name.rsplit_once('.')?;
        // A leading dot means "hidden file", not an extension: `.py` is a file
        // called `.py`, not a Python file (same rule as `std::path::Path`).
        if stem.is_empty() {
            return None;
        }
        if extension.eq_ignore_ascii_case("kt") || extension.eq_ignore_ascii_case("kts") {
            Some(Self::Kotlin)
        } else if extension.eq_ignore_ascii_case("py")
            || extension.eq_ignore_ascii_case("pyi")
            || extension.eq_ignore_ascii_case("pyw")
        {
            Some(Self::Python)
        } else if extension.eq_ignore_ascii_case("rs") {
            Some(Self::Rust)
        } else if extension.eq_ignore_ascii_case("json") {
            Some(Self::Json)
        } else if extension.eq_ignore_ascii_case("md") || extension.eq_ignore_ascii_case("markdown")
        {
            Some(Self::Markdown)
        } else {
            None
        }
    }
}

impl fmt::Display for Language {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[cfg(test)]
mod tests {
    use super::Language;

    #[test]
    fn all_lists_every_variant_once() {
        assert_eq!(
            Language::ALL,
            &[
                Language::Json,
                Language::Kotlin,
                Language::Markdown,
                Language::Python,
                Language::Rust,
            ]
        );
        for language in Language::ALL {
            assert!(!language.as_str().is_empty());
        }
    }

    #[test]
    fn extensions_map_to_languages() {
        let cases = [
            ("a.kt", Language::Kotlin),
            ("a.kts", Language::Kotlin),
            ("a.py", Language::Python),
            ("a.pyi", Language::Python),
            ("a.pyw", Language::Python),
            ("a.rs", Language::Rust),
            ("a.json", Language::Json),
            ("a.md", Language::Markdown),
            ("a.markdown", Language::Markdown),
        ];
        for (path, expected) in cases {
            assert_eq!(Language::from_path(path), Some(expected), "path {path}");
        }
    }

    #[test]
    fn extension_match_is_case_insensitive() {
        assert_eq!(Language::from_path("Main.KT"), Some(Language::Kotlin));
        assert_eq!(Language::from_path("SCRIPT.PYI"), Some(Language::Python));
        assert_eq!(Language::from_path("lib.Rs"), Some(Language::Rust));
        assert_eq!(Language::from_path("README.MD"), Some(Language::Markdown));
    }

    #[test]
    fn only_the_last_extension_counts() {
        assert_eq!(Language::from_path("a.test.py"), Some(Language::Python));
        assert_eq!(Language::from_path("a.rs.txt"), None);
        assert_eq!(Language::from_path("a.tar.md"), Some(Language::Markdown));
    }

    #[test]
    fn paths_use_the_last_segment() {
        assert_eq!(Language::from_path("/a/b/c.rs"), Some(Language::Rust));
        assert_eq!(
            Language::from_path("/sdcard/notes/readme.markdown"),
            Some(Language::Markdown)
        );
        assert_eq!(Language::from_path("/a.b/c"), None);
        assert_eq!(Language::from_path("a.b/c.json"), Some(Language::Json));
    }

    #[test]
    fn unknown_or_missing_extensions_return_none() {
        for path in [
            "",
            "README",
            "Makefile",
            "notes.",
            ".py",
            ".kts",
            ".gitignore",
            "/a/b/",
            "a.rs.",
            "a.txt",
            "a.jsonc",
            "a.rs.bak",
        ] {
            assert_eq!(Language::from_path(path), None, "path {path:?}");
        }
    }

    #[test]
    fn non_ascii_names_do_not_panic() {
        assert_eq!(Language::from_path("中文.py"), Some(Language::Python));
        assert_eq!(Language::from_path("🙂.kt"), Some(Language::Kotlin));
        assert_eq!(Language::from_path("🙂.中文"), None);
    }
}
