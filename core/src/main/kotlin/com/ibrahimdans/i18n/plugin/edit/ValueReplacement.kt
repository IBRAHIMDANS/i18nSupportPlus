package com.ibrahimdans.i18n.plugin.edit

import com.ibrahimdans.i18n.plugin.translate.PlaceholderMask

/**
 * *Replace in Translation Values*: a text replaced in the values people read. What the application
 * reads in a value — variables, tags, ICU syntax, as [PlaceholderMask] tells them — is left alone:
 * replacing `name` must not turn `{{name}}` into a variable no code passes. Found whatever its case, a text
 * keeps the capital it starts with: `page` replaced by `feuille` makes `Page 1` `Feuille 1`.
 */
class ValueReplacement(
    private val text: String,
    private val replacement: String,
    private val matchCase: Boolean = false,
    wholeWords: Boolean = false,
) {

    private val pattern: Regex? = text.takeIf { it.isNotEmpty() }?.let {
        val escaped = Regex.escape(it)
        val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        Regex(if (wholeWords) "(?<!$WORD)$escaped(?!$WORD)" else escaped, options)
    }

    /** [value] once replaced, or null when nothing changes — or when nothing would be left of it. */
    fun replaceIn(value: String): String? {
        val regex = pattern ?: return null
        return PlaceholderMask.mapText(value) { shown -> regex.replace(shown) { inCaseOf(it.value) } }
            .takeIf { it != value && it.isNotBlank() }
    }

    /** The replacement, with the capital [found] starts with where the text searched has none. */
    private fun inCaseOf(found: String): String =
        if (!matchCase && found.first().isUpperCase() && !text.first().isUpperCase()) replacement.replaceFirstChar { it.uppercaseChar() }
        else replacement

    private companion object {
        const val WORD = "[\\p{L}\\p{N}_]"
    }
}
