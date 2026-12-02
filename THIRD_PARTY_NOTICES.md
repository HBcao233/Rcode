# Third-party notices

Rcode's own code is MIT OR Apache-2.0. This file lists third-party components
that are compiled into, or vendored by, the repository. It currently covers the
syntax-highlighting stack introduced by T-0017 (ADR-0004); the rest of the
dependency set is pinned in `core/Cargo.lock` and `gradle/libs.versions.toml`.

License texts are not bundled into the APK; this inventory is the attribution
record required by `conventions.md` §6.

## Rust crates

| Crate | Version | License | Source |
|---|---|---|---|
| `tree-sitter` | 0.27.2 | MIT | https://github.com/tree-sitter/tree-sitter |
| `tree-sitter-highlight` | 0.27.2 | MIT | https://github.com/tree-sitter/tree-sitter |
| `tree-sitter-json` | 0.24.8 | MIT | https://github.com/tree-sitter/tree-sitter-json |
| `tree-sitter-md` | 0.5.4 | MIT | https://github.com/tree-sitter-grammars/tree-sitter-markdown |
| `tree-sitter-python` | 0.25.0 | MIT | https://github.com/tree-sitter/tree-sitter-python |
| `tree-sitter-rust` | 0.24.2 | MIT | https://github.com/tree-sitter/tree-sitter-rust |
| `tree-sitter-kotlin-ng` | 1.1.0 | MIT | https://github.com/tree-sitter-grammars/tree-sitter-kotlin |
| `tree-sitter-language` | 0.1.9 | MIT | https://github.com/tree-sitter/tree-sitter |
| `streaming-iterator` | 0.1.9 | MIT OR Apache-2.0 | https://github.com/smarnach/streaming-iterator |

Development-only:

| Crate | Version | License | Source |
|---|---|---|---|
| `insta` | 1.49.0 | Apache-2.0 | https://github.com/mitsuhiko/insta |
| `criterion` | 0.7.0 | Apache-2.0 OR MIT | https://github.com/bheisler/criterion.rs |
| `proptest` | 1.12.0 | MIT OR Apache-2.0 | https://github.com/proptest-rs/proptest |

## Vendored grammar queries

`core/crates/rcode-syntax/queries/` contains highlight queries copied verbatim
(apart from a provenance header and the documented pattern order change in the
JSON file) from the grammar crates above:

| File | Copied from | License |
|---|---|---|
| `queries/json/highlights.scm` | `tree-sitter-json` 0.24.8, `queries/highlights.scm` | MIT |
| `queries/markdown/highlights.scm` | `tree-sitter-md` 0.5.4, `tree-sitter-markdown/queries/highlights.scm` | MIT (crate); query text originates from nvim-treesitter, Apache-2.0 |
| `queries/markdown_inline/highlights.scm` | `tree-sitter-md` 0.5.4, `tree-sitter-markdown-inline/queries/highlights.scm` | MIT (crate); query text originates from nvim-treesitter, Apache-2.0 |
| `queries/python/highlights.scm` | `tree-sitter-python` 0.25.0, `queries/highlights.scm` | MIT |
| `queries/rust/highlights.scm` | `tree-sitter-rust` 0.24.2, `queries/highlights.scm` (two documented deviations) | MIT |
| `queries/kotlin/highlights.scm` | Authored for Rcode against `tree-sitter-kotlin-ng` 1.1.0 node types | MIT OR Apache-2.0 (Rcode) |

The Kotlin grammar crate ships no queries, and the existing nvim-treesitter /
Helix Kotlin queries target the older fwcd grammar node names
(`simple_identifier`), so they are not vendored. `queries/kotlin/highlights.scm`
is Rcode's own file, not third-party text; the grammar it targets is MIT.

The Rust query deviates from upstream in two documented places (`(identifier)
@variable` added; numeric literals captured as `@number` instead of
`@constant.builtin`); the JSON query moves the key pattern after `(string)`.
These are listed in `core/crates/rcode-syntax/README.md` under "Local
deviations".

The Markdown query files carry the upstream comment
`; From nvim-treesitter/nvim-treesitter`
(https://github.com/nvim-treesitter/nvim-treesitter, Apache-2.0), which is why
both the MIT crate license and the Apache-2.0 origin are recorded here.

## Compiled C sources

The grammar crates build pre-generated `parser.c` / `scanner.c` files with `cc`;
those files are part of the crates above and inherit their licenses. No
Node.js, tree-sitter CLI or generated binding is required at build time.
