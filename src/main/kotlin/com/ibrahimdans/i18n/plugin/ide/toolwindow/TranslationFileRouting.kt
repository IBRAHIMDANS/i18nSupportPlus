package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiElement

/**
 * Which translation file a key spelled as [KeySpelling] spells it — `auth:login` or a bare
 * `menu.home` — is read from and written to, in a given locale.
 *
 * The loader strips the prefix of exactly the default namespaces, so a bare key lives in a
 * default namespace's file, and nowhere else. Four writers used to each carry their own copy of
 * the lookup, and three of them routed a bare key to the **first** file of the locale, whatever
 * its namespace: with `common` as the default namespace, the CSV import, the table's in-place
 * edit and *Fill Missing Translations* wrote `menu.home` into `fr/auth.json`, the first name in
 * alphabetical order, while *Clean Up Unused Keys* deleted it from every file of the locale,
 * an `auth` key of the same name included. One rule here, shared by all of them.
 */
object TranslationFileRouting {

    /**
     * [fileFor] under [config]'s default namespaces, for a key a file may already hold: among several
     * files of one locale and namespace (a monorepo without configured modules), the one whose value is
     * shown, the last by path holding [key] ([TranslationDataLoader.inValueOrder]). Written to another,
     * the edit would not show, and could add the key a second time.
     */
    fun fileFor(key: String, locale: String, sources: List<LocalizationSource>, config: Config): LocalizationSource? {
        val candidates = candidatesFor(key, locale, sources, config.defaultNamespaces())
        if (candidates.size < 2) return candidates.firstOrNull()
        val path = KeySpelling.segmentsOf(key, config)
        return candidates.lastOrNull { holds(it, path) } ?: candidates.first()
    }

    /** Whether [source] holds a value at [path]. */
    private fun holds(source: LocalizationSource, path: List<String>): Boolean {
        val root = source.tree ?: return false
        return ReadAction.compute<Boolean, RuntimeException> {
            path.fold<String, Tree<PsiElement>?>(root) { node, segment -> node?.findChild(segment) }?.isLeaf() == true
        }
    }

    /**
     * The file of [locale] among [sources] that [key] belongs to: the file of the namespace the key
     * is prefixed with, or, for a key spelled without one, the first file of a default namespace —
     * first by path, the index handing files out in no stable order.
     *
     * For a bare key, a locale holding a single file keeps it as the fallback — the
     * one-file-per-locale layout names it after the locale, not the namespace. A key naming its
     * namespace never falls back: `profile:bio` with no `profile` file is null, not written into
     * `common.json`. Nor does a bare key among several files of other namespaces: the key is
     * better skipped than written into a namespace it is not part of.
     */
    fun fileFor(key: String, locale: String, sources: List<LocalizationSource>, defaultNamespaces: List<String>): LocalizationSource? =
        candidatesFor(key, locale, sources, defaultNamespaces).firstOrNull()

    /** The files [fileFor] chooses from, by path. */
    private fun candidatesFor(key: String, locale: String, sources: List<LocalizationSource>, defaultNamespaces: List<String>): List<LocalizationSource> {
        val ofLocale = sources.filter { TranslationDataLoader.isOfLocale(it, locale) }
        val fallback = if (KeySpelling.namespaceOf(key) == null) ofLocale.singleOrNull() else null
        return TranslationDataLoader.inValueOrder(filesOf(key, ofLocale, defaultNamespaces)).ifEmpty { listOfNotNull(fallback) }
    }

    /** [filesOf] under [config]'s default namespaces. */
    fun filesOf(key: String, sources: List<LocalizationSource>, config: Config): List<LocalizationSource> =
        filesOf(key, sources, config.defaultNamespaces())

    /**
     * The files of [sources], in every locale, that may hold [key]: its namespace's, or for a key
     * naming none the default namespaces' — never another namespace's file holding the same path.
     */
    fun filesOf(key: String, sources: List<LocalizationSource>, defaultNamespaces: List<String>): List<LocalizationSource> {
        val wanted = KeySpelling.namespaceOf(key)?.let { listOf(it) } ?: defaultNamespaces
        return sources.filter { TranslationDataLoader.extractNamespace(it, defaultNamespaces.first()) in wanted }
    }
}
