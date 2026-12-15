package com.ibrahimdans.i18n.plugin.history

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/**
 * What git says about the keys of a translation file, read from [GitStaleTranslations] and spelled as
 * the rest of the plugin spells keys. Shared by the inspection, the table, *Retranslate Stale* and the
 * MCP tools, so that they agree on which translations are stale.
 */
internal object GitStaleKeys {

    /** A translation file and the reference file of its namespace, to be read against each other. */
    class FilePair(val translation: VirtualFile, val reference: VirtualFile, val locale: String, val namespace: String)

    /** [file] with its reference counterpart; null for the reference itself, a file with no counterpart or off disk. Needs a read action. */
    fun pairOf(file: PsiFile): FilePair? {
        val source = TranslationFileScope.sourceOf(file) ?: return null
        val reference = TranslationFileKeys.referenceFileOf(file)?.takeIf { it != file }?.virtualFile ?: return null
        val translation = file.virtualFile ?: return null
        val defaults = Settings.getInstance(file.project).config().defaultNamespaces()
        return FilePair(translation, reference, source.localeLabel(), TranslationDataLoader.extractNamespace(source, defaults.first()))
    }

    /** The pairs of [sources]. Needs a read action. */
    fun pairsOf(sources: List<LocalizationSource>): List<FilePair> =
        sources.mapNotNull { source -> source.tree?.value()?.containingFile?.let(::pairOf) }

    /** The freshness of [pair]'s keys, spelled as the table spells them. Empty without git. May run `git`: off the EDT. */
    fun rowKeys(project: Project, pair: FilePair): Map<String, KeyFreshness> {
        val service = GitStaleTranslations.of(project) ?: return emptyMap()
        return spelled(project, pair, service.freshness(pair.translation, pair.reference))
    }

    /** As [rowKeys], from what is already known: null while the history is being read. Never runs `git`. */
    fun cachedRowKeys(project: Project, pair: FilePair): Map<String, KeyFreshness>? {
        val service = GitStaleTranslations.of(project) ?: return null
        return service.cachedFreshness(pair.translation, pair.reference)?.let { spelled(project, pair, it) }
    }

    /** Every pair of [sources] with its stale keys only: locale to row key to state. May run `git`: off the EDT. */
    fun staleByLocale(project: Project, sources: List<LocalizationSource>): Map<String, Map<String, KeyFreshness>> =
        staleByLocale(project, sources) { rowKeys(project, it) }

    /**
     * As [staleByLocale], from what is already known: a pair whose history is being read counts as
     * nothing stale until [GitStaleTranslations.READ]. Never runs `git`; off the EDT for the read action.
     */
    fun cachedStaleByLocale(project: Project, sources: List<LocalizationSource>): Map<String, Map<String, KeyFreshness>> =
        staleByLocale(project, sources) { cachedRowKeys(project, it).orEmpty() }

    private fun staleByLocale(
        project: Project,
        sources: List<LocalizationSource>,
        keysOf: (FilePair) -> Map<String, KeyFreshness>,
    ): Map<String, Map<String, KeyFreshness>> {
        if (GitStaleTranslations.of(project) == null) return emptyMap()
        val pairs = ReadAction.compute<List<FilePair>, RuntimeException> { pairsOf(sources) }
        val result = linkedMapOf<String, MutableMap<String, KeyFreshness>>()
        for (pair in pairs) {
            val stale = keysOf(pair).filterValues { it.status == Freshness.STALE }
            if (stale.isNotEmpty()) result.getOrPut(pair.locale) { linkedMapOf() } += stale
        }
        return result
    }

    private fun spelled(project: Project, pair: FilePair, byPath: Map<List<String>, KeyFreshness>): Map<String, KeyFreshness> {
        val defaults = Settings.getInstance(project).config().defaultNamespaces()
        return byPath.mapKeys { (path, _) -> ReviewKey(pair.namespace, path.joinToString(".")).spelling(defaults) }
    }
}
