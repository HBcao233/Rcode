# rcode-syntax

Syntax highlighting for Rcode: tree-sitter grammars in, flat UTF-8 byte spans
out. Pure Rust — no UniFFI, no Android APIs, no Kotlin.

T-0017 shipped the framework and JSON/Markdown; T-0018 adds Kotlin, Python and
Rust plus the file-extension → language mapping; T-0019 adds the incremental
session (`SyntaxSession`) and drops `tree-sitter-highlight` from the production
path (it is now a dev-dependency used as a test oracle). The FFI surface and the
viewport/prefetch policy are T-0020. The framework choice and the contract are
fixed by [ADR-0004](../../../.agents/decisions/0004-syntax-highlighting.md).

## Public API

| Item | Purpose |
|---|---|
| `SyntaxEngine::new() -> Result<SyntaxEngine, SyntaxError>` | Compile the grammars and the vendored queries once; intended for start-up. |
| `SyntaxEngine::highlight(Language, &str) -> Result<Vec<Span>, SyntaxError>` | Full parse + highlight of the whole text (first frame, degraded path, tests). |
| `SyntaxSession::new(Language)` / `SyntaxSession::with_engine(Arc<SyntaxEngine>, Language)` | Incremental highlight state for one document. Share one engine across sessions. |
| `SyntaxSession::edit(TextEdit)` | Apply one edit (already applied to the caller's text) to the tree and the caches. |
| `SyntaxSession::highlight(&str) -> Result<&[Span], SyntaxError>` | Reparse and re-query only what changed; returns the full span list of `text`. |
| `SyntaxSession::spans() -> &[Span]` | Read-only view of the last `highlight` result; never parses, empty before the first highlight and after `reset` (T-0020 rendering). |
| `SyntaxSession::stats() -> HighlightStats` | Work the last `highlight` did (`reparsed_bytes`, `queried_bytes`, `rehighlighted_ranges`, `reused_spans`). |
| `SyntaxSession::reset()` | Drop the tree/cache; the next `highlight` is a full one. |
| `TextEdit { start_byte, old_end_byte, new_end_byte, *_position }` | One edit in UTF-8 bytes and `tree_sitter::Point`s (row + byte column). |
| `Language::{Json, Kotlin, Markdown, Python, Rust}` | Grammar selector; the caller always passes it explicitly (use `Language::from_path` to derive it from a file name). |
| `Language::from_path(&str) -> Option<Language>` | Pure, case-insensitive extension lookup (see below). |
| `Language::ALL` | Every registered language, in compile order; used by the property tests. |
| `Span { start_byte, end_byte, category }` | One half-open UTF-8 byte range and what to paint it as. |
| `Category` | The frozen 18-value paint vocabulary (ADR-0004 §3); colors stay in Kotlin. |
| `SyntaxError` | Query/language/parse/edit failures, all `thiserror`-described. |

`SyntaxEngine` is immutable, `Send + Sync`, and keeps no state between calls
(asserted by `engine_is_send_and_sync`). Each full call allocates its own
query cursor and parser, so T-0020 can call it from `Dispatchers.Default` or from
several threads without a lock. `SyntaxSession` is `Send` but **not** `Sync`
(`tree_sitter::Tree` is not `Sync`): one session per document, used serially by
its owner (T-0020 runs it on `Dispatchers.Default`, one document per coroutine).

## File name → language (`Language::from_path`)

```rust
pub fn from_path(path: &str) -> Option<Language>
```

- **Extension only, no content sniffing** (Q-T18-5): shebangs, `Makefile`-style
  names and unknown extensions all return `None`; the file is still editable,
  it is just not highlighted in M1.
- Case-insensitive (`Main.KT` → Kotlin) and uses the **last** extension
  (`a.test.py` → Python).
- Only the last path segment is considered (`/a/b/c.rs` → Rust).
- A bare name (`README`), a trailing dot (`notes.`) and a dot-file whose whole
  name is the extension (`.py`, `.kts`) return `None` — the same rule as
  `std::path::Path`, which does not treat a leading dot as an extension.
- Pure and allocation-free; Kotlin passes the SAF display name, it never reads
  the document to choose a grammar (T-0020 wiring).

| Extension | Language |
|---|---|
| `.kt`, `.kts` | `Kotlin` |
| `.py`, `.pyi`, `.pyw` | `Python` |
| `.rs` | `Rust` |
| `.json` | `Json` |
| `.md`, `.markdown` | `Markdown` |

Everything else → `None`.

## Span contract

- Offsets are **UTF-8 byte offsets relative to the start of the text passed to
  `highlight`**, half-open `[start_byte, end_byte)`. They are not character,
  column, line or UTF-16 offsets.
- `0 <= start_byte < end_byte <= text.len()`.
- Both offsets are UTF-8 character boundaries (`str::is_char_boundary`).
- Spans are sorted by `start_byte` in strictly ascending order and never
  overlap.
- Empty text → empty vector.
- **Document syntax errors are not API errors.** tree-sitter reports them as
  `ERROR`/missing nodes; the engine returns whatever spans it can attribute.
  Only query compilation, grammar loading or tree-sitter internals produce
  `Err`. Callers degrade to "no highlighting for this pass" (ADR-0004 §7).
- Deterministic: the same input returns the same spans in the same order
  (`highlight_is_deterministic`, plus the 5 × 1000-case `proptest` suite).
- `u32` offsets are enough because opening is capped at 64 MiB (Q-T12-3); a
  bigger string returns `SyntaxError::TextTooLarge` instead of truncating.

## Incremental highlighting (`SyntaxSession`)

T-0019 adds a second path next to the full one. It exists because
`tree-sitter-highlight` cannot do incremental highlighting: its public
iterators always call `parser.parse_with_options(…, None, …)`, i.e. they parse
the whole document again on every call. The engine therefore walks the query
itself (see below) and the session reuses the parse tree and the painted
captures.

### Call order and units

```text
buffer applies the edit to its text
    -> session.edit(TextEdit)        // records the edit, invalidates caches
    -> session.highlight(new_text)   // parse + query only the changed parts
```

- Every offset is a **UTF-8 byte offset** into the document; positions are
  `tree_sitter::Point` (row, and byte column inside the row, not a character
  column).
- The first `highlight` establishes the document length. A later `highlight`
  whose text length does not match the edits returns
  `SyntaxError::LengthMismatch`; an edit before the first `highlight`, an
  inverted offset, or an edit past the end returns `SyntaxError::InvalidEdit`.
  A rejected edit does not change session state.
- Several `edit` calls may be coalesced before one `highlight`; the session
  only keeps dirty ranges. `highlight` without an edit returns the cached spans
  and reports a zeroed `HighlightStats`.
- `reset` drops the tree and every cache; the next `highlight` is a full one.

### What the caches hold

The session caches the **painted captures** of the current tree, not raw text:
one `Capture { start_byte, end_byte, category }` per node whose last matching
capture paints something (the same-node "last capture wins" rule as
`tree-sitter-highlight`). Text is never copied: the caller owns it and passes
`&str` on every call.

`edit` maps the cached ranges into the new coordinates: captures entirely before
the edit stay, captures entirely after it shift by the byte delta, captures that
overlap it are dropped. Each edit also widens the **dirty set**: the edit range
plus every dropped capture's new extent.

`highlight` then:

1. reparses with `Parser::parse(text, Some(&edited_old_tree))`;
2. adds `Tree::changed_ranges` of the two trees to the dirty set;
3. grows every dirty range to whole lines and by one byte on each side (a node
   that only *touches* the edit may have absorbed the new/removed bytes, and a
   range query only returns nodes that intersect it);
4. queries the dirty ranges with `QueryCursor::set_byte_range`, and grows the
   dirty set again to the full extent of every capture it finds, until stable
   (a changed comment/string must be re-queried whole, otherwise its stale
   painted children outside the original range would survive);
5. keeps the cached captures outside the final dirty set, merges the fresh
   ones, sorts by `start_byte` and feeds the same event algorithm as the full
   path, so both produce byte-identical spans.

The order matters: the Rust binding forwards `Tree::changed_ranges(&self,
other)` straight to C's `ts_tree_get_changed_ranges(old_tree, new_tree)`, so the
call must be `old_tree.changed_ranges(&new_tree)` (calling it on the new tree
silently returns an empty list).

### Error trees take the full path

Tree-sitter's error recovery is not guaranteed to build the same tree as a full
parse: reused subtrees change which recovery path runs, so an incremental parse
of a broken document can differ from a fresh parse of the same text. To keep the
"incremental == full" contract (A10) unconditional, `highlight` falls back to
`SyntaxEngine::highlight` for the whole document whenever the incremental tree
has `has_error()`. Valid documents (the common editing case, and every
benchmark) stay incremental; a document with a syntax error is highlighted in
full until it parses cleanly again. `HighlightStats` reports the fallback
honestly (`reparsed_bytes`/`queried_bytes` equal to the text length,
`reused_spans` zero).

### `HighlightStats`

| Field | Meaning |
|---|---|
| `reparsed_bytes` | Bytes covered by `changed_ranges` (the tree-level work). Equal to the text length for a full pass. |
| `queried_bytes` | Bytes fed to a query cursor, summed over all ranges and iterations, plus re-parsed Markdown inline blocks. Equal to the text length for a full pass. |
| `rehighlighted_ranges` | Number of query ranges that were run (plus re-highlighted inline blocks). |
| `reused_spans` | Cached painted captures kept as-is (plus reused Markdown inline blocks). |

For a document of a few KiB with a one-byte edit inside a comment/string, a
single re-query of the edited line is enough: the tests assert
`queried_bytes * 4 < text.len()`, `reparsed_bytes < text.len()`,
`reused_spans > 0`, and that the spans before and after the edited line are
byte-identical (T-0019 V4).

## Grammar and query pinning

| Piece | Version | License | Source |
|---|---|---|---|
| `tree-sitter` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter |
| `tree-sitter-highlight` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter (same version line); **dev-dependency only**, the test oracle for T-0019 V3 |
| `tree-sitter-json` | 0.24.8 | MIT | github.com/tree-sitter/tree-sitter-json |
| `tree-sitter-md` | 0.5.4 | MIT | github.com/tree-sitter-grammars/tree-sitter-markdown |
| `tree-sitter-python` | 0.25.0 | MIT | github.com/tree-sitter/tree-sitter-python |
| `tree-sitter-rust` | 0.24.2 | MIT | github.com/tree-sitter/tree-sitter-rust |
| `tree-sitter-kotlin-ng` | 1.1.0 | MIT | github.com/tree-sitter-grammars/tree-sitter-kotlin |
| `queries/json/highlights.scm` | — | MIT (via tree-sitter-json) | `queries/highlights.scm` of that crate |
| `queries/markdown/highlights.scm` | — | MIT crate, query text from nvim-treesitter (Apache-2.0) | `tree-sitter-markdown/queries/highlights.scm` |
| `queries/markdown_inline/highlights.scm` | — | MIT crate, query text from nvim-treesitter (Apache-2.0) | `tree-sitter-markdown-inline/queries/highlights.scm` |
| `queries/python/highlights.scm` | — | MIT (via tree-sitter-python) | `queries/highlights.scm` of that crate |
| `queries/rust/highlights.scm` | — | MIT (via tree-sitter-rust) | `queries/highlights.scm` of that crate, two documented deviations |
| `queries/kotlin/highlights.scm` | — | MIT OR Apache-2.0 (Rcode) | **authored for Rcode** against tree-sitter-kotlin-ng 1.1.0 |

Exact resolved versions are pinned in `core/Cargo.lock`; the full license text
inventory lives in [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md).
Grammar C sources are compiled by `cc`, so `cargo-ndk` produces the Android
objects without node or the tree-sitter CLI.

The queries are vendored and embedded with `include_str!`. They are bound to
grammar node names, so a grammar upgrade is an explicit diff of these files
followed by re-running the capture audit test.

### Kotlin: no upstream query exists

`tree-sitter-kotlin-ng` 1.1.0 ships **no** `queries/` directory, and the
generated node names differ from the older fwcd grammar (`identifier` instead
of `simple_identifier`, no `navigation_suffix`), so the nvim-treesitter and
Helix Kotlin queries — the Q-T18-2 fallback — do not compile against it. The
query in `queries/kotlin/` is therefore written for this repository, covering
keywords (including modifiers), comments/KDoc, strings with interpolation,
numbers, types, functions, parameters, member access/calls, annotations,
labels, operators and punctuation. It is the smallest reliable set: anything
the grammar cannot express is left unpainted instead of guessed.

### Local deviations

**JSON** — `(pair key: …)` is moved *after* `(string)`. `tree-sitter-highlight`
keeps the last capture that matches a node, and a JSON key is itself a
`string` node; with the upstream order every key would be painted as a plain
string.

**Rust** — two deviations from `tree-sitter-rust` 0.24.2:

1. `(identifier) @variable` is added at the top: upstream leaves ordinary
   locals (`let greeting = …`) unpainted, which makes the Rust snapshot look
   half-empty next to Kotlin/Python.
2. `integer_literal` / `float_literal` are `@number` instead of
   `@constant.builtin`: upstream collapses numeric literals into `Constant`.

**Kotlin** — `#lua-match?` is not used anywhere (Neovim-only predicate);
the authored query only uses `#match?`, `#eq?` and `#any-of?`, which
tree-sitter-highlight evaluates natively.

## Markdown: block + inline

`tree-sitter-md` has two grammars. `-` is parsed once with the block grammar for
structural spans (heading text, fence delimiters, list/quote markers, link
labels and destinations in definitions). The same block tree supplies the
`inline` / `pipe_table_cell` node ranges, which are then highlighted one by one
with the inline grammar.

Consequences:

- Fenced code content is never re-read as Markdown, so `*a*` inside a fence
  stays verbatim (Q-T17-3, no injections in M1). It is still painted as
  `MarkupCode` because the enclosing `fenced_code_block` is `@text.literal`.
- Block spans win where they overlap inline spans (a heading's text is
  `MarkupHeading` even if it contains emphasis) — `merge` cuts inline spans
  against block spans, keeping the sorted/non-overlapping invariant.
- Inline content is parsed in slices, which is what the block tree offers; a
  whole-document inline parse is slower and would paint code fences.

Incremental Markdown (T-0019) caches one `InlineBlock { start_byte, end_byte,
spans }` per `inline`/`pipe_table_cell` node. On an edit, blocks before/after it
shift with the byte delta, blocks that overlap the dirty set (or whose range no
longer exists) are re-parsed from the new block tree, and the rest are reused.
Only the block layer's captures and the inline blocks that intersect the dirty
set are re-queried, then the same `merge` rule combines them. This is why an
incremental Markdown edit no longer re-parses the whole inline layer, which used
to dominate the 4 KiB Markdown cost.

## Capture audit (V13 / V6)

Every capture name used by a vendored query has an explicit row in
`src/capture.rs` (`MAPPED` or `NOT_HIGHLIGHTED`). `every_query_capture_is_audited`
fails if a query starts using a name that is not listed. `Other` is the
documented fallback for future captures, not a substitute for this table.
Nothing in the five queries currently falls through to `Other`; the only
unmapped captures are the private `@_helper`-style names, which are listed in
`NOT_HIGHLIGHTED`.

| Capture | Category | Notes |
|---|---|---|
| `string.special.key` | `Property` | JSON object keys (`pair` key field). |
| `string` | `String` | JSON/string literals. |
| `escape` | `String` | Escape sequences (M1 has no separate escape category). |
| `number` | `Number` | |
| `number.float` | `Number` | Kotlin floats; no separate float category. |
| `constant.builtin` | `Constant` | `true`/`false`/`null`, Rust booleans. |
| `constant` | `Constant` | Upper-case by convention (Python/Rust/Kotlin). |
| `boolean` | `Constant` | Kotlin `@boolean` if a grammar upgrade adds it. |
| `comment` | `Comment` | |
| `comment.documentation` | `Comment` | KDoc/`///` doc comments; M1 has no doc category. |
| `text.title` | `MarkupHeading` | ATX heading text, setext paragraph. |
| `text.literal` | `MarkupCode` | Inline code span, link title, indented/fenced code block. |
| `text.uri` | `MarkupLink` | Link destinations and autolinks. |
| `text.reference` | `MarkupLink` | Link labels and link text. |
| `punctuation.special` | `Punctuation` | Heading/list/quote markers, Kotlin interpolation braces and `?`. |
| `punctuation.delimiter` | `Punctuation` | Fence/emphasis/code delimiters, `:`/`;`/`.`/`,`/`::`. |
| `punctuation.bracket` | `Punctuation` | `()[]{}`, Rust generic angle brackets. |
| `string.escape` | `String` | Backslash escapes, hard line breaks. |
| `string.regexp` | `String` | Kotlin regex literals (authored query). |
| `character` | `String` | Char literals; M1 has no `Character` category. |
| `character.special` | `Punctuation` | Kotlin wildcard import `*`. |
| `text.emphasis` | `MarkupEmphasis` | Italic. |
| `text.strong` | `MarkupEmphasis` | Bold; M1 merges bold and italic (ADR-0004 §3). |
| `keyword` | `Keyword` | |
| `keyword.*` | `Keyword` | `conditional`, `coroutine`, `directive`, `exception`, `function`, `import`, `modifier`, `repeat`, `return`, `type` collapse onto `Keyword`. |
| `function` | `Function` | |
| `function.*` | `Function` | `builtin`, `call`, `macro`, `method` collapse onto `Function`. |
| `type` | `Type` | |
| `type.builtin`, `type.definition` | `Type` | Collapsed onto `Type`. |
| `constructor` | `Type` | Constructors name a type. |
| `module` | `Type` | Kotlin package segments; M1 has no namespace category. |
| `label` | `Type` | Rust lifetimes and Kotlin labels; painted like types. |
| `variable` | `Variable` | |
| `variable.parameter` | `Variable` | |
| `variable.builtin` | `Variable` | `self`, `this`, `super`, `it`, `field`. |
| `variable.member` | `Property` | Kotlin class parameters and member access. |
| `property` | `Property` | JSON keys, Python attributes, Rust fields. |
| `operator` | `Operator` | |
| `attribute` | `Attribute` | Kotlin annotations, Rust `#[…]`. |
| `none` | — | Not painted: upstream "leave this node alone". |
| `spell` | — | Neovim-only spell-check marker (Kotlin query). |
| `embedded` | — | Neovim-only embedded-language marker; M1 has no injections. |
| `_class`, `_function`, `_import` | — | Private predicate helpers of the Kotlin query. |

Known granularity losses (visible in the snapshots, per ADR-0004 §3): bold and
italic share `MarkupEmphasis`; list/quote/fence markers share `Punctuation`;
JSON escapes share `String`; `keyword.*`/`function.*`/`type.*` sub-kinds share
their base category; Rust `#[derive(…)]` leaves the `#`/brackets/whitespace
between attributes painted as `Attribute`.

## Tests and benchmarks

```bash
cd core
cargo test -p rcode-syntax          # unit + 11 insta snapshots + property tests + session tests
cargo bench -p rcode-syntax         # full 10 MB JSON/Markdown, 1 MiB and 4 KiB × 5 languages, plus incremental edit
cargo insta test -p rcode-syntax --review   # review snapshot changes (cargo-insta is not installed on the dev machine; cargo test verifies the snapshots)
```

Snapshots live in `tests/snapshots/`, fixtures in `tests/fixtures/`. Property
failure seeds go to `core/tests/regressions/prop_syntax.txt` and
`core/tests/regressions/prop_syntax_session.txt`, and are committed.

Line coverage (A11, `>= 80%`) is measured for the whole workspace by
`./scripts/coverage.sh`; see `.agents/conventions.md` §4.

T-0019 adds these test groups (`cargo test -p rcode-syntax` runs them all):

| Test | What it proves |
|---|---|
| `engine::tests::oracle_*` | The `QueryCursor` walk and `tree-sitter-highlight` return byte-identical spans (fixed texts + 300 generated texts × 5 languages). |
| `session::tests::*_incremental_matches_full` | 500 random edit sequences per language × 1–8 edits: spans equal a full highlight, the incremental tree equals a fresh parse, the span contract holds. |
| `session::tests::*_fixture_incremental_matches_full` | 300 edit sequences per language on the multi-line snapshot fixtures (multi-line strings, block comments, Python blocks, Markdown fences). |
| `tests/session.rs` | Public-API workflow on valid 4 KiB documents: one-byte edit re-queries < ¼ of the text, reuses spans, leaves the rest byte-identical; consecutive edits coalesce; `edit` validation; Markdown fences; `reset`. |
| `tests/*_snapshots.rs` | The 11 pre-T-0019 snapshots are unchanged byte for byte (the new path reproduces `tree-sitter-highlight`). |

### Measured on 2026-12-02 (WIKO GAR-AN60, aarch64, 8 cores, Termux)

`cargo bench -p rcode-syntax`, release profile, mean of 10 samples. The full
numbers were re-measured after T-0019 moved the full path off
`tree-sitter-highlight`; the incremental numbers are the new
`rcode-syntax/incremental_edit` group (one-character edit + `highlight`).

| Case | Full | Incremental edit | Speed-up |
|---|---|---|---|
| `json_10mb` | 4.38 s | — | — |
| `markdown_10mb` | 23.66 s | — | — |
| `json_1mb` | 433 ms | 26.3 ms | 16× |
| `markdown_1mb` | 2.34 s | 308 ms | 7.6× |
| `kotlin_1mb` | 616 ms | 28.5 ms | 21× |
| `python_1mb` | 588 ms | 28.5 ms | 21× |
| `rust_1mb` | 651 ms | 54.6 ms | 12× |
| `json_4kb` | 1.60 ms | 88 µs | 18× |
| `markdown_4kb` | 9.65 ms | 318 µs | 30× |
| `kotlin_4kb` | 2.53 ms | 71.5 µs | 35× |
| `python_4kb` | 2.22 ms | 72.0 µs | 31× |
| `rust_4kb` | 2.53 ms | 126 µs | 20× |

Reading of the numbers:

- The full path got slightly faster than T-0018 for the code languages (2–4%)
  and clearly faster for Markdown (≈21%: 9.65 ms instead of 11.89 ms at 4 KiB,
  23.7 s instead of 30.1 s at 10 MB) because the engine now walks the query
  directly instead of going through `HighlightConfiguration`'s prefix matching.
- A one-character edit is 12–35× cheaper than a full highlight at 4 KiB and
  1 MiB. The 1 MiB Markdown edit (7.6×, still < ⅕ of the full cost) is the
  worst case: a list item's dirty line expands to the surrounding section and
  its inline block is re-parsed, but the block-grammar query for the rest of
  the document is reused.
- A document with a syntax error falls back to the full path (see above), so
  these numbers describe the valid-document case.

All full-path languages scale linearly. Even code grammars are 1.5–1.8 MiB/s,
i.e. 4 KiB of text costs ≈2.2–2.6 ms (inside the 4 ms synchronous budget) but
1 MiB costs 0.6–0.7 s and 10 MB Markdown 23.7 s — far outside it. T-0020 must
therefore still highlight the viewport (plus prefetch) rather than the whole
document per frame; the session is what makes that reuse possible.

### Android cross-compilation and object sizes (V9)

```bash
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax
```

Both succeed. Release object sizes for the APK-increment estimate (unchanged
from T-0018: T-0019 adds no grammar and removes `tree-sitter-highlight` from the
runtime path):

| Object | Size |
|---|---|
| `tree-sitter` core `lib.o` | 381 KB (shared by all languages) |
| `tree-sitter-json` `parser.o` | 12.5 KB |
| `tree-sitter-md` block `parser.o` + `scanner.o` | 404 KB + 28.5 KB |
| `tree-sitter-md` inline `parser.o` + `scanner.o` | 409 KB + 4.4 KB |
| `tree-sitter-python` `parser.o` + `scanner.o` | 457 KB + 6.3 KB |
| `tree-sitter-rust` `parser.o` + `scanner.o` | 1.12 MB + 6.2 KB |
| `tree-sitter-kotlin-ng` `parser.o` + `scanner.o` | 3.34 MB + 10 KB |

T-0018 adds ≈4.92 MiB of grammar objects (Kotlin 3.34 MiB, Rust 1.12 MiB,
Python 0.46 MiB). This is far above the 1.5 MB figure Q-T18-6 originally
budgeted; on 2026-12-02 the human **accepted** the real size and the limit was
retired (ADR-0004, consequences). The five languages together are ≈5.8 MiB.
T-0019 does not change them (re-measured: 381,072 B core, 12,552 B JSON,
404,032 + 409,152 B Markdown, 468,088 B Python, 1,172,992 B Rust,
3,498,576 B Kotlin). `tree-sitter-highlight` is now a dev-dependency, so its
Rust code is no longer linked into `librcode_syntax.rlib` (489 KiB for
arm64-v8a release) — which is not yet an APK input (T-0020 wire-up).

Where the size comes from: the object is almost entirely `.rodata` parse
tables, not code. A tree-sitter parser stores one action row per LALR state;
states that do not fit the compressed "small table" form are emitted as
`LARGE_STATE_COUNT × SYMBOL_COUNT` two-byte entries. The Kotlin grammar has
11,432 states (Rust 3,825, Python 2,786) and 4,175 large states
(4,175 × 289 × 2 = 2,413,150 B, exactly the measured `ts_parse_table`), because
it deliberately tolerates ambiguity: reserved words usable as identifiers,
arbitrary modifier/annotation combinations and a 15-level expression
precedence ladder. The older fwcd grammar would have been *larger* still
(10,155 states / 4,529 large states). Stripping or `-Os` cannot shrink this
data; compression only happens in the APK container, and native libraries are
stored uncompressed (`useLegacyPackaging = false`), so the APK grows by roughly
the object size (≈15 MB → ≈20 MB once T-0020 wires it in). The real `.so`
delta is measured in T-0020; `rcode-syntax` is not in `jniLibs` yet.
