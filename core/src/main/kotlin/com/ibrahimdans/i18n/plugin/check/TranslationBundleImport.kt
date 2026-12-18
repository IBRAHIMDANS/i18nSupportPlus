package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportPlan
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching

/** What an export can bring to the project once [TranslationBundleCheck] has read it. */
object TranslationBundleImport {

    /**
     * The values of [bundle] that differ from [project]'s, apart from those [report] names. The reference
     * locale is never written: the project holds the source text. Keys the project lacks and locales it does
     * not have are left out, and named in the plan.
     */
    fun plan(bundle: TranslationBundle, project: Map<String, Map<String, String>>, report: BundleReport): ImportPlan {
        val targets = targetLocales(bundle.locales, project.values.flatMapTo(sortedSetOf()) { it.keys })
        val unsound = report.problems.mapTo(HashSet()) { it.key to it.locale }
        val groups = project.keys.mapNotNullTo(HashSet(), PluralKey::groupBase)
        // A language may have plural forms the reference lacks: `item_many` in French belongs to the project's `item`.
        val (known, ignored) = bundle.translations.keys.sorted().partition { it in project || PluralKey.groupBase(it) in groups }

        val entries = known.flatMap { key ->
            bundle.translations.getValue(key).toSortedMap().mapNotNull { (locale, value) ->
                val target = targets[locale]?.takeIf { it != report.reference } ?: return@mapNotNull null
                val current = project[key]?.get(target)
                if (value.isBlank() || value == current || (key to locale) in unsound) null
                else ImportEntry(key, target, value, current)
            }
        }
        return ImportPlan(entries, ignored, bundle.locales.filter { it !in targets })
    }

    /**
     * The project's locale each exported one is written to: the same, or its language when the project has no
     * region (`fr_FR` to `fr`). Two exported locales never share one: `fr_CA` beside `fr_FR` would overwrite it.
     */
    private fun targetLocales(exported: List<String>, project: Collection<String>): Map<String, String> {
        val direct = exported.mapNotNull { locale -> LocaleMatching.pick(locale, project)?.let { locale to it } }.toMap()
        val byLanguage = (exported - direct.keys)
            .mapNotNull { locale -> project.find { it.equals(locale.split('-', '_').first(), ignoreCase = true) }?.let { locale to it } }
            .groupBy({ it.second }, { it.first })
            .filter { (target, locales) -> locales.size == 1 && target !in direct.values }
            .map { (target, locales) -> locales.single() to target }
        return direct.filterValues { target -> direct.values.count { it == target } == 1 } + byLanguage
    }
}
