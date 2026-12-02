# rcode-syntax

Syntax highlighting for Rcode: tree-sitter grammars in, flat UTF-8 byte spans
out. Pure Rust — no UniFFI, no Android APIs, no Kotlin.

T-0017 ships JSON and Markdown. Kotlin/Python/Rust grammars and the
file-extension → language mapping are T-0018; incremental parsing (`Tree::edit`)
is T-0019; the FFI surface and the viewport/prefetch policy are T-0020. The
framework choice and the contract are fixed by
[ADR-0004](../../../.agents/decisions/0004-syntax-highlighting.md).

## Public API

| Item | Purpose |
|---|---|
| `SyntaxEngine::new() -> Result<SyntaxEngine, SyntaxError>` | Compile the grammars and the vendored queries once; intended for start-up. |
| `SyntaxEngine::highlight(Language, &str) -> Result<Vec<Span>, SyntaxError>` | Full parse + highlight of the whole text. |
| `Language::{Json, Markdown}` | Grammar selector; the caller always passes it explicitly. |
| `Span { start_byte, end_byte, category }` | One half-open UTF-8 byte range and what to paint it as. |
| `Category` | The frozen 18-value paint vocabulary (ADR-0004 §3); colors stay in Kotlin. |
| `SyntaxError` | Query/language/parse/internal failures, all `thiserror`-described. |

`SyntaxEngine` is immutable, `Send + Sync`, and keeps no state between calls
(asserted by `engine_is_send_and_sync`). Each call allocates its own
`Highlighter`/`Parser`, so T-0020 can call it from `Dispatchers.Default` or from
several threads without a lock.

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
  (`highlight_is_deterministic`, plus the `proptest` suite).
- `u32` offsets are enough because opening is capped at 64 MiB (Q-T12-3); a
  bigger string returns `SyntaxError::TextTooLarge` instead of truncating.

## Grammar and query pinning

| Piece | Version | License | Source |
|---|---|---|---|
| `tree-sitter` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter |
| `tree-sitter-highlight` | 0.27.2 | MIT | github.com/tree-sitter/tree-sitter (same version line) |
| `tree-sitter-json` | 0.24.8 | MIT | github.com/tree-sitter/tree-sitter-json |
| `tree-sitter-md` | 0.5.4 | MIT | github.com/tree-sitter-grammars/tree-sitter-markdown |
| `queries/json/highlights.scm` | — | MIT (via tree-sitter-json) | `queries/highlights.scm` of that crate |
| `queries/markdown/highlights.scm` | — | MIT crate, query text from nvim-treesitter (Apache-2.0) | `tree-sitter-markdown/queries/highlights.scm` |
| `queries/markdown_inline/highlights.scm` | — | MIT crate, query text from nvim-treesitter (Apache-2.0) | `tree-sitter-markdown-inline/queries/highlights.scm` |

Exact resolved versions are pinned in `core/Cargo.lock`; the full license text
inventory lives in [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md).
Grammar C sources are compiled by `cc`, so `cargo-ndk` produces the Android
objects without node or the tree-sitter CLI.

The queries are vendored and embedded with `include_str!`. They are bound to
grammar node names, so a grammar upgrade is an explicit diff of these files
followed by re-running the capture audit test.

**Local deviation:** in `queries/json/highlights.scm` the `(pair key: …)`
pattern is moved *after* `(string)`. `tree-sitter-highlight` keeps the last
capture that matches a node, and a JSON key is itself a `string` node; with the
upstream order every key would be painted as a plain string.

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

## Capture audit (V13)

Every capture name used by a vendored query has an explicit row in
`src/capture.rs` (`MAPPED` or `NOT_HIGHLIGHTED`). `every_query_capture_is_audited`
fails if a query starts using a name that is not listed. `Other` is the
documented fallback for future captures, not a substitute for this table.

| Capture | Category | Notes |
|---|---|---|
| `string.special.key` | `Property` | JSON object keys (`pair` key field). |
| `string` | `String` | JSON strings. |
| `escape` | `String` | JSON escape sequences; M1 has no separate escape category. |
| `number` | `Number` | |
| `constant.builtin` | `Constant` | `true`, `false`, `null`. |
| `comment` | `Comment` | JSONC comments; strict JSON never has any. |
| `text.title` | `MarkupHeading` | ATX heading text, setext paragraph. |
| `text.literal` | `MarkupCode` | Inline code span, link title, indented/fenced code block. |
| `text.uri` | `MarkupLink` | Link destinations and autolinks. |
| `text.reference` | `MarkupLink` | Link labels and link text. |
| `punctuation.special` | `Punctuation` | Heading markers, list markers, rule, quote markers. |
| `punctuation.delimiter` | `Punctuation` | Fence and emphasis/code delimiters, link brackets. |
| `string.escape` | `String` | Backslash escapes, hard line breaks. |
| `text.emphasis` | `MarkupEmphasis` | Italic. |
| `text.strong` | `MarkupEmphasis` | Bold; M1 merges bold and italic (ADR-0004 §3). |
| `none` | — | Not painted: upstream "leave this node alone". The enclosing block decides (`code_fence_content` is inside `fenced_code_block`). |

Known granularity losses (visible in the snapshots, per ADR-0004 §3): bold and
italic share `MarkupEmphasis`; list/quote/fence markers share `Punctuation`;
JSON escapes share `String`.

## Tests and benchmarks

```bash
cd core
cargo test -p rcode-syntax          # unit + insta snapshots + 3 × 1000-case properties
cargo bench -p rcode-syntax         # 10 MB and 4 KiB JSON/Markdown
cargo insta test -p rcode-syntax --review   # review snapshot changes
```

Snapshots live in `tests/snapshots/`, fixtures in `tests/fixtures/`. Property
failure seeds go to `core/tests/regressions/prop_syntax.txt` and are committed.

### Measured on 2026-12-02 (WIKO GAR-AN60, aarch64, 8 cores, Termux)

`cargo bench -p rcode-syntax`, release profile, median of 10 samples:

| Case | Time | Throughput |
|---|---|---|
| `json_10mb` | 4.63 s | 2.16 MiB/s |
| `markdown_10mb` | 30.27 s | 338 KiB/s |
| `json_4kb` | 1.70 ms | 2.32 MiB/s |
| `markdown_4kb` | 12.03 ms | 338 KiB/s |

Both languages scale linearly, but full-document highlighting is far outside the
4 ms synchronous-FFI budget (`skills/rust-core`). Component measurements taken
during the same session: raw block parse is 0.95 ms for 4 KiB JSON and 2.52 ms
for 4 KiB Markdown; the Markdown *inline* grammar alone costs 10.2 ms for the
same 4 KiB. T-0020 must therefore highlight the viewport (plus prefetch) and
reuse parses rather than re-highlight the whole document per frame.

### Android cross-compilation (V8)

`CARGO_NDK_ON_ANDROID=1 cargo ndk -t arm64-v8a -- build --release -p rcode-syntax`
succeeds. Release object sizes for the APK-increment estimate:

| Object | Size |
|---|---|
| `tree-sitter` core `lib.o` | 381 KB (shared by all languages) |
| `tree-sitter-json` `parser.o` | 12.5 KB |
| `tree-sitter-md` block `parser.o` + `scanner.o` | 404 KB + 28.5 KB |
| `tree-sitter-md` inline `parser.o` + `scanner.o` | 409 KB + 4.4 KB |

So JSON adds ≈13 KB and Markdown ≈846 KB of grammar objects; the real `.so`
delta is measured in T-0020 once `rcode-ffi` links this crate. `rcode-syntax` is
not in `jniLibs` yet.
