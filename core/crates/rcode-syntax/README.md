# rcode-syntax

Syntax highlighting for Rcode: tree-sitter grammars in, flat UTF-8 byte spans
out. Pure Rust — no UniFFI, no Android APIs, no Kotlin.

T-0017 shipped the framework and JSON/Markdown; T-0018 adds Kotlin, Python and
Rust plus the file-extension → language mapping. Incremental parsing
(`Tree::edit`) is T-0019; the FFI surface and the viewport/prefetch policy are
T-0020. The framework choice and the contract are fixed by
[ADR-0004](../../../.agents/decisions/0004-syntax-highlighting.md).

## Public API

| Item | Purpose |
|---|---|
| `SyntaxEngine::new() -> Result<SyntaxEngine, SyntaxError>` | Compile the grammars and the vendored queries once; intended for start-up. |
| `SyntaxEngine::highlight(Language, &str) -> Result<Vec<Span>, SyntaxError>` | Full parse + highlight of the whole text. |
| `Language::{Json, Kotlin, Markdown, Python, Rust}` | Grammar selector; the caller always passes it explicitly (use `Language::from_path` to derive it from a file name). |
| `Language::from_path(&str) -> Option<Language>` | Pure, case-insensitive extension lookup (see below). |
| `Language::ALL` | Every registered language, in compile order; used by the property tests. |
| `Span { start_byte, end_byte, category }` | One half-open UTF-8 byte range and what to paint it as. |
| `Category` | The frozen 18-value paint vocabulary (ADR-0004 §3); colors stay in Kotlin. |
| `SyntaxError` | Query/language/parse/internal failures, all `thiserror`-described. |

`SyntaxEngine` is immutable, `Send + Sync`, and keeps no state between calls
(asserted by `engine_is_send_and_sync`). Each call allocates its own
`Highlighter`/`Parser`, so T-0020 can call it from `Dispatchers.Default` or from
several threads without a lock.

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

## Grammar and query pinning

| Piece | Version | License | Source |
|---|---|---|---|
| `tree-sitter` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter |
| `tree-sitter-highlight` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter (same version line) |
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
cargo test -p rcode-syntax          # unit + 7 insta snapshots + 5 × 1000-case properties
cargo bench -p rcode-syntax         # 10 MB JSON/Markdown, 1 MB and 4 KiB × 5 languages
cargo insta test -p rcode-syntax --review   # review snapshot changes
```

Snapshots live in `tests/snapshots/`, fixtures in `tests/fixtures/`. Property
failure seeds go to `core/tests/regressions/prop_syntax.txt` and are committed.

### Measured on 2026-12-02 (WIKO GAR-AN60, aarch64, 8 cores, Termux)

`cargo bench -p rcode-syntax`, release profile, mean of 10 samples:

| Case | Time | Throughput |
|---|---|---|
| `json_10mb` | 4.49 s | 2.23 MiB/s |
| `markdown_10mb` | 30.14 s | 332 KiB/s |
| `json_1mb` | 443 ms | 2.26 MiB/s |
| `markdown_1mb` | 2.99 s | 335 KiB/s |
| `kotlin_1mb` | 646 ms | 1.55 MiB/s |
| `python_1mb` | 597 ms | 1.67 MiB/s |
| `rust_1mb` | 676 ms | 1.48 MiB/s |
| `json_4kb` | 1.62 ms | 2.41 MiB/s |
| `markdown_4kb` | 11.89 ms | 336 KiB/s |
| `kotlin_4kb` | 2.50 ms | 1.56 MiB/s |
| `python_4kb` | 2.29 ms | 1.70 MiB/s |
| `rust_4kb` | 2.63 ms | 1.49 MiB/s |

All languages scale linearly. Even code grammars are 1.5–1.7 MiB/s, i.e. 4 KiB
of text costs ≈2.3–2.6 ms (inside the 4 ms synchronous budget) but 1 MiB costs
0.6–0.7 s and 10 MB Markdown 30 s — far outside it. The Markdown *inline* pass
dominates that file (measured during T-0017: 10.2 ms of the 12.0 ms 4 KiB
total). T-0020 must therefore highlight the viewport (plus prefetch) and reuse
parses instead of re-highlighting the whole document per frame.

### Android cross-compilation and object sizes (V9)

```bash
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build -p rcode-syntax
CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax
```

Both succeed. Release object sizes for the APK-increment estimate:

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
