package com.ibrahimdans.i18n.cli

import com.ibrahimdans.i18n.plugin.ide.diff.FileVersions
import com.ibrahimdans.i18n.plugin.ide.diff.LaggingLocale
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChange
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChangesMarkdown
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationDiff
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import java.nio.file.Files
import java.nio.file.Path

/**
 * What a pull request does to the translations: the project against an earlier copy of it, both read
 * with the project's settings of now. The comparison and the report are the IDE's ([TranslationDiff],
 * [TranslationChangesMarkdown]), so that *Copy as Markdown* and the comment of a pull request agree.
 */
object TranslationsSince {

    /** The report, and how many keys were left behind by a locale. */
    data class Report(val markdown: String, val lagging: Int)

    fun report(project: Path, since: Path, config: Config, wantedReference: String? = null): Report {
        listOf(project, since).firstOrNull { !Files.isDirectory(it) }?.let { throw CannotCheck("no such directory: $it") }
        val before = ProjectSources.read(since, config).associateBy { it.module?.name }
        val now = ProjectSources.read(project, config)
        val changes = mutableListOf<TranslationChange>()
        val lagging = mutableListOf<LaggingLocale>()
        val references = linkedSetOf<String>()
        for (scope in now) {
            val locales = scope.files.map { it.locale }.distinct().filterNot(config::ignoresLocale)
            val earlier = before[scope.module?.name]?.translations.orEmpty()
            val name = if (now.size > 1) scope.module?.name.orEmpty() else ""
            val changed = TranslationDiff.changes(locales.map { locale ->
                FileVersions(name, locale, valuesOf(earlier, locale), valuesOf(scope.translations, locale))
            })
            changes += changed
            val reference = LocaleMatching.pick(wantedReference ?: ReferenceLocale.wanted(scope.module, config), locales) ?: continue
            references += reference
            lagging += TranslationDiff.lagging(changed, reference, mapOf(name to locales.toSet()), config.pluralSeparator)
                .filterNot { inherits(it, scope, config) || leavesPackageOut(it, scope) }
        }
        val markdown = TranslationChangesMarkdown.of(changes, lagging, references.joinToString()) { module, path ->
            if (module.isEmpty()) path.single() else "$module › ${path.single()}"
        }
        return Report(markdown, lagging.size)
    }

    /** A key is one segment here: already spelled as the reports spell it, it is never cut again. */
    private fun valuesOf(translations: Map<String, Map<String, String>>, locale: String): Map<List<String>, String> =
        translations.mapNotNull { (key, values) -> values[locale]?.let { listOf(key) to it } }.toMap()

    /** `en-GB` without the key shows the one of `en`: it follows on its own. */
    private fun inherits(behind: LaggingLocale, scope: Scope, config: Config): Boolean {
        val values = scope.translations[behind.path.single()].orEmpty()
        val parent = config.parentLocale(behind.locale) ?: return false
        return values[behind.locale] == null && parent in values
    }

    /** A Laravel package's override is optional: a locale holding none of its file keeps the package's own. */
    private fun leavesPackageOut(behind: LaggingLocale, scope: Scope): Boolean {
        val namespace = KeySpelling.namespaceOf(behind.path.single())?.takeIf { "::" in it } ?: return false
        return scope.files.none { it.locale == behind.locale && it.nsPrefix.startsWith(namespace) }
    }
}
