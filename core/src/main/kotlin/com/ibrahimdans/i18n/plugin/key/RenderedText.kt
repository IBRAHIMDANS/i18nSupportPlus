package com.ibrahimdans.i18n.plugin.key

import com.ibrahimdans.i18n.plugin.utils.MessagePlaceholders

/**
 * A [text] read on a screen, its variables filled in: `Hello Mary` is what `Hello {{name}}` shows.
 *
 * The whole text is compared with the whole value, case ignored, each variable standing for at least one
 * character. A plural or a `select` of ICU is not read: its branches are not a text on their own.
 */
class RenderedText(text: String) {

    private val text = text.trim()

    /** Whether [value] holds variables and shows [text] once they are filled in. */
    fun isShownBy(value: String): Boolean {
        if (text.isEmpty() || value.none { it in VARIABLE_MARKS }) return false
        val fixed = fixedParts(value.trim())
        return fixed.size > 1 && saysSomething(fixed) && fits(fixed)
    }

    /** What [value] writes around its variables: one part more than it has variables, some of them empty. */
    private fun fixedParts(value: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        for (range in MessagePlaceholders.protectedRanges(value)) {
            parts += value.substring(start, range.first)
            start = range.last + 1
        }
        return parts + value.substring(start)
    }

    /**
     * Whether [fixed] is enough to recognise a value by: `{{name}}` or `{{a}} - {{b}}` would show any text,
     * and `{{count}}s` any word ending with an s. One ideograph is a word already.
     */
    private fun saysSomething(fixed: List<String>): Boolean {
        val written = fixed.sumOf { part -> part.count(Char::isLetterOrDigit) }
        return written >= MIN_WRITTEN || fixed.any { part -> part.any { Character.isIdeographic(it.code) } }
    }

    /**
     * Whether [text] holds [fixed] in order, from its first character to its last, with something between
     * two parts. Taking each part where it first comes leaves the most room for the next ones, so one pass
     * is enough: no pattern that could backtrack on a long value.
     */
    private fun fits(fixed: List<String>): Boolean {
        if (!text.startsWith(fixed.first(), ignoreCase = true)) return false
        var end = fixed.first().length
        for (part in fixed.subList(1, fixed.size - 1)) {
            val at = text.indexOf(part, end + 1, ignoreCase = true)
            if (at <= end) return false
            end = at + part.length
        }
        return text.length - fixed.last().length > end && text.endsWith(fixed.last(), ignoreCase = true)
    }

    private companion object {
        /** What every variable [MessagePlaceholders] reads starts with. */
        const val VARIABLE_MARKS = "{%:"
        const val MIN_WRITTEN = 2
    }
}
