package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.utils.CoreMessages

/**
 * The translation changes as Markdown, for the description of a pull request: what each locale gained,
 * changed, lost and still misses, then the keys with their old and new values.
 */
object TranslationChangesMarkdown {

    /** Rows of each detail table: past it a review reads the diff, and GitHub refuses a very long description. */
    const val MAX_ROWS = 100

    /** A paragraph in a cell makes the table unreadable: a longer value is cut. */
    private const val MAX_VALUE = 200

    /** [changes] and the keys [lagging] behind [referenceLocale], each key spelled by [keyOf] from its namespace and path. */
    fun of(
        changes: List<TranslationChange>, lagging: List<LaggingLocale>, referenceLocale: String?,
        maxRows: Int = MAX_ROWS, keyOf: (String, List<String>) -> String,
    ): String {
        if (changes.isEmpty() && lagging.isEmpty()) return message("changes.markdown.none") + "\n"
        val sections = mutableListOf("## ${message("changes.markdown.title")}", summary(changes, lagging))
        if (changes.isNotEmpty()) {
            sections += table(
                listOf("key", "locale", "change", "before", "after").map { message("changes.markdown.$it") }, changes, maxRows,
            ) { listOf(code(keyOf(it.namespace, it.path)), it.locale, message(KINDS.getValue(it.kind)), value(it.before), value(it.after)) }
        }
        if (lagging.isNotEmpty()) {
            sections += "### " + message("changes.markdown.lagging", referenceLocale.orEmpty())
            sections += table(listOf("key", "locale").map { message("changes.markdown.$it") }, lagging, maxRows) {
                listOf(code(keyOf(it.namespace, it.path)), it.locale)
            }
        }
        return sections.joinToString("\n\n", postfix = "\n")
    }

    private fun summary(changes: List<TranslationChange>, lagging: List<LaggingLocale>): String {
        val locales = (changes.map { it.locale } + lagging.map { it.locale }).distinct().sorted()
        fun count(locale: String, kind: TranslationChange.Kind) = changes.count { it.locale == locale && it.kind == kind }.toString()
        val header = listOf("locale", "added", "modified", "removed", "notUpdated").map { message("changes.markdown.$it") }
        return table(header, locales, locales.size) { locale ->
            listOf(
                locale, count(locale, TranslationChange.Kind.ADDED), count(locale, TranslationChange.Kind.MODIFIED),
                count(locale, TranslationChange.Kind.REMOVED), lagging.count { it.locale == locale }.toString(),
            )
        }
    }

    /** At most [maxRows] of [items] under [header], then how many are left out. */
    private fun <T> table(header: List<String>, items: List<T>, maxRows: Int, cells: (T) -> List<String>): String {
        val rows = listOf(header, header.map { "---" }) + items.take(maxRows).map { cells(it).map(::escaped) }
        val table = rows.joinToString("\n") { it.joinToString(" | ", "| ", " |") }
        val left = items.size - maxRows
        return if (left > 0) "$table\n\n${message("changes.markdown.more", left)}" else table
    }

    private fun value(text: String?): String =
        text.orEmpty().let { if (it.length > MAX_VALUE) it.take(MAX_VALUE).trimEnd() + "…" else it }

    /** A key is code: `user_name` would otherwise lose its underscores. A backtick in it leaves it plain. */
    private fun code(key: String): String = if ('`' in key) key else "`$key`"

    /**
     * Escaped so that a value holding `|`, a tag or a line break stays in its cell as written. Code spans
     * show a backslash as it is, except before `|`, which every table needs escaped.
     */
    private fun escaped(cell: String): String {
        if (cell.length > 1 && cell.startsWith('`') && cell.endsWith('`') && '`' !in cell.substring(1, cell.length - 1)) {
            return cell.replace("|", "\\|").replace(BREAK, " ")
        }
        return cell.replace("&", "&amp;").replace("<", "&lt;").replace(MARKUP) { "\\" + it.value }.replace(BREAK, "<br>")
    }

    private fun message(key: String, vararg params: Any): String = CoreMessages.message(key, *params)

    private val BREAK = Regex("\\R")

    /** What Markdown would read as formatting inside a value; `@name` and `#12` would notify or link on GitHub. */
    private val MARKUP = Regex("""[\\|`*_~\[\]@#]""")

    private val KINDS = mapOf(
        TranslationChange.Kind.ADDED to "changes.markdown.added",
        TranslationChange.Kind.MODIFIED to "changes.markdown.modified",
        TranslationChange.Kind.REMOVED to "changes.markdown.removed",
    )
}
