package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.Localization
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.extensions.localization.plain.`object`.PoTranslationPsi
import com.ibrahimdans.i18n.extensions.localization.xliff.XliffTranslationPsi
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.json.psi.JsonNullLiteral
import com.intellij.json.psi.JsonProperty
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/**
 * Loads all translation data from the project's localization sources.
 * Shared utility used by both Tree and Table views.
 */
object TranslationDataLoader {

    private val LOG = Logger.getInstance(TranslationDataLoader::class.java)

    /**
     * Loads all translations as a flat map: fullKey -> (locale -> value).
     * Keys are prefixed with the namespace when it differs from the configured defaultNs,
     * e.g. "common:menu.home" or just "menu.home" for the default namespace.
     *
     * When [moduleConfig] is non-null, only sources whose displayPath starts with
     * [ModuleConfig.rootDirectory] are included (module-scoped view).
     */
    fun loadAllTranslations(project: Project, moduleConfig: ModuleConfig? = null): Map<String, Map<String, String>> =
        translationsOf(project, findSources(project, moduleConfig))

    /** [loadAllTranslations] over [sources] already chosen: fullKey -> (locale -> value). */
    internal fun translationsOf(project: Project, sources: List<LocalizationSource>): Map<String, Map<String, String>> =
        collect(project, sources, PsiLeafReader, sources)

    /**
     * fullKey -> the locales whose value is a fuzzy PO draft: shown as written, and counted as
     * untranslated, as gettext does not use it. Only the PO catalogues of [sources] are read.
     */
    internal fun fuzzyOf(project: Project, sources: List<LocalizationSource>): Map<String, Set<String>> {
        // Told by the path: the other formats cost nothing here.
        val catalogues = sources.filter { it.displayPath.substringAfterLast('.').lowercase() in PoTranslationPsi.EXTENSIONS }
        if (catalogues.isEmpty()) return emptyMap()
        return collect(project, catalogues, FuzzyLeafReader, sources)
            .mapValues { (_, byLocale) -> byLocale.filterValues { it.isNotEmpty() }.keys }
            .filterValues { it.isNotEmpty() }
    }

    /** [fuzzyOf] the files [loadAllTranslations] reads. */
    internal fun fuzzyTranslations(project: Project, moduleConfig: ModuleConfig? = null): Map<String, Set<String>> =
        fuzzyOf(project, findSources(project, moduleConfig))

    /** [loadAllTranslations] as coverage counts it: a fuzzy draft is an empty value. */
    internal fun loadTranslatedValues(project: Project, moduleConfig: ModuleConfig? = null): Map<String, Map<String, String>> {
        val translations = loadAllTranslations(project, moduleConfig)
        val fuzzy = fuzzyTranslations(project, moduleConfig)
        if (fuzzy.isEmpty()) return translations
        return translations.mapValues { (key, values) ->
            val drafts = fuzzy[key] ?: return@mapValues values
            values.mapValues { (locale, value) -> if (locale in drafts) "" else value }
        }
    }

    /** The leaves of [sources] as [reader] reads them, keyed and filed as the whole of [allSources] spells them. */
    private fun collect(
        project: Project,
        sources: List<LocalizationSource>,
        reader: LeafReader<PsiElement>,
        allSources: List<LocalizationSource>,
    ): Map<String, Map<String, String>> {
        val result = mutableMapOf<String, MutableMap<String, String>>()
        val config = Settings.getInstance(project).config()
        val defaultNamespaces = config.defaultNamespaces()
        // Never empty: defaultNamespaces() falls back to Config's own default ("translation").
        val defaultNamespace = defaultNamespaces.first()
        val columns = localeColumns(allSources)

        // One read action per file, which a write cancels and restarts: reading them all in a blocking
        // one held back typing for as long (953 ms for 11,000 keys in 10 locales).
        for (source in inValueOrder(sources)) {
            val locale = columns.getValue(extractLocale(source))
            // Filled apart: a cancelled reading leaves nothing of what it read behind.
            val leaves = CodeUsageIndexService.readStep {
                val leaves = mutableMapOf<String, MutableMap<String, String>>()
                val current = currentOf(project, source)
                val tree = current?.tree
                if (tree != null) {
                    val namespace = extractNamespace(current, defaultNamespace)
                    val nsPrefix = if (namespace in defaultNamespaces) "" else namespace + KeySpelling.NAMESPACE_SEPARATOR
                    TranslationLeaves.collect(config, tree, nsPrefix, locale, reader, leaves)
                } else {
                    LOG.warn("loadAllTranslations: no tree for source '${source.displayPath}' (locale=$locale)")
                }
                leaves
            }
            leaves.forEach { (key, values) -> result.getOrPut(key) { mutableMapOf() } += values }
        }
        return result
    }

    /**
     * [source], or the one now read from the same file when a write since it was found left its PSI
     * invalid; null when that file is gone. Called in a read action.
     */
    private fun currentOf(project: Project, source: LocalizationSource): LocalizationSource? {
        // Read untyped, as in [fileNamespace].
        val tree: Tree<*>? = source.tree
        if ((tree?.value() as? PsiElement)?.isValid != false) return source
        return project.getService(LocalizationSourceService::class.java).findAllSources(project).firstOrNull {
            it.displayPath == source.displayPath && it.name == source.name && it.locale == source.locale && it.namespace == source.namespace
        }
    }

    /**
     * [sources] in the order their values are written: when two files of one locale and namespace
     * hold the same key, the last one wins ([valueShownOf]). Sorted by path, so the table shows the
     * same value on every load; the file index hands sources out in no stable order, which made the
     * shown value change from one refresh to the next. Which value the app keeps depends on how its
     * own code merges the files (i18next's `addResourceBundle`, vue-i18n's `mergeLocaleMessage`),
     * which the plugin does not read.
     */
    internal fun inValueOrder(sources: List<LocalizationSource>): List<LocalizationSource> = sources.sortedBy { it.displayPath }

    /** Of the [paths] of files defining one key, the one whose value the table shows (see [inValueOrder]). */
    internal fun valueShownOf(paths: Collection<String>): String? = paths.maxOrNull()

    /**
     * Discovers all locales available in the project (or in a specific module when [moduleConfig] is non-null).
     */
    fun discoverLocales(project: Project, moduleConfig: ModuleConfig? = null): List<String> {
        return localesOf(findSources(project, moduleConfig))
    }

    /** The locales of [sources], one per locale however many ways it is spelled — see [localeColumns]. */
    internal fun localesOf(sources: List<LocalizationSource>): List<String> =
        localeColumns(sources).values.distinct().sorted()

    /**
     * The column each locale label of [sources] is shown under: `zh_CN.json` next to `zh-CN.json` is
     * one locale, not two each missing the other's keys ([LocaleSpellings.columns]).
     */
    internal fun localeColumns(sources: List<LocalizationSource>): Map<String, String> =
        LocaleSpellings.columns(sources.map(::extractLocale))

    /** Whether [source] belongs to [locale], a column of [localesOf] or any other spelling of it. */
    internal fun isOfLocale(source: LocalizationSource, locale: String): Boolean =
        LocaleSpellings.same(extractLocale(source), locale)

    /**
     * All localization sources, restricted to [moduleConfig]'s root directory when given, and
     * to sources [LocalizationSource.hasRecognizedLocale] — see that rule for why a file with
     * no locale anywhere in its path must not reach the per-locale grid this feeds.
     *
     * Internal so that write paths (in-place table edit, CSV import) scope their target
     * files exactly like the read paths do — otherwise a module's edit can land in
     * another module's file that happens to share the same namespace and locale.
     */
    internal fun findSources(project: Project, moduleConfig: ModuleConfig? = null): List<LocalizationSource> {
        val service = project.getService(LocalizationSourceService::class.java)
        val all = service.findAllSources(project)
        val scoped = if (moduleConfig == null || moduleConfig.rootDirectory.isBlank()) all
        else all.filter { ModuleSources.contains(moduleConfig, projectPathOf(it)) }
        return filterToRecognizedLocales(scoped)
    }

    /**
     * [source]'s project-relative path, as [ModuleSources] matches it against a module's root.
     *
     * A bare `displayPath.startsWith(root)` put `apps/web-admin/locales/en.json` in `apps/web`;
     * [ModuleSources.contains] and [ModuleSources.owner] compare whole segments. A source outside
     * the project directory keeps its absolute path, which no module root holds.
     */
    internal fun projectPathOf(source: LocalizationSource): ModuleSources.FilePath =
        ModuleSources.FilePath(source.displayPath, anchored = true)

    /** Extracted so the exclusion rule can be unit-tested without a project. */
    internal fun filterToRecognizedLocales(sources: List<LocalizationSource>): List<LocalizationSource> =
        sources.filter { it.hasRecognizedLocale() }

    /**
     * Extracts the locale code from a localization source, through the rule shared with the
     * gutter tooltip and the hover popup — see [localeLabel]. This used to carry a private
     * copy of the shape-only regex #122 replaced, under which `src/api/common.json` was
     * loaded as the locale `api`, filling the tool window with a source folder's JSON.
     *   "en/common.json"       -> "en"      (parent dir is the locale)
     *   "en.json"              -> "en"      (stem is the locale)
     *   "locales/en-US/a.json" -> "en-US"
     *   "api/common.json"      -> "common"  (neither is a locale: the file names itself)
     */
    internal fun extractLocale(source: LocalizationSource): String = source.localeLabel()

    /**
     * Extracts the namespace a source contributes its keys under.
     *   "en/common.json"      -> "common"
     *   "en/translation.json" -> "translation"
     *   "en.json"             -> [defaultNamespace] — the file is named after its locale,
     *                            so it holds no namespace at all
     *
     * That last case is what the "one file per locale" layout needs. Returning the stem
     * there — as this did — made `en` and `fr` two namespaces, so `loadAllTranslations`
     * prefixed the very same key twice, once per locale (`en:menu.home`, `fr:menu.home`),
     * each present in one locale only: keys shown in double in the tree and the table,
     * about half the translations counted as missing in the stats, the doubling carried
     * into the CSV export, and *Sync Keys* offering to create the `en:*` keys inside
     * `fr.json`. The decision is delegated to [isLocaleNamedFile], the same rule
     * [extractLocale] uses on the same source, so the two cannot drift apart.
     *
     * [defaultNamespace] defaults to [Config]'s own value rather than the configured one:
     * the callers that omit it (key routing in the synchronizer, the cleanup, the CSV
     * import, the stats navigation, the in-place table edit) only ever compare the result
     * to a namespace written explicitly in a key, and a key prefixed with the default
     * namespace means the same thing as a key carrying no prefix at all. Only
     * [loadAllTranslations], which builds those prefixes, needs the configured value.
     */
    internal fun extractNamespace(
        source: LocalizationSource,
        defaultNamespace: String = Config().defaultNs,
    ): String =
        source.namespace
            ?: fileNamespace(source)
            ?: if (source.isLocaleNamedFile()) defaultNamespace
            else source.name.substringBeforeLast('.')

    /**
     * The namespace [source]'s format reads from the file's place ([Localization.fileNamespace]):
     * a Laravel package override (`lang/vendor/courier/en/messages.php`) is `courier::messages`,
     * apart from the application's `messages`. Null for every format that leaves it to the name.
     *
     * Asked of the [Localization] rather than of the technologies' key scopes: those also name
     * the scope of a Transloco file, which the tool window has always shown under its default
     * namespace. A source without a tree is not asked: it has no file to read.
     */
    private fun fileNamespace(source: LocalizationSource): String? {
        // Read untyped: a tree's value is a PsiElement only by contract, which a test double need not keep.
        val tree: Tree<*> = source.tree ?: return null
        val element = tree.value() as? PsiElement ?: return null
        return ReadAction.compute<String?, RuntimeException> {
            val file = element.containingFile?.originalFile?.virtualFile ?: return@compute null
            source.localization.fileNamespace(file)
        }
    }

    private object FuzzyLeafReader : LeafReader<PsiElement> {
        override fun nameOf(node: Tree<PsiElement>): String? = extractNodeName(node)

        /** Not the value: a mark on a fuzzy draft, nothing on any other leaf. */
        override fun valueOf(node: Tree<PsiElement>): String = if (PoTranslationPsi.isFuzzyDraft(node.value())) "fuzzy" else ""
    }

    /**
     * Reads the PSI trees for [TranslationLeaves]. `findChildren` returns key-literal wrappers for
     * both JSON and YAML, named here; the leaf value is read from the key-value element.
     */
    private object PsiLeafReader : LeafReader<PsiElement> {
        override fun nameOf(node: Tree<PsiElement>): String? = extractNodeName(node)
        override fun valueOf(node: Tree<PsiElement>): String = extractLeafValue(node)
    }

    /**
     * Extracts the key name from a tree node's underlying PSI element.
     *
     * A key-value of any format is named by [TranslationPsi], which tells a YAML element by its
     * language id: no YAML class is loaded without the optional YAML plugin. The key elements a YAML
     * tree lists name nothing here, and [TranslationLeaves] then names them through `entries()`.
     */
    private fun extractNodeName(node: Tree<PsiElement>): String? {
        // Asked of every node: this is where the reading of a large file gives way to a write.
        ProgressManager.checkCanceled()
        return when (val psi = node.value()) {
            is JsonStringLiteral -> psi.value
            else -> TranslationPsi.nameOf(psi)
        }
    }

    /**
     * Extracts the text value from a leaf node.
     */
    private fun extractLeafValue(node: Tree<PsiElement>): String {
        val psi = node.value()
        // A JSON string reads its text, not its spelling: `"Say \"hi\""` is `Say "hi"`, `é` an
        // `é`, JSON5's single quotes included. The table writes an edit back through the JSON
        // writer, which escapes it, so a spelling shown here would be escaped once more by every edit.
        if (psi is JsonStringLiteral) return psi.value
        // A `null` is no text: the key is not translated, not the word "null".
        if (TranslationPsi.isNull(psi)) return ""
        if (psi is JsonProperty) {
            val value = psi.value
            if (value is JsonNullLiteral) return ""
            return (value as? JsonStringLiteral)?.value ?: value?.text?.removeSurrounding("\"") ?: ""
        }
        // A PHP string's escapes read back, so that an edit does not escape them a second time.
        if (TranslationPsi.isPhp(psi)) return TranslationPsi.readValue(psi) ?: ""
        // A YAML scalar reads its text, not its spelling: `'It''s'` is "It's", a block its lines.
        // The table writes an edit back in the value's own quotes, so a spelling shown here would
        // be escaped once more by every edit.
        if (TranslationPsi.isYaml(psi)) return TranslationPsi.readValue(psi) ?: ""
        // An XLIFF unit's text, its entities decoded (`Terms &amp; conditions`), for the same reason.
        if (XliffTranslationPsi.isXliff(psi)) return TranslationPsi.readValue(psi) ?: ""
        // A `.properties` value, its escapes and line continuations read, for the same reason.
        if (TranslationPsi.isProperties(psi)) return TranslationPsi.readValue(psi) ?: ""
        // A PO translation, its escapes read, so that an edit does not escape them a second time.
        if (PoTranslationPsi.isPo(psi)) PoTranslationPsi.readValue(psi)?.let { return it }
        return psi.text?.removeSurrounding("\"")?.removeSurrounding("'") ?: ""
    }
}

/**
 * Loads [project]'s translations and builds the hierarchical tree structure.
 * When [moduleConfig] is non-null, only translations from that module are loaded.
 */
fun TreeViewModel.loadTranslations(project: Project, moduleConfig: ModuleConfig? = null): TranslationNode =
    buildTree(TranslationDataLoader.loadAllTranslations(project, moduleConfig), Settings.getInstance(project).config())
