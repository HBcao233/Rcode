; Vendored from tree-sitter/tree-sitter-json 0.24.8,
; queries/highlights.scm (MIT licensed, see THIRD_PARTY_NOTICES.md).
; Do not edit by hand: re-vendor when the grammar version changes and re-run
; the capture audit (ADR-0004 §2, §8).

; Local deviation from upstream order: tree-sitter-highlight keeps the last
; capture that matches a node, and a JSON key *is* a `string` node. Upstream
; lists the key pattern first, so keys would be painted as plain strings; the
; key pattern is moved after `(string)` to make the more specific capture win.
(string) @string

(pair
  key: (_) @string.special.key)

(number) @number

[
  (null)
  (true)
  (false)
] @constant.builtin

(escape_sequence) @escape

(comment) @comment
