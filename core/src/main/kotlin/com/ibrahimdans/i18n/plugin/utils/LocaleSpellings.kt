package com.ibrahimdans.i18n.plugin.utils

/**
 * Locales a project spells two ways at once: `zh_CN` next to `zh-CN`, `pt-br` next to `pt-BR`.
 *
 * The table, the stats and the checks group translation files by their locale label as written,
 * so each spelling is a locale of its own there, and every key one holds is reported missing
 * from the other. Usually the leftover of a migration from one naming to the other.
 */
object LocaleSpellings {

    /**
     * The groups of [labels] naming the same locale, case and `-`/`_` aside, each sorted and holding
     * at least two spellings, sorted by their first one. A language and one of its regions
     * (`zh` and `zh-CN`) are two locales, not two spellings.
     */
    fun variants(labels: Collection<String>): List<List<String>> =
        labels.toSet()
            .groupBy { it.trim().lowercase().replace('_', '-') }
            .values
            .filter { it.size > 1 }
            .map { it.sorted() }
            .sortedBy { it.first() }
}
