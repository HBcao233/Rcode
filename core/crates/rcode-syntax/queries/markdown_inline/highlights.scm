; Vendored from tree-sitter-grammars/tree-sitter-markdown,
; package tree-sitter-md 0.5.4,
; tree-sitter-markdown-inline/queries/highlights.scm
; (MIT crate; query text originally from nvim-treesitter, Apache-2.0;
; see THIRD_PARTY_NOTICES.md).
; Do not edit by hand: re-vendor when the grammar version changes and re-run
; the capture audit (ADR-0004 §2, §8).

; From nvim-treesitter/nvim-treesitter
[
  (code_span)
  (link_title)
] @text.literal

[
  (emphasis_delimiter)
  (code_span_delimiter)
] @punctuation.delimiter

(emphasis) @text.emphasis

(strong_emphasis) @text.strong

[
  (link_destination)
  (uri_autolink)
] @text.uri

[
  (link_label)
  (link_text)
  (image_description)
] @text.reference

[
  (backslash_escape)
  (hard_line_break)
] @string.escape

(image
  [
    "!"
    "["
    "]"
    "("
    ")"
  ] @punctuation.delimiter)

(inline_link
  [
    "["
    "]"
    "("
    ")"
  ] @punctuation.delimiter)

(shortcut_link
  [
    "["
    "]"
  ] @punctuation.delimiter)

; NOTE: extension not enabled by default
; (wiki_link ["[" "|" "]"] @punctuation.delimiter)
