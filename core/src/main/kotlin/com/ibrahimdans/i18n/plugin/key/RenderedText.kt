package com.ibrahimdans.i18n.plugin.key

import com.ibrahimdans.i18n.plugin.utils.IcuMessageRenderer
import com.ibrahimdans.i18n.plugin.utils.MessagePlaceholders

/**
 * A [text] read on a screen, its variables filled in: `Hello Mary` is what `Hello {{name}}` shows, and a part
 * of what `Hello {{name}}, welcome back` does.
 *
 * Case is ignored and each variable stands for at least one character. A `plural` or a `select` of ICU shows
 * one text per branch: `3 items` is found in `{n, plural, one {# item} other {# items}}`.
 */
class RenderedText(text: String) {

    /** How much of a value the text is. */
    enum class Match { WHOLE, PART }

    private val text = text.trim()
    private val letters = written(this.text)

    /** How [value] shows [text] once its variables are filled in; null when it does not, or holds none. */
    fun shownBy(value: String): Match? {
        if (text.isEmpty() || value.none { it in VARIABLE_MARKS }) return null
        val branches = IcuMessageRenderer.variants(value)
        if (branches.isEmpty()) return shownBy(fixedParts(value.trim()))
        return branches.mapNotNull { branch ->
            val shown = branch.trim()
            // A branch may write its count itself: `one {1 item}` holds no variable any more.
            when {
                shown.equals(text, ignoreCase = true) -> Match.WHOLE
                shown.contains(text, ignoreCase = true) -> Match.PART
                else -> shownBy(fixedParts(shown))
            }
        }.minOrNull()
    }

    private fun shownBy(fixed: List<String>): Match? = when {
        fixed.size < 2 -> null
        fixed.sumOf(::written) >= MIN_WRITTEN && fits(fixed) -> Match.WHOLE
        text.length <= MAX_PART && isPartOf(fixed) -> Match.PART
        else -> null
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

    /**
     * Whether [text] is a part of what [fixed] shows, starting at a word of it or inside a variable. Variables
     * would show anything: a third of the letters of [text] must be written in the value itself.
     */
    private fun isPartOf(fixed: List<String>): Boolean {
        val enough = maxOf(MIN_WRITTEN, (letters + 2) / WRITTEN_SHARE)
        return fixed.indices.any { index ->
            val part = fixed[index]
            val insideVariable = index > 0 && writtenFrom(0, fixed, index) >= enough
            insideVariable || index < fixed.lastIndex && part.indices.any { at ->
                startsWord(part, at) && text.startsWith(part.substring(at), ignoreCase = true) &&
                    written(part.substring(at)) + writtenFrom(part.length - at, fixed, index + 1) >= enough
            }
        }
    }

    /**
     * How many letters of [text] the parts of [fixed] from [index] on write, the variable before that part
     * starting at [from]. [text] may end inside a variable or a part; below 0 when it does not fit.
     */
    private fun writtenFrom(from: Int, fixed: List<String>, index: Int): Int {
        var start = from
        var count = 0
        var best = NO_FIT
        for (part in fixed.subList(index, fixed.size)) {
            if (start >= text.length) break
            // Ends inside the variable, or inside the part after it.
            best = maxOf(best, count + written(endingWith(part, start + 1)))
            val at = text.indexOf(part, start + 1, ignoreCase = true)
            if (at <= start) return best
            count += written(part)
            start = at + part.length
            if (start == text.length) return maxOf(best, count)
        }
        return best
    }

    /** The longest start of [part] that [text] ends with, not before [from]; empty when there is none. */
    private fun endingWith(part: String, from: Int): String =
        (minOf(part.length, text.length - from) downTo 1).firstOrNull { text.regionMatches(text.length - it, part, 0, it, ignoreCase = true) }
            ?.let { part.take(it) }.orEmpty()

    private fun startsWord(part: String, at: Int): Boolean =
        part[at].isLetterOrDigit() && (at == 0 || !part[at - 1].isLetterOrDigit() || isIdeograph(part[at]))

    private companion object {
        /** What every variable [MessagePlaceholders] reads starts with. */
        const val VARIABLE_MARKS = "{%:"

        /** `{{name}}` or `{{a}} - {{b}}` would show any text, and `{{count}}s` any word ending with an s. */
        const val MIN_WRITTEN = 2
        const val WRITTEN_SHARE = 3

        /** A longer text is compared whole only: it is a paragraph, not a label read on a screen. */
        const val MAX_PART = 300
        const val NO_FIT = -1_000_000

        /** The letters and digits of [text], an ideograph counting for two: it is a word already. */
        fun written(text: String): Int = text.sumOf { char -> if (isIdeograph(char)) 2 else if (char.isLetterOrDigit()) 1 else 0 }

        fun isIdeograph(char: Char): Boolean = Character.isIdeographic(char.code)
    }
}
