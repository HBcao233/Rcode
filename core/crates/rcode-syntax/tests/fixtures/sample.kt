package com.example.demo

import kotlin.math.max

/**
 * Greeting service (KDoc 文档注释).
 * Covers: `data class`, `val`/`var`, strings, annotation.
 */
@Deprecated("use Greeter 中文")
data class Greeter(val name: String, var count: Int = 0) {

    // line comment with 中文 and 🙂
    fun greet(other: String? = null): String {
        val greeting = "Hello, $name"
        var total = count + 1
        val escaped = "quote \" backslash \\ tab \t 🙂 中文"
        val lucky = 0x1F + 1_000 + 3.5
        val key = "prefix-${other ?: name}"
        when (other) {
            null -> return greeting
            "x" -> println("$greeting and ${other.length}")
            else -> println(greeting.uppercase())
        }
        /* block comment
           spanning lines */
        return escape(greeting, max(total, 1)).plus(key).plus(lucky.toString())
    }

    private fun escape(text: String, n: Int): String = text.repeat(n)
}
