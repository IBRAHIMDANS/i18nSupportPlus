package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching

/** A project key the export holds under another name: renamed from [from] to [to], then given the export's [values]. */
data class BundleRename(val from: String, val to: String, val values: List<ImportEntry>)

/** A locale the project does not have yet: [exported] becomes the project's [locale], holding [values]. */
data class BundleNewLocale(val exported: String, val locale: String, val values: List<ImportEntry>)

/**
 * What an export can bring to the project, each part its own choice in the preview:
 *  - [updates]: translations of keys the project has;
 *  - [newKeys]: keys added on the platform, in every locale the reference one included;
 *  - [renames]: keys renamed on the platform;
 *  - [sourceChanges]: reference texts edited on the platform;
 *  - [newLocales]: languages the project does not have yet.
 * [ignoredColumns] names the exported locales no project locale can take.
 */
data class BundleImportPlan(
    val updates: List<ImportEntry>,
    val newKeys: List<ImportEntry>,
    val renames: List<BundleRename>,
    val sourceChanges: List<ImportEntry>,
    val newLocales: List<BundleNewLocale>,
    val ignoredColumns: List<String>,
) {
    /** How many values the whole plan writes. */
    val size: Int get() = updates.size + newKeys.size + renames.sumOf { it.values.size + 1 } + sourceChanges.size + newLocales.sumOf { it.values.size }
}

/** What an export can bring to the project once [TranslationBundleCheck] has read it. */
object TranslationBundleImport {

    /**
     * The values of [bundle] that differ from [project]'s, apart from those a problem of [report] names. The
     * reference text of a key the project has changes only through [BundleImportPlan.sourceChanges], which
     * the user chooses apart; a new key brings its reference text with it.
     */
    fun plan(bundle: TranslationBundle, project: Map<String, Map<String, String>>, report: BundleReport): BundleImportPlan {
        val projectLocales = project.values.flatMapTo(sortedSetOf()) { it.keys }
        val targets = targetLocales(bundle.locales, projectLocales)
        val reference = report.reference
        val unsound = report.problems.filter { it.kind.isProblem }.mapTo(HashSet()) { it.key to it.locale }
        val groups = project.keys.mapNotNullTo(HashSet(), PluralKey::groupBase)
        // A language may have plural forms the reference lacks: `item_many` in French belongs to the project's `item`.
        fun known(key: String) = key in project || PluralKey.groupBase(key) in groups
        fun sound(key: String, locale: String, value: String) = value.isNotBlank() && (key to locale) !in unsound

        val renamed = report.problems.filter { it.kind == BundleProblemKind.RENAMED }.mapNotNull { problem -> problem.previousKey?.let { problem.key to it } }.toMap()
        val added = report.problems.filter { it.kind == BundleProblemKind.NEW }.mapTo(HashSet()) { it.key }

        val updates = mutableListOf<ImportEntry>()
        val newKeys = mutableListOf<ImportEntry>()
        val renameValues = mutableMapOf<String, MutableList<ImportEntry>>()
        for ((key, values) in bundle.translations.toSortedMap()) {
            for ((locale, value) in values.toSortedMap()) {
                val target = targets[locale] ?: continue
                if (!sound(key, locale, value)) continue
                when {
                    key in renamed -> {
                        val current = project[renamed.getValue(key)]?.get(target)
                        if (value != current) renameValues.getOrPut(key) { mutableListOf() } += ImportEntry(key, target, value, current)
                    }
                    key in added -> if (values[LocaleMatching.pick(reference, bundle.locales)]?.isNotBlank() == true) newKeys += ImportEntry(key, target, value, null)
                    known(key) && target != reference -> {
                        val current = project[key]?.get(target)
                        if (value != current) updates += ImportEntry(key, target, value, current)
                    }
                }
            }
        }
        val sourceChanges = report.problems.filter { it.kind == BundleProblemKind.SOURCE_CHANGED && (it.key to it.locale) !in unsound }
            .map { ImportEntry(it.key, reference, it.value, it.source) }
        val renames = renamed.toSortedMap().map { (to, from) -> BundleRename(from, to, renameValues[to].orEmpty()) }

        // A language the project has under another spelling is no new one: `fr_CA` beside `fr_FR` is left out, named.
        val unknownLanguages = bundle.locales.filter { locale -> locale !in targets && projectLocales.none { languageOf(it).equals(languageOf(locale), ignoreCase = true) } }
        val newLocales = newLocaleNames(unknownLanguages, projectLocales).map { (exported, locale) ->
            val values = bundle.translations.toSortedMap().mapNotNull { (key, values) ->
                val value = values[exported]?.takeIf { sound(key, exported, it) } ?: return@mapNotNull null
                ImportEntry(key, locale, value, null).takeIf { known(key) || key in added || key in renamed }
            }
            BundleNewLocale(exported, locale, values)
        }.filter { it.values.isNotEmpty() }
        val ignored = bundle.locales.filter { it !in targets && newLocales.none { new -> new.exported == it } }
        return BundleImportPlan(updates, newKeys, renames, sourceChanges, newLocales, ignored)
    }

    /**
     * The project's locale each exported one is written to: the same, or its language when the project has no
     * region (`fr_FR` to `fr`). Two exported locales never share one: `fr_CA` beside `fr_FR` would overwrite it.
     */
    private fun targetLocales(exported: List<String>, project: Collection<String>): Map<String, String> {
        val direct = exported.mapNotNull { locale -> LocaleMatching.pick(locale, project)?.let { locale to it } }.toMap()
        val byLanguage = (exported - direct.keys)
            .mapNotNull { locale -> project.find { it.equals(languageOf(locale), ignoreCase = true) }?.let { locale to it } }
            .groupBy({ it.second }, { it.first })
            .filter { (target, locales) -> locales.size == 1 && target !in direct.values }
            .map { (target, locales) -> locales.single() to target }
        return direct.filterValues { target -> direct.values.count { it == target } == 1 } + byLanguage
    }

    /**
     * The name each of [exported], locales the project does not have, takes in the project, spelled as the
     * project spells its locales: `de_DE` is `de` beside `en` and `fr`, `de-DE` beside `en-GB`. Two exported
     * locales of one language keep their region; a name the project holds already is left out.
     */
    internal fun newLocaleNames(exported: List<String>, project: Collection<String>): Map<String, String> {
        val separator = project.firstNotNullOfOrNull { locale -> locale.firstOrNull { it == '-' || it == '_' } }
        val languageOnly = separator == null && project.isNotEmpty()
        val sameLanguage = exported.groupBy { languageOf(it).lowercase() }
        return exported.associateWith { locale ->
            val language = languageOf(locale)
            if (languageOnly && sameLanguage.getValue(language.lowercase()).size == 1) language
            else locale.replace('-', separator ?: '-').replace('_', separator ?: '_')
        }.filterValues { name -> project.none { it.equals(name, ignoreCase = true) } }
    }

    private fun languageOf(locale: String): String = locale.split('-', '_').first()
}
