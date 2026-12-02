; Kotlin highlights, **authored for Rcode** against the node types of
; tree-sitter-kotlin-ng 1.1.0 (MIT licensed, see THIRD_PARTY_NOTICES.md).
; Not vendored: the grammar crate ships no `queries/` directory, and the
; nvim-treesitter/Helix queries that exist target the older fwcd grammar
; (`simple_identifier`, `navigation_suffix`, …), so they do not compile here
; (Q-T18-2 fallback does not apply; recorded in T-0018's handoff).
; Do not edit by hand without re-running the capture audit (ADR-0004 §8).
;
; Capture order matters: tree-sitter-highlight keeps the **last** capture that
; matches a node, so the general `@variable` rule comes first and the more
; specific rules follow it.

; --- Comments -------------------------------------------------------------

(line_comment) @comment
(block_comment) @comment

; KDoc `/** … */`; plain `/* … */` stays `Comment`.
((block_comment) @comment.documentation
  (#match? @comment.documentation "^/\\*\\*"))

; --- Literals -------------------------------------------------------------

(string_literal) @string
(multiline_string_literal) @string
(character_literal) @string
(escape_sequence) @string.escape

(number_literal) @number
(float_literal) @number.float

; `"$name"` / `"${expression}"` markers. The interpolated expression itself is
; highlighted by the regular rules applied to its own nodes.
(interpolation "$" @punctuation.special)
(interpolation "${" @punctuation.special)
(interpolation "}" @punctuation.special)
(interpolation (identifier) @variable)

; --- Identifiers ----------------------------------------------------------

(identifier) @variable

; Kotlin has no boolean/null literal node: `true`, `false` and `null` are
; ordinary identifiers.
((identifier) @constant.builtin
  (#any-of? @constant.builtin "true" "false" "null"))

; SCREAMING_CASE identifiers are constants by convention.
((identifier) @constant
  (#match? @constant "^[A-Z][A-Z0-9_]*$"))

; --- Types ----------------------------------------------------------------

(user_type (identifier) @type)
(class_declaration name: (identifier) @type)
(object_declaration name: (identifier) @type)
(type_alias type: (identifier) @type)
(type_parameter (identifier) @type)

; --- Functions ------------------------------------------------------------

(function_declaration name: (identifier) @function)
(getter "get" @function.builtin)
(setter "set" @function.builtin)

; --- Parameters -----------------------------------------------------------

(parameter (identifier) @variable.parameter)
(class_parameter (identifier) @variable.parameter)
(lambda_literal (lambda_parameters (variable_declaration (identifier) @variable.parameter)))

; --- Members, calls and references ---------------------------------------

; The last child of a navigation expression is the accessed member.
(navigation_expression (identifier) @property .)

(call_expression (identifier) @function.call)
(call_expression (navigation_expression (identifier) @function.method .))
(callable_reference (identifier) @function.call)

; --- Annotations ----------------------------------------------------------

(annotation "@" @attribute)
(annotation (user_type (identifier) @attribute))
(annotation (constructor_invocation (user_type (identifier) @attribute)))

(file_annotation "@" @attribute)
(file_annotation "file" @attribute)
(file_annotation (user_type (identifier) @attribute))
(file_annotation (constructor_invocation (user_type (identifier) @attribute)))

; --- Labels ---------------------------------------------------------------

(label) @label

; --- Keywords -------------------------------------------------------------

[
  "as"
  "as?"
  "by"
  "catch"
  "class"
  "companion"
  "do"
  "else"
  "finally"
  "for"
  "fun"
  "if"
  "import"
  "in"
  "interface"
  "is"
  "object"
  "package"
  "return"
  "return@"
  "throw"
  "try"
  "typealias"
  "val"
  "var"
  "when"
  "where"
  "while"
] @keyword

[
  "abstract"
  "actual"
  "annotation"
  "const"
  "constructor"
  "crossinline"
  "data"
  "enum"
  "expect"
  "external"
  "final"
  "infix"
  "init"
  "inline"
  "inner"
  "internal"
  "lateinit"
  "noinline"
  "open"
  "operator"
  "out"
  "override"
  "private"
  "protected"
  "public"
  "sealed"
  "suspend"
  "tailrec"
  "vararg"
  "value"
] @keyword.modifier

; --- Operators ------------------------------------------------------------

[
  "!"
  "!="
  "!=="
  "!in"
  "!is"
  "%"
  "%="
  "&"
  "&&"
  "*"
  "*="
  "+"
  "++"
  "+="
  "-"
  "--"
  "-="
  "->"
  ".."
  "..<"
  "/"
  "/="
  "<"
  "<="
  "="
  "=="
  "==="
  ">"
  ">="
  "?"
  "||"
] @operator

; --- Punctuation ----------------------------------------------------------

[
  "("
  ")"
  "["
  "]"
  "{"
  "}"
] @punctuation.bracket

[
  "."
  ","
  ";"
  ":"
  "::"
  "?."
  "?:"
] @punctuation.delimiter

; `String?` — the nullable marker is punctuation, not an operator.
(nullable_type "?" @punctuation.special)
