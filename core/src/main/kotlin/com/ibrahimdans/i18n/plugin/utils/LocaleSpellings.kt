package com.ibrahimdans.i18n.plugin.utils

/**
 * Locales a project spells two ways at once: `zh_CN` next to `zh-CN`, `pt-br` next to `pt-BR`.
 *
 * The table, the stats and the checks group translation files by their locale label as written,
 * so each spelling is a locale of its own there, and every key one holds is reported missing
 * from the other. Usually the leftover of a migration from one naming to the other.
 */
object LocaleSpellings {

    /** The form two spellings of one locale share: trimmed, lower case, `_` read as `-` (`zh_CN` → `zh-cn`). */
    fun normalize(locale: String): String = locale.trim().lowercase().replace('_', '-')

    /** Whether [a] and [b] spell the same locale (`zh_CN` and `zh-CN`); false when either is null. */
    fun same(a: String?, b: String?): Boolean = a != null && b != null && normalize(a) == normalize(b)

    /**
     * The column each of [labels] is shown under: one per locale, whatever its spellings. [labels] holds
     * one entry per file, so the column takes the spelling most files use; on a tie, the first in sorted
     * order (`zh-CN` before `zh_CN`). A label with a single spelling keeps it.
     */
    fun columns(labels: Collection<String>): Map<String, String> =
        labels.groupBy(::normalize).values.flatMap { spellings ->
            val counts = spellings.groupingBy { it }.eachCount()
            val column = counts.keys.sorted().maxBy { counts.getValue(it) }
            counts.keys.map { it to column }
        }.toMap()

    /**
     * The groups of [labels] naming the same locale, case and `-`/`_` aside, each sorted and holding
     * at least two spellings, sorted by their first one. A language and one of its regions
     * (`zh` and `zh-CN`) are two locales, not two spellings.
     */
    fun variants(labels: Collection<String>): List<List<String>> =
        labels.toSet()
            .groupBy(::normalize)
            .values
            .filter { it.size > 1 }
            .map { it.sorted() }
            .sortedBy { it.first() }
}
