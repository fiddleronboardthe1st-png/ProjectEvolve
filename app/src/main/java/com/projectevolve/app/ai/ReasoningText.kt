package com.projectevolve.app.ai

/**
 * What a person should see of a model reply that may contain a hidden reasoning block (`<think> ... </think>`).
 *
 * New replies are already cleaned while they stream (see `ReasoningGate` in `evolve_text.h`). This is the same rule set
 * applied to text that is already stored, so replies saved by v0.3.0 (which kept the raw markers) are not shown or sent
 * back to the model with their reasoning. Nothing in the database is rewritten; this only decides what is displayed.
 *
 * Rules, identical to the native gate:
 *  - text between `<think>` and `</think>` is not shown;
 *  - a block that is never closed hides the rest of the text, and nothing is invented in its place;
 *  - a lone `</think>` is dropped as a marker (text before it is kept);
 *  - whitespace is skipped only until the first visible character.
 */
object ReasoningText {
    private const val OPEN = "<think>"
    private const val CLOSE = "</think>"

    fun visible(text: String): String {
        if (text.indexOf('<') < 0) return skipLeadingWhitespace(text)
        val out = StringBuilder()
        var skipWs = true
        fun emit(s: String) {
            var from = 0
            if (skipWs) {
                while (from < s.length && isBlankChar(s[from])) from++
                if (from < s.length) skipWs = false
            }
            out.append(s, from, s.length)
        }
        var inReasoning = false
        var i = 0
        while (i < text.length) {
            if (inReasoning) {
                val c = text.indexOf(CLOSE, i)
                if (c < 0) break  // never closed: the rest is hidden
                i = c + CLOSE.length
                inReasoning = false
            } else {
                val o = text.indexOf(OPEN, i)
                val c = text.indexOf(CLOSE, i)
                val p = when {
                    o < 0 -> c
                    c < 0 -> o
                    else -> minOf(o, c)
                }
                if (p < 0) {
                    emit(text.substring(i))
                    break
                }
                emit(text.substring(i, p))
                if (p == o) {
                    inReasoning = true
                    i = p + OPEN.length
                } else {
                    i = p + CLOSE.length  // stray closing marker
                }
            }
        }
        return out.toString()
    }

    /** True when [text] has content but none of it is meant to be shown (only hidden reasoning). */
    fun isOnlyHiddenReasoning(text: String): Boolean = text.isNotBlank() && visible(text).isBlank()

    private fun isBlankChar(c: Char) = c == ' ' || c == '\n' || c == '\r' || c == '\t'

    private fun skipLeadingWhitespace(s: String): String {
        var from = 0
        while (from < s.length && isBlankChar(s[from])) from++
        return if (from == 0) s else s.substring(from)
    }
}
