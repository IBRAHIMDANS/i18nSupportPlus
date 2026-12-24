package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.parser.RawKey
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.ReferenceKeyOrder
import com.ibrahimdans.i18n.plugin.utils.KeyElement
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.MessagePlaceholders
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.ibrahimdans.i18n.plugin.utils.readTranslationFiles
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiElement

/**
 * What the translation dialog's key field holds, checked while the user types.
 * See [DialogViewModel.checkKey] for the rule behind each outcome.
 */
enum class KeyCheck { EMPTY, INVALID_SEGMENT, TAKEN, AVAILABLE }

/**
 * ViewModel for the translation dialog.
 * Handles loading translations from all sources and saving modifications.
 */
class DialogViewModel(private val project: Project) : CompositeKeyResolver<PsiElement> {

    /**
     * Loads all localization sources and their current value for the given key.
     * Returns null for a source if the key is missing in that locale.
     *
     * With a [caller], the dialog opened from a code file, the sources are those of its module: in a
     * monorepo, another application's files and locales are not this key's. A [module] given
     * instead — the dialog opened from a tool window tab — scopes them the same way (#687).
     */
    fun loadTranslations(fullKey: FullKey, caller: PsiElement? = null, module: ModuleConfig? = null): Map<LocalizationSource, String?> =
        ReadAction.compute<Map<LocalizationSource, String?>, RuntimeException> {
            // Fall back to all sources when namespace lookup yields nothing (e.g. CREATE mode with empty FullKey,
            // or projects using locale-named files like en.json/fr.json instead of namespace-named files).
            val namespaces = listOfNotNull(fullKey.ns?.text)
            val sources = scopedSources(namespaces, caller, module)
                .ifEmpty { if (namespaces.isEmpty()) ModuleSources.sourcesOf(project, module) else emptyList() }
            inDialogOrder(sources).associateWith { source ->
                val ref = resolveCompositeKey(fullKey.compositeKey, source)
                val element = ref?.element
                if (ref != null && ref.unresolved.isEmpty() && element != null) {
                    readPsiValue(element.value())
                } else {
                    null
                }
            }
        }

    /**
     * [loadTranslations] for the dialog about to open, read off the EDT with what its first rows ask next:
     * the namespaces, and the files of the one a CREATE dialog opens on. They are then found in cache.
     */
    fun loadForOpening(fullKey: FullKey, mode: Mode, caller: PsiElement? = null, module: ModuleConfig? = null): Map<LocalizationSource, String?> =
        readTranslationFiles(project) {
            if (mode == Mode.CREATE) {
                val namespaces = loadNamespaces()
                (fullKey.ns?.text ?: namespaces.firstOrNull())?.let { loadSourcesForNamespace(it, caller, module) }
            }
            loadTranslations(fullKey, caller, module)
        }

    /**
     * [sources] in the order the dialog lists them, see [dialogOrder]: the reference locale of
     * each source's module — [ReferenceLocale.of], as the review badges read it — leads.
     */
    private fun inDialogOrder(sources: List<LocalizationSource>): List<LocalizationSource> {
        val config = Settings.getInstance(project).config()
        val moduleOf = sources.associateWith { source ->
            if (config.modules.isEmpty()) null else ModuleSources.owner(config.modules, TranslationDataLoader.projectPathOf(source))
        }
        val references = sources.groupBy { moduleOf[it] }.mapValues { (module, inModule) ->
            ReferenceLocale.of(module, config, inModule.map { it.localeLabel() }.distinct())
        }
        return dialogOrder(
            sources,
            localeOf = { it.localeLabel() },
            pathOf = { it.displayPath },
            isReference = { it.localeLabel() == references[moduleOf[it]] },
        )
    }

    /**
     * Returns the distinct sorted list of namespaces available in the project
     * (e.g. "auth", "common", "errors").
     *
     * Read through [TranslationDataLoader.extractNamespace]: a file named after its locale
     * (`locales/en.json`) holds the default namespace. The file name was taken as the namespace,
     * so such a project was offered `en` and `fr` as namespaces, one locale each.
     */
    fun loadNamespaces(): List<String> {
        val sourceService = project.service<LocalizationSourceService>()
        return sourceService.findAllSources(project)
            .map { namespaceOf(it) }
            .distinct()
            .sorted()
    }

    private fun namespaceOf(source: LocalizationSource): String =
        TranslationDataLoader.extractNamespace(source, Settings.getInstance(project).config().defaultNamespaces().first())

    /**
     * Loads all sources matching the given namespace name (file stem).
     * Returns empty values since this is for CREATE mode (no existing key to resolve).
     */
    fun loadSourcesForNamespace(namespace: String, caller: PsiElement? = null, module: ModuleConfig? = null): Map<LocalizationSource, String?> =
        inDialogOrder(sourcesFor(listOf(namespace), caller, module)).associateWith { null }

    /**
     * The sources of [namespaces], in the module of [caller] when one is given — a key created
     * from a code file goes to that file's module, not to its neighbour's — or in [module], and
     * project-wide otherwise. Falls back to the files holding the namespace when the lookup finds none.
     */
    fun sourcesFor(namespaces: List<String>, caller: PsiElement? = null, module: ModuleConfig? = null): List<LocalizationSource> =
        scopedSources(namespaces, caller, module).ifEmpty {
            ModuleSources.sourcesOf(project, module).filter { namespaceOf(it) in namespaces }
        }

    private fun scopedSources(namespaces: List<String>, caller: PsiElement?, module: ModuleConfig?): List<LocalizationSource> {
        val sourceService = project.service<LocalizationSourceService>()
        return if (caller != null) sourceService.findSources(namespaces, caller) else sourceService.findSources(namespaces, project, module)
    }

    /**
     * Parses a raw key string (e.g. "common:menu.home") into a FullKey using the project settings.
     * Returns null if the key cannot be parsed.
     */
    fun parseKey(keyText: String): FullKey? {
        val rawKey = RawKey(listOf(KeyElement.literal(keyText)))
        return RawKeyParser(project).parse(rawKey)
    }

    /**
     * Creates the files of namespace [name], one per locale, next to the project's existing
     * namespace files — see [planNamespace] for where and why.
     *
     * The files are created in one command, so a single undo removes them. When the project keeps
     * one file per locale (`locales/en.json`), a namespace has nowhere to go: the user is told so
     * rather than handed a stray file.
     */
    fun createNamespace(name: String) {
        val config = Settings.getInstance(project).config()
        val basePath = project.basePath ?: return
        val sources = project.service<LocalizationSourceService>().findAllSources(project)

        when (val plan = planNamespace(name, sources, config, basePath)) {
            NamespacePlan.OneFilePerLocale -> Messages.showInfoMessage(
                project,
                PluginBundle.message("toolwindow.action.add.namespace.flat.layout"),
                PluginBundle.message("toolwindow.action.add.namespace")
            )
            is NamespacePlan.Create -> WriteCommandAction.runWriteCommandAction(
                project, PluginBundle.message("toolwindow.action.add.namespace"), null, {
                    for (path in plan.files) createFile(path)
                }
            )
        }
        LocalFileSystem.getInstance().refresh(false)
    }

    private fun createFile(path: String) {
        val log = logger<DialogViewModel>()
        try {
            val dir = VfsUtil.createDirectoryIfMissing(path.substringBeforeLast('/'))
            if (dir == null) {
                log.warn("createNamespace: could not create directory of $path")
                return
            }
            val fileName = path.substringAfterLast('/')
            // An existing file is the user's: never overwritten.
            if (dir.findChild(fileName) != null) return
            dir.createChildData(this, fileName).setBinaryContent(emptyContentFor(fileName).toByteArray())
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            log.error("createNamespace: failed to create $path", e)
        }
    }

    /**
     * Saves a translation value for the given source.
     * If the key already exists, the value is updated in place.
     * If the key is missing (unresolved), the key chain is created.
     *
     * The key is resolved inside the write action: [resolveCompositeKey] walks the translation
     * file's PSI, every caller runs on the EDT, and the EDT no longer carries an implicit read
     * action. The write action grants read access and makes lookup and write atomic, so the
     * tree cannot change between the two.
     *
     * Unless [overwrite], a key the source already holds keeps its value.
     *
     * Returns whether [value] was written, or why not: it is not on a key holding other keys, a list or
     * anything but a text ([TranslationPsi.replaceValue]), nor below a key holding a text.
     */
    fun saveTranslation(
        source: LocalizationSource, fullKey: FullKey, value: String, overwrite: Boolean = true, order: ReferenceKeyOrder? = null,
    ): WriteResult {
        val generator = source.localization.contentGenerator()
        // Without a tree to look the key up in, nothing is written.
        var result = WriteResult.UNSUPPORTED
        CommandProcessor.getInstance().executeCommand(
            project,
            {
                ApplicationManager.getApplication().runWriteAction {
                    val ref = resolveCompositeKey(fullKey.compositeKey, source) ?: return@runWriteAction
                    val element = ref.element
                    if (ref.unresolved.isEmpty() && element != null) {
                        // Key exists — update value in place
                        result = when {
                            // Written whole, `user` stands next to `user.name`.
                            element.isTree() && TranslationPsi.isProperties(element.value()) ->
                                generator.generate(element.value(), fullKey, fullKey.compositeKey.takeLast(1), value)
                            element.isTree() -> WriteResult.CONFLICT
                            overwrite -> TranslationPsi.replaceValue(element.value(), value, project)
                            else -> WriteResult.KEPT
                        }
                    } else if (element != null) {
                        // Key partially resolved — generate missing chain
                        val path = element.pathToCreate(ref.unresolved)
                        result = when {
                            !generator.isSuitable(element.value()) -> WriteResult.CONFLICT
                            order == null -> generator.generate(element.value(), fullKey, path, value)
                            else -> generator.generate(element.value(), fullKey, path, value) { existing -> positionOf(fullKey, path, order, existing) }
                        }
                    }
                }
            },
            PluginBundle.message("dialog.translation.command.update"),
            // No group: consecutive writes — two cells edited in a row — are undone one at a time.
            // The policy used to be passed as the group id, which merged them into one undo.
            null,
            UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION
        )
        return result
    }

    /** Where [order] puts the first name of [path], the end of [fullKey] a file lacks, among the [existing] ones. */
    private fun positionOf(fullKey: FullKey, path: List<Literal>, order: ReferenceKeyOrder, existing: List<String>): Int {
        val name = path.first().text
        val separator = Settings.getInstance(project).config().keySeparator
        // A catalogue read flattened writes `menu.help` whole: one name for two segments.
        val written = if (path.size == 1 && separator.isNotEmpty()) name.split(separator).size else path.size
        val parent = fullKey.compositeKey.dropLast(written).map { it.text }
        return order.position(fullKey.ns?.text, parent, name, existing)
    }

    /**
     * Reads the text value from a PSI element, handling JSON and YAML types.
     */
    private fun readPsiValue(element: PsiElement): String? = TranslationPsi.readValue(element)

    // ------------------------------------------------------------------------
    // Live key check and variable comparison
    //
    // The rules themselves sit in the companion object: they are pure functions of their
    // arguments, so they are exercised headlessly instead of through the widget listeners
    // that call them. `TranslationDialog.isValidNamespace` was pulled out of the "+" button's
    // validator for that same reason; this follows the same path.
    // ------------------------------------------------------------------------

    /**
     * The whole project's translations, read once per dialog.
     *
     * The "most complete locale" asks its question of this map, and the dialog is modal — nothing
     * edits the translation files underneath while it is open. Lazy, so a dialog whose copy
     * button is never used pays nothing for it.
     */
    private val allTranslations: Map<String, Map<String, String>> by lazy {
        TranslationDataLoader.loadAllTranslations(project)
    }

    /**
     * The keys already defined under [namespace] in [sources], stripped of their namespace prefix.
     *
     * [sources] are the files the dialog writes to, not the project's: in a monorepo, a key that
     * only another module defines is not overwritten by saving it here, so it is not taken (#687).
     *
     * Read through [TranslationDataLoader] rather than re-walking the trees here: it is the one
     * place that already knows how a namespace is spelled inside a full key — prefixed, unless
     * it is one of the project's default namespaces — and the tool window reads the very same
     * map, so the dialog cannot disagree with the tree about what already exists. The `:` below
     * is that map's own spelling, not the configured namespace separator.
     *
     * The loader joins nested levels with a `.`, whatever the project's key separator is, so a
     * project separating keys otherwise gets no "already taken" hint. It errs towards saying
     * nothing rather than towards refusing a key that is in fact free.
     */
    fun existingKeys(namespace: String?, sources: Collection<LocalizationSource>): Set<String> {
        val defaultNamespaces = Settings.getInstance(project).config().defaultNamespaces()
        val allKeys = TranslationDataLoader.translationsOf(project, sources.toList()).keys
        val prefix = if (namespace.isNullOrBlank() || namespace in defaultNamespaces) "" else "$namespace:"
        return if (prefix.isEmpty()) allKeys.filterNot { it.contains(':') }.toSet()
        else allKeys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    }

    /**
     * The keys of [namespace] defined outside [shown], each with the names of the modules whose
     * files define it: a dialog scoped to one module tells where a key it does not show lives,
     * rather than offering it as free with no word about the other module's values (#687).
     *
     * Empty in a project without modules. A file in no module names nothing: there is no module
     * to point the user to.
     */
    fun keysInOtherModules(namespace: String?, shown: Collection<LocalizationSource>): Map<String, List<String>> {
        if (Settings.getInstance(project).config().modules.isEmpty()) return emptyMap()
        val shownPaths = shown.map { it.displayPath }.toSet()
        val others = TranslationDataLoader.findSources(project).filter { it.displayPath !in shownPaths }
        val byModule = ReadAction.compute<Map<String?, List<LocalizationSource>>, RuntimeException> {
            others.groupBy { source -> ModuleSources.ownerOf(project, (source.tree?.value() ?: source.host)?.containingFile?.virtualFile)?.name }
        }
        return byModule
            .flatMap { (module, sources) -> if (module == null) emptyList() else existingKeys(namespace, sources).map { it to module } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, modules) -> modules.distinct().sorted() }
    }

    /**
     * The locale whose value the dialog offers to copy into the locales left empty.
     *
     * A module that declares a [ModuleConfig.referenceLocale] decides: that locale is the one
     * translators work from, whether or not it happens to be the fullest. The field defaults to
     * an empty string, and a locale nobody is showing is no use here, so both cases fall back to
     * the most complete locale among the ones the dialog displays.
     *
     * Only that fallback may be shown without the word "reference": nobody declared it, it is
     * merely the fullest one we could find.
     */
    fun localeToCopyFrom(sources: Collection<LocalizationSource>): String? =
        donorLocale(
            declared = Settings.getInstance(project).config().modules.map { it.referenceLocale },
            translations = allTranslations,
            candidates = sources.map { it.localeLabel() }.toSet(),
            preferred = Settings.getInstance(project).config().let { ReferenceLocale.of(null, it, sources.map { source -> source.localeLabel() }) },
        )

    /** Where [createNamespace] writes, or why it cannot. */
    internal sealed interface NamespacePlan {
        /** Absolute paths of the files to create. */
        data class Create(val files: List<String>) : NamespacePlan

        /** The project names its files after locales: a namespace has no place in that layout. */
        data object OneFilePerLocale : NamespacePlan
    }

    companion object {

        private const val FALLBACK_ROOT = "public/locales"
        private val FALLBACK_LOCALES = listOf("en", "fr")

        /**
         * The files namespace [name] needs: one per locale directory the project's namespace files
         * already live in, with the extension those files use.
         *
         * The locale was read from the file's parent directory and the files were always `.json`:
         * a YAML project got JSON files, and on `locales/en.json` the "locale" was `locales`, so
         * the namespace landed beside the locale files as one file with no locale at all. The
         * locale now comes from [localeLabel], a locale-named layout is refused, and only when the
         * project has no translation at all does the conventional `public/locales/{en,fr}` apply —
         * under the configured root if there is one, in the preferred format.
         */
        internal fun planNamespace(name: String, sources: List<LocalizationSource>, config: Config, basePath: String): NamespacePlan {
            val recognized = sources.filter { it.hasRecognizedLocale() }
            val namespaced = recognized.filterNot { it.isLocaleNamedFile() }
            if (namespaced.isEmpty() && recognized.isNotEmpty()) return NamespacePlan.OneFilePerLocale

            if (namespaced.isNotEmpty()) {
                return NamespacePlan.Create(
                    namespaced
                        .groupBy { it.displayPath.substringBeforeLast('/', "") }
                        .map { (directory, inDirectory) ->
                            val extension = inDirectory.first().name.substringAfterLast('.', "json")
                            val absolute = if (directory.isEmpty()) basePath else "$basePath/$directory"
                            "$absolute/$name.$extension"
                        }
                        .distinct()
                        .sorted()
                )
            }

            val rootPath = Config.resolveRoot(config.normalizedTranslationsRoot().ifBlank { FALLBACK_ROOT }, basePath)
            val extension = if (config.preferredLocalization == "yaml") "yml" else "json"
            return NamespacePlan.Create(FALLBACK_LOCALES.map { "$rootPath/$it/$name.$extension" })
        }

        /**
         * The order of the dialog's rows: the reference locale first — the one translators fill
         * first — then the other locales alphabetically, and the files of one locale by path.
         *
         * The rows followed the index, whose order changes from one IDE to the next: the same
         * project showed `fr` above `en` in one IDE and below it in another.
         */
        internal fun <T> dialogOrder(
            sources: Collection<T>,
            localeOf: (T) -> String,
            pathOf: (T) -> String,
            isReference: (T) -> Boolean,
        ): List<T> =
            sources.sortedWith(compareByDescending(isReference).thenBy(localeOf).thenBy(pathOf))

        /** What a new, empty translation file holds in its format. */
        internal fun emptyContentFor(fileName: String): String =
            if (fileName.endsWith(".json") || fileName.endsWith(".json5")) "{}\n" else ""

        /**
         * Where each message variable sits inside [text], so the dialog can highlight them in
         * place without re-deriving the rule for itself. The shapes are [MessagePlaceholders]'.
         */
        internal fun variableRanges(text: String): List<IntRange> = MessagePlaceholders.variableRanges(text)

        /**
         * The message variables [text] carries.
         *
         * Whitespace inside a variable is dropped before comparing, so `{{ count }}` and
         * `{{count}}` count as one variable rather than two — otherwise [missingVariables]
         * would report a loss on a value that lost nothing.
         */
        internal fun messageVariables(text: String): Set<String> =
            variableRanges(text)
                .map { range -> text.substring(range).filterNot { it.isWhitespace() } }
                .toSet()

        /**
         * The variables each locale drops, compared against the other locales filled in.
         *
         * The comparison is made against the *union* of the variables found across the filled
         * values rather than against one designated locale: no locale is designated yet (see
         * [localeToCopyFrom]), and a variable any translator kept is a variable the message
         * takes. Blank values are ignored — an untranslated locale has lost nothing, it has
         * simply not been written yet.
         *
         * Only the locales actually missing something are returned.
         */
        internal fun missingVariables(valuesByLocale: Map<String, String>): Map<String, Set<String>> {
            val filled = valuesByLocale.filterValues { it.isNotBlank() }
            if (filled.size < 2) return emptyMap()
            val expected = filled.values.flatMapTo(mutableSetOf()) { messageVariables(it) }
            if (expected.isEmpty()) return emptyMap()
            return filled
                .mapValues { (_, value) -> expected - messageVariables(value) }
                .filterValues { it.isNotEmpty() }
        }

        /**
         * The locale the dialog copies from: the first locale a module [declared] as its
         * reference, or the most complete one when no module declares a usable one.
         *
         * A [declared] entry is usable only when it is among [candidates] — the field defaults
         * to an empty string, and a module may name a locale this dialog is not showing (another
         * module's, or one whose file has since gone). Falling back then keeps the button working
         * instead of leaving it dead with no explanation.
         *
         * Only the fallback may be presented without the word "reference": nobody declared it.
         */
        internal fun donorLocale(
            declared: List<String>,
            translations: Map<String, Map<String, String>>,
            candidates: Set<String>,
            preferred: String? = null,
        ): String? =
            declared.firstOrNull { it in candidates }
                ?: mostCompleteLocale(translations, candidates, preferred)

        /**
         * The most complete locale among [candidates]: the one translated for the most keys of
         * [translations], a `key -> (locale -> value)` map as [TranslationDataLoader] builds it.
         *
         * Ties go to [preferred], the project's reference locale: in a fully translated project, `de`
         * won over `en` by its name alone. Then to the locale name, so two openings of the dialog on an unchanged project
         * always propose the same locale. Returns null only when there is no candidate at all.
         */
        internal fun mostCompleteLocale(
            translations: Map<String, Map<String, String>>,
            candidates: Set<String>,
            preferred: String? = null,
        ): String? =
            candidates
                .map { locale -> locale to translations.values.count { !it[locale].isNullOrBlank() } }
                .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first != preferred }.thenBy { it.first })
                .firstOrNull()
                ?.first

        /**
         * What the key field currently holds.
         *
         * [keyText] is the key without its namespace prefix, [keySeparator] the separator the
         * project nests keys with — empty when the project stores flat keys, in which case the
         * key is a single segment whatever it contains. [existingKeys] are the keys already
         * defined under the selected namespace, so that overwriting one is announced before the
         * save rather than discovered after it.
         */
        internal fun checkKey(keyText: String, keySeparator: String, existingKeys: Set<String>): KeyCheck {
            val trimmed = keyText.trim()
            if (trimmed.isEmpty()) return KeyCheck.EMPTY
            val segments = if (keySeparator.isEmpty()) listOf(trimmed) else trimmed.split(keySeparator)
            if (segments.any { segment -> segment.isBlank() || segment.any(Char::isWhitespace) }) {
                return KeyCheck.INVALID_SEGMENT
            }
            return if (trimmed in existingKeys) KeyCheck.TAKEN else KeyCheck.AVAILABLE
        }

        /** The groups [keys] sit in, as paths, sorted: `a.b.c` split on [separator] gives `a` and `a, b`. */
        internal fun groupsOf(keys: Collection<String>, separator: String): List<List<String>> =
            keys.flatMap { key -> key.split(separator).let { parts -> (1 until parts.size).map { parts.take(it) } } }
                .distinct()
                .sortedBy { it.joinToString(separator) }

        /**
         * What the CREATE dialog opens on for [fullKey]: the namespace to select — the one the
         * key carries or its hook declares, null when it says nothing — and the text of the key
         * field, without that namespace's prefix. A key reaching the dialog from the editor
         * (`t('deposit-box:title')`) used to land whole in the field, under a combo left on
         * its first entry: the prefix read twice, and the wrong namespace was selected.
         *
         * A hook's key prefix leads the field, joined with [keySeparator]: under next-intl's
         * `useTranslations('Home')`, `t('title')` is the key `Home.title`. The field showed `title`
         * alone, so the key was created at the root of the file, where the call never reads it.
         */
        internal fun initialCreateState(fullKey: FullKey, nsSeparator: String, keySeparator: String): Pair<String?, String> {
            val namespace = fullKey.allNamespaces().firstOrNull()
            val written = if (namespace != null && nsSeparator.isNotEmpty()) fullKey.source.removePrefix("$namespace$nsSeparator") else fullKey.source
            val prefix = fullKey.keyPrefixSource?.takeIf { it.isNotBlank() && keySeparator.isNotEmpty() && written.isNotEmpty() }
            return namespace to (prefix?.let { "$it$keySeparator$written" } ?: written)
        }
    }
}
