package com.ibrahimdans.i18n.plugin.utils

/**
 * Checks if string is quoted
 */
fun String.isQuoted(): Boolean =
    (this.length > 1) && listOf("\"", "'", "`").any {quote -> this.startsWith(quote) && this.endsWith(quote)}

/**
 * Unquotes a string
 */
fun String.unQuote(): String = if (this.isQuoted()) this.substring(1, this.length - 1) else this

/**
 * String ellipsis, on one line: an inlay hint drops a line break, gluing the words around it.
 */
fun String.ellipsis(maxLen:Int): String {
    val line = if ('\n' in this || '\r' in this) lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ") else this
    return if (line.length > maxLen) line.substring(0, maxLen) + "..." else line
}

/** How many characters [displayValue] keeps before cutting a value off. */
const val DISPLAY_VALUE_MAX_LENGTH = 200

/**
 * Normalizes a raw translation value for single-line display — the Table View cells,
 * the completion's type text, Search Everywhere's results:
 * collapses all whitespace runs (including newlines) to one space, trims,
 * and truncates to [maxLength] with an ellipsis. Callers keep the raw value at hand
 * (a tooltip, the lookup strings) for whatever the line cuts off.
 */
fun displayValue(raw: String, maxLength: Int = DISPLAY_VALUE_MAX_LENGTH): String {
    val collapsed = raw.replace(Regex("\\s+"), " ").trim()
    return if (collapsed.length <= maxLength) collapsed else collapsed.take(maxLength) + "…"
}
