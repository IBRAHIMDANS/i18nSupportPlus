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
