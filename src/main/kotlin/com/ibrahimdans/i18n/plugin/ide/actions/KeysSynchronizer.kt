package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.dialog.CheckedRows
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationFileRouting
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.tree.ReferenceKeyOrder
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.openapi.application.EDT
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.swing.JComponent

/**
 * Analyzes all locales, finds missing keys, shows a preview dialog,
 * and applies missing keys with empty value when the user confirms.
 */
class KeysSynchronizer {

    /**
     * Represents a single missing key entry: key path, target locale, and the source file to update.
     */
    data class MissingEntry(
        val key: String,
        val locale: String,
        val source: LocalizationSource,
        /** The value the reference locale holds, to tell what the key is; empty when it holds none. */
        val reference: String = "",
        /** Where the files of its module get a key they lack; null to write it last. */
        val order: ReferenceKeyOrder? = null,
    )

    /**
     * Entry point. Collects missing keys in the background, shows the preview dialog on the EDT, and
     * applies on confirm. Returns the job running it, launched in the project's [PluginCoroutineScope].
     */
    fun sync(project: Project): Job = PluginCoroutineScope.of(project).launch {
        LOG.info("Sync Keys: started")
        // Null when the project holds no translation file at all.
        val missing = withBackgroundProgress(project, PluginBundle.message("action.sync.progress.analyzing"), cancellable = false) {
            coroutineToIndicator { indicator ->
                indicator.text = PluginBundle.message("action.sync.progress.loading")
                val config = Settings.getInstance(project).config()
                val allLocales = ModuleSources.scopes(config.modules).flatMap { TranslationDataLoader.discoverLocales(project, it) }.distinct()
                if (allLocales.isEmpty()) return@coroutineToIndicator null
                indicator.text = PluginBundle.message("action.sync.progress.computing")
                missingEntries(project, config)
            }
        }
        LOG.info("Sync Keys: ${missing?.size ?: 0} missing entries found")

        val confirmed: List<MissingEntry> = withContext(Dispatchers.EDT) {
            when {
                // Nothing to decide: a notification, not a modal.
                missing == null -> PluginNotifications.notify(project, PluginBundle.message("action.sync.none.sources"), title = PluginBundle.message("action.sync.title"))
                missing.isEmpty() -> PluginNotifications.notify(project, PluginBundle.message("action.sync.none.missing"), title = PluginBundle.message("action.sync.title"))
                else -> {
                    val dialog = SyncPreviewDialog(project, missing)
                    if (dialog.showAndGet()) return@withContext dialog.selected()
                }
            }
            emptyList()
        }
        if (confirmed.isNotEmpty()) {
            val refused = applyMissingKeys(project, confirmed)
            LOG.info("Sync Keys: ${confirmed.size - refused.size} missing entries written, ${refused.size} refused")
            if (refused.isNotEmpty()) withContext(Dispatchers.EDT) {
                PluginNotifications.notify(
                    project, PluginBundle.message("write.refused.message", WriteResult.describe(refused).joinToString("<br/>")),
                    NotificationType.WARNING, PluginBundle.message("action.sync.title"),
                )
            }
        }
    }

    // ── Internal helpers ──────────────────────────────────────────────────────

    /**
     * The keys missing from [project], module by module in a monorepo: a key of `apps/web` is missing
     * from web's locales, never from admin's, and it is written to web's files.
     */
    internal fun missingEntries(project: Project, config: Config): List<MissingEntry> =
        ModuleSources.scopes(config.modules).flatMap { module ->
            // One list for what is read and what is written: the module's files, by their location.
            val sources = TranslationDataLoader.filterToRecognizedLocales(ModuleSources.sourcesOf(project, module))
            val locales = TranslationDataLoader.localesOf(sources)
            val missing = findMissingEntries(
                TranslationDataLoader.translationsOf(project, sources),
                locales,
                sources,
                config.defaultNamespaces(),
                parentLocale = config::parentLocale,
                ignoresLocale = config::ignoresLocale,
                referenceLocale = ReferenceLocale.of(module, config, locales),
                levelSeparator = config.keySeparator.takeUnless { config.usesFlatKeys() || it.isEmpty() },
            )
            if (missing.isEmpty()) return@flatMap missing
            val order = orderOf(MachineFill.referenceKeys(project, module, config, sources), config)
            missing.map { it.copy(order = order) }
        }.sortedWith(compareBy({ it.locale }, { it.key }))

    /**
     * Computes missing entries: for every key present in at least one locale and absent from
     * another, the source matching the target locale and namespace to write it to.
     *
     * Plural forms are compared as a group ([PluralKey.groupForms]): a locale holding any form of
     * `cart.item` has the plural, whatever categories its language uses, and a locale lacking the
     * whole group receives `cart.item_other` alone — the one form every language defines. Comparing
     * forms one by one proposed `cart.item_few` for English and `cart.item_one` for Japanese.
     *
     * [defaultNamespaces] says where a key spelled without a prefix lives — see
     * [findSourceForKeyAndLocale].
     *
     * A locale [ignoresLocale] names — not checked for missing keys — is left out on both sides: it
     * receives nothing, and a key only it holds is proposed to no other locale.
     *
     * A key another locale uses as a group (`menu`, next to `menu.home`) is no key to add, and a
     * locale holding a text at `menu` cannot receive `menu.home`: neither write would succeed.
     * Levels are told apart by [levelSeparator], null when keys are flat.
     *
     * A regional locale inherits the keys its language holds ([parentLocale]: `en` for `en-GB`): a
     * key `en` holds is not proposed to `en-GB`, where an empty value would hide the inherited one.
     */
    internal fun findMissingEntries(
        allTranslations: Map<String, Map<String, String>>,
        allLocales: List<String>,
        allSources: List<LocalizationSource>,
        defaultNamespaces: List<String> = Config().defaultNamespaces(),
        parentLocale: (String) -> String? = { null },
        referenceLocale: String? = null,
        levelSeparator: String? = Config().keySeparator,
        ignoresLocale: (String) -> Boolean = { false },
    ): List<MissingEntry> {
        val missing = mutableListOf<MissingEntry>()
        val checkedLocales = allLocales.filterNot(ignoresLocale)

        val groups = allTranslations.filterValues { values -> !values.keys.all(ignoresLocale) }.keys
            .flatMapTo(mutableSetOf()) { parentsOf(it, levelSeparator) }

        for ((key, forms) in PluralKey.groupForms(allTranslations.keys)) {
            val presentLocales = forms.flatMapTo(mutableSetOf()) { allTranslations[it].orEmpty().keys }
            if (presentLocales.all(ignoresLocale)) continue
            val absentLocales = (checkedLocales - presentLocales).filterNot { parentLocale(it)?.let(presentLocales::contains) == true }
            val keyToCreate = if (forms.size == 1 && forms.single() == key) key else PluralKey.defaultForm(key)

            if (keyToCreate in groups) continue
            val parents = parentsOf(keyToCreate, levelSeparator)

            val reference = (listOf(keyToCreate) + forms).firstNotNullOfOrNull { allTranslations[it]?.get(referenceLocale) }.orEmpty()

            for (targetLocale in absentLocales) {
                val source = findSourceForKeyAndLocale(keyToCreate, targetLocale, allSources, defaultNamespaces) ?: continue
                // A `.properties` key is written whole: `a.b` stands next to a text at `a`.
                val nests = !source.name.endsWith(".properties")
                if (nests && parents.any { allTranslations[it]?.containsKey(targetLocale) == true }) continue
                missing.add(MissingEntry(keyToCreate, targetLocale, source, reference))
            }
        }

        return missing.sortedWith(compareBy({ it.locale }, { it.key }))
    }

    /** The groups holding [key], outermost first, spelled as it is: `ns:a` and `ns:a.b` for `ns:a.b.c`. */
    private fun parentsOf(key: String, separator: String?): List<String> {
        if (separator == null) return emptyList()
        val path = KeySpelling.pathOf(key)
        val prefix = key.removeSuffix(path)
        val levels = path.split(separator)
        return (1 until levels.size).map { prefix + levels.take(it).joinToString(separator) }
    }

    /**
     * The source [key] is written to for [targetLocale]: [TranslationFileRouting.fileFor], the rule
     * the import, the table's edit and the automatic fill write by, so a key is proposed for the
     * very file they would put it in.
     */
    private fun findSourceForKeyAndLocale(
        key: String,
        targetLocale: String,
        allSources: List<LocalizationSource>,
        defaultNamespaces: List<String>,
    ): LocalizationSource? = TranslationFileRouting.fileFor(key, targetLocale, allSources, defaultNamespaces)

    /**
     * Applies all missing entries by inserting empty string values.
     * All PSI writes are batched into a single command ([TranslationBatch]) to avoid
     * N EDT round-trips (one per key) and prevent perceptible UI freezes.
     * Returns the entries left missing, `key (locale)`, with why.
     */
    private suspend fun applyMissingKeys(project: Project, missing: List<MissingEntry>): List<Pair<String, WriteResult>> {
        val config = Settings.getInstance(project).config()
        return withBackgroundProgress(project, PluginBundle.message("action.sync.progress.title"), cancellable = false) {
            // Phase 1 (background): build all entries — no EDT touch
            val operations = coroutineToIndicator { indicator ->
                indicator.text = PluginBundle.message("action.sync.progress.preparing")
                val built = missing.mapIndexed { index, entry ->
                    indicator.fraction = index.toDouble() / missing.size * 0.5
                    TranslationBatch.Entry(entry.source, buildFullKey(entry.key, config), "", entry.order)
                }
                indicator.text = PluginBundle.message("action.sync.progress.writing", missing.size)
                indicator.fraction = 0.5
                built
            }

            // Phase 2 (EDT): apply all writes in a single command
            withContext(Dispatchers.EDT) {
                val results = TranslationBatch.write(project, operations, PluginBundle.message("action.sync.command"))
                missing.zip(results).filter { (_, result) -> result.refused }.map { (entry, result) -> "${entry.key} (${entry.locale})" to result }
            }
        }
    }

    /**
     * Builds a FullKey from a key as [KeySpelling] writes it, namespace prefix included.
     *   "menu.home"        → FullKey(ns=null, compositeKey=[menu, home])
     *   "common:menu.home" → FullKey(ns=common, compositeKey=[menu, home])
     *   "app.title"        → FullKey(ns=null, compositeKey=[app.title]) when keys are flat
     *
     * [config] defaults to the plugin's own defaults for callers holding no project; every write
     * path passes the project's, or a flat key is split into levels it does not have.
     */
    internal fun buildFullKey(key: String, config: Config = Config()): FullKey {
        val namespace = KeySpelling.namespaceOf(key)
        val path = KeySpelling.pathOf(key)
        if (path.isBlank()) return FullKey(source = key, ns = namespace?.let(::Literal), compositeKey = emptyList())
        val compositeKey = KeySpelling.segmentsOf(key, config).filter { it.isNotEmpty() }.map { Literal(it) }
        return FullKey(source = key, ns = namespace?.let(::Literal), compositeKey = compositeKey)
    }

    /** Where a file gets the keys it lacks, given the reference locale's [keys] in the order its files hold them. */
    internal fun orderOf(keys: List<String>, config: Config): ReferenceKeyOrder {
        val leaves = keys.map { buildFullKey(it, config) }
            .groupBy({ it.ns?.text }, { full -> full.compositeKey.map { it.text } })
        return ReferenceKeyOrder(leaves, config.keySeparator, config.pluralSeparator)
    }

    private companion object {
        val LOG = Logger.getInstance(KeysSynchronizer::class.java)
    }
}

// ── Preview Dialog ────────────────────────────────────────────────────────────

/**
 * Mandatory preview: one row per key to add, checked at first, with its reference value and the
 * file it goes to. An unchecked row is left missing.
 */
internal class SyncPreviewDialog(
    project: Project,
    private val missing: List<KeysSynchronizer.MissingEntry>
) : DialogWrapper(project) {

    private val rows = CheckedRows(
        listOf(
            PluginBundle.message("action.sync.preview.column.key"),
            PluginBundle.message("action.sync.preview.column.reference"),
            PluginBundle.message("action.sync.preview.column.target")
        ),
        missing.map { listOf(it.key, it.reference, "${it.locale} · ${it.source.displayPath}") },
        accessibleName = PluginBundle.message("action.sync.title"),
        headline = { checked, total -> PluginBundle.message("action.sync.preview.selected", checked, total) },
        onChange = ::refresh,
    )
    private val consequence = JBLabel()

    init {
        title = PluginBundle.message("action.sync.title")
        init()
        refresh()
    }

    fun selected(): List<KeysSynchronizer.MissingEntry> = rows.checked().map(missing::get)

    /** Checks or unchecks every row. */
    fun check(checked: Boolean) = rows.check(checked)

    private fun refresh() {
        val selected = selected()
        setOKButtonText(PluginBundle.message("action.sync.preview.ok", selected.size))
        consequence.text = PluginBundle.message("action.sync.preview.consequence", selected.distinctBy { it.source.displayPath }.size)
        isOKActionEnabled = selected.isNotEmpty()
    }

    /** Opens after a computation, over whatever is being typed: Enter in the table writes nothing. */
    override fun getPreferredFocusedComponent(): JComponent = rows.table

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row { comment(PluginBundle.message("action.sync.preview.note")) }
        row { cell(rows.scrollPane(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
        row { cell(consequence) }
    }

    private companion object {
        const val WIDTH = 720
        const val HEIGHT = 300
    }
}
