package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.actions.FillMissingTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.actions.sayTranslationIsOff
import com.ibrahimdans.i18n.plugin.ide.dialog.MachineTranslationPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.dialog.fitColumns
import com.ibrahimdans.i18n.plugin.ide.dialog.tableWithDetail
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.translate.MachineTranslationSettings
import com.ibrahimdans.i18n.plugin.translate.PluralTranslationPlan
import com.ibrahimdans.i18n.plugin.translate.SendEstimate
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.tree.PluralCategories
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.of
import com.intellij.CommonBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.table.DefaultTableModel

/**
 * The translation changes as a table — key, locale, change, before, after — with a switch to the
 * locales left behind the reference, the follow-up a review usually asks for. On that view,
 * *Retranslate Lagging…* machine-translates them again ([LaggingRetranslation]).
 *
 * *Copy as Markdown* writes both views for a pull request ([TranslationChangesMarkdown]).
 *
 * When configured modules translate from different locales ([TranslationChanges.references]), a
 * combo picks the reference the lagging locales are compared with: the project's by default, and
 * *Retranslate Lagging…* then works on the modules translating from the one chosen.
 *
 * [dialogTitle] says what the changes are compared with: the working copy by default, a branch
 * when they come from one.
 */
class TranslationChangesDialog(
    private val project: Project,
    private val found: TranslationChanges,
    dialogTitle: String = PluginBundle.message("diff.translation.title"),
) : DialogWrapper(project) {

    private val model = object : DefaultTableModel() {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    internal val table = JBTable(model).apply {
        setShowGrid(false)
        accessibleContext.accessibleName = dialogTitle
    }

    /** The comparison shown: [found], or the same changes against the locale [reference] picks. */
    internal var shown: TranslationChanges = found
        private set

    private val laggingOnly = JBCheckBox()

    /** Shown only when the modules translate from several locales. */
    internal val reference = ComboBox(found.references.toTypedArray()).apply {
        isVisible = found.references.size > 1
        selectedItem = found.referenceLocale
        addActionListener { (selectedItem as? String)?.let { compareWith(it) } }
    }

    /** Shown on the lagging view only: what it lists is what it retranslates. */
    internal val retranslate = JButton(PluginBundle.message("diff.translation.retranslate")).apply {
        addActionListener { LaggingRetranslation.start(project, shown) }
    }

    init {
        title = dialogTitle
        laggingOnly.addActionListener { fill() }
        fill()
        setOKButtonText(CommonBundle.getCloseButtonText())
        init()
    }

    /** Nothing here is accepted or given up: one button, which Enter and Escape press too. */
    override fun createActions(): Array<Action> = arrayOf(okAction)

    /** *Copy as Markdown*, for the description of a pull request: every change, whichever view is shown. */
    override fun createLeftSideActions(): Array<Action> =
        arrayOf(object : DialogWrapperAction(PluginBundle.message("diff.translation.copy.markdown")) {
            override fun doAction(e: ActionEvent?) = CopyPasteManager.getInstance().setContents(StringSelection(markdown()))
        })

    internal fun markdown(): String {
        val config = Settings.getInstance(project).config()
        return TranslationChangesMarkdown.of(shown.changes, shown.lagging, shown.referenceLocale) { namespace, path -> keyOf(config, namespace, path) }
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
        add(JPanel(BorderLayout()).apply {
            add(laggingOnly, BorderLayout.WEST)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(8), 0)).apply {
                add(JBLabel(PluginBundle.message("diff.translation.reference")).apply {
                    labelFor = reference
                    isVisible = reference.isVisible
                })
                add(reference)
                add(retranslate)
            }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(tableWithDetail(table, WIDTH, HEIGHT), BorderLayout.CENTER)
    }

    /** Switches between all the changes and the lagging locales, as the checkbox does. */
    internal fun showLaggingOnly(only: Boolean) {
        laggingOnly.isSelected = only
        fill()
    }

    /**
     * The same changes compared with [locale]: the lagging locales and *Retranslate Lagging…* follow
     * it. Reads the translation files under a modal progress.
     */
    internal fun compareWith(locale: String) {
        if (locale == shown.referenceLocale) return
        shown = ProgressManager.getInstance().runProcessWithProgressSynchronously<TranslationChanges, RuntimeException>(
            { ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.against(project, found.changes, locale) } },
            PluginBundle.message("diff.translation.reference.progress", locale),
            false,
            project
        )
        fill()
    }

    private fun fill() {
        val config = Settings.getInstance(project).config()
        model.setRowCount(0)
        laggingOnly.text = PluginBundle.message("diff.translation.lagging.only", shown.lagging.size)
        laggingOnly.isEnabled = shown.lagging.isNotEmpty()
        if (!laggingOnly.isEnabled) laggingOnly.isSelected = false
        retranslate.toolTipText = PluginBundle.message("diff.translation.retranslate.tooltip", shown.referenceLocale ?: "")
        retranslate.isVisible = laggingOnly.isSelected && shown.lagging.isNotEmpty() && shown.referenceLocale != null
        if (laggingOnly.isSelected) {
            model.setColumnIdentifiers(arrayOf(keyColumn(), localeColumn(), changeColumn()))
            val behind = PluginBundle.message("diff.translation.kind.lagging", shown.referenceLocale ?: "")
            shown.lagging.forEach { model.addRow(arrayOf(keyOf(config, it.namespace, it.path), it.locale, behind)) }
        } else {
            model.setColumnIdentifiers(
                arrayOf(
                    keyColumn(), localeColumn(), changeColumn(),
                    PluginBundle.message("diff.translation.column.before"),
                    PluginBundle.message("diff.translation.column.after")
                )
            )
            shown.changes.forEach {
                model.addRow(arrayOf(keyOf(config, it.namespace, it.path), it.locale, kindOf(it.kind), it.before.orEmpty(), it.after.orEmpty()))
            }
        }
        // Each view brings its own columns.
        fitColumns(table, JBUI.scale(WIDTH))
        if (table.rowCount > 0) table.setRowSelectionInterval(0, 0)
    }

    // Keys stay literal so PluginBundleTest and the IDE can check them against the bundle.
    private fun keyColumn() = PluginBundle.message("diff.translation.column.key")

    private fun localeColumn() = PluginBundle.message("diff.translation.column.locale")

    private fun changeColumn() = PluginBundle.message("diff.translation.column.change")

    private fun kindOf(kind: TranslationChange.Kind) = when (kind) {
        TranslationChange.Kind.ADDED -> PluginBundle.message("diff.translation.kind.added")
        TranslationChange.Kind.REMOVED -> PluginBundle.message("diff.translation.kind.removed")
        TranslationChange.Kind.MODIFIED -> PluginBundle.message("diff.translation.kind.modified")
    }

    companion object {
        private const val WIDTH = 860
        private const val HEIGHT = 500

        /**
         * [path] in [namespace] as the table spells it: `common:menu.home`, the levels joined with the
         * configured key separator — `.` was hard-coded, so a project nesting with `/` read `a.b` here
         * and `a/b` everywhere else.
         */
        internal fun keyOf(config: Config, namespace: String, path: List<String>): String =
            namespace + KeySpelling.NAMESPACE_SEPARATOR + path.fold("") { spelled, segment -> KeySpelling.child(config, spelled, segment) }
    }
}

/**
 * *Retranslate Lagging…*: the keys the reference locale changed and a locale did not follow
 * ([TranslationDiff.lagging]) machine-translated again from the reference text of now, previewed
 * next to the value each one replaces, then written — each one only while it still holds that
 * value — in one command per module, as *Retranslate Stale Translations* does ([MachineFill]).
 *
 * The one way to catch up a stale translation that needs no reviews: the diff itself says what
 * changed. Values are marked to review only where the module keeps reviews (the preview's box,
 * checked and locked there; unchecked elsewhere, as for a fill).
 *
 * Keys go by module ([ModuleSources.owner] of the reference file holding them), each module with
 * its own preview and its own write: a module's files are written from its own sources. A key is
 * proposed only while its reference text is still the one the diff compared: a namesake in
 * another module, or a reference edited since, is left out.
 */
internal object LaggingRetranslation {

    /**
     * The keys to retranslate in one [module] — null for the project as a whole — `locale -> items`,
     * with the module's own [translations]: what it already translates is not sent again.
     */
    data class Batch(
        val module: ModuleConfig?, val itemsByLocale: Map<String, List<MachineFill.Item>>, val notes: Map<String, KeyNote> = emptyMap(),
        val translations: Map<String, Map<String, String>> = emptyMap(), val config: Config = Config(),
    )

    /**
     * What [batchesOf] proposes, and the modules left out of it: each translates from another
     * locale than the reference the comparison took, so the diff cannot say which of their locales
     * lag against it ([TranslationChanges.referenceLocale] is one for the whole comparison).
     */
    data class Plan(val batches: List<Batch>, val otherReference: List<ModuleConfig>)

    /** What one module's preview shows. */
    data class Preview(val module: ModuleConfig?, val proposals: List<MachineFill.Proposal>)

    /** Asks for the engine, then [run]s. From the EDT. */
    fun start(project: Project, found: TranslationChanges) {
        val title = PluginBundle.message("diff.translation.retranslate.title")
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: run {
            sayTranslationIsOff(project, title)
            return
        }
        run(project, found, provider)
    }

    /**
     * The lagging keys of [found] translated by [provider] under a modal progress — it runs from the
     * changes dialog, itself modal — then previewed and written module by module. Its job, cancelled
     * with the progress: cancelling the translation previews nothing and writes nothing.
     *
     * The coroutine keeps the caller's modality: launched from the changes dialog, the progress and
     * the previews show over it, not once it is closed.
     */
    fun run(
        project: Project,
        found: TranslationChanges,
        provider: TranslationProvider,
        translating: (List<Batch>, TranslationProvider, String, ProgressIndicator) -> List<Preview>? = ::translate,
    ): Job? {
        val reference = found.referenceLocale ?: return null
        val title = PluginBundle.message("diff.translation.retranslate.title")
        return PluginCoroutineScope.of(project).launch(ModalityState.current().asContextElement()) {
            val planned = withModalProgress(project, title) { coroutineToIndicator { planOf(project, found) } }
            val estimate = estimateOf(planned.batches, reference, MachineTranslationSettings.getInstance(project).masksLineBreaks())
            if (!withContext(Dispatchers.EDT) { MachineFill.maySend(project, title, estimate) }) return@launch
            val previews = withModalProgress(project, title) {
                coroutineToIndicator { indicator -> translating(planned.batches, provider, reference, indicator) }
            }
            val otherReference = planned.otherReference
            // Null when the user cancelled: nothing is then previewed, nor written.
            val ready = previews ?: return@launch
            withContext(Dispatchers.EDT) {
                if (otherReference.isNotEmpty()) {
                    val names = otherReference.joinToString(", ") { moduleName(it) }
                    Messages.showInfoMessage(project, PluginBundle.message("diff.translation.retranslate.other.reference", reference, names), title)
                }
                if (ready.isEmpty()) {
                    Messages.showInfoMessage(project, PluginBundle.message("diff.translation.retranslate.nothing", reference), title)
                    return@withContext
                }
                ready.forEach { preview -> previewAndWrite(project, preview, reference, several = ready.size > 1) }
            }
        }
    }

    /** What [translate] sends for [batches], a text the project already translates left out. */
    private fun estimateOf(batches: List<Batch>, reference: String, lineBreaks: Boolean): SendEstimate {
        val sent = mutableMapOf<String, List<String>>()
        for (batch in batches) for ((target, items) in batch.itemsByLocale) {
            sent[target] = sent[target].orEmpty() + MachineFill.sentOf(items, batch.translations, reference, target).map { it.sent }
        }
        return SendEstimate.of(sent, lineBreaks)
    }

    /** Each batch translated, in the order given; null when the user cancelled. */
    fun translate(batches: List<Batch>, provider: TranslationProvider, reference: String, indicator: ProgressIndicator?): List<Preview>? =
        batches.map { batch ->
            Preview(batch.module, batch.itemsByLocale.flatMap { (target, items) ->
                indicator?.text = PluginBundle.message("action.fill.progress.locale", target)
                MachineFill.translate(items, provider, reference, target, indicator, batch.translations, batch.config, batch.notes) ?: return null
            })
        }.filter { it.proposals.isNotEmpty() }

    private fun previewAndWrite(project: Project, preview: Preview, reference: String, several: Boolean) {
        val locales = preview.proposals.map { it.locale }.distinct().joinToString(", ")
        val label = if (several && preview.module != null) {
            PluginBundle.message("diff.translation.retranslate.module", locales, moduleName(preview.module))
        } else locales
        val dialog = MachineTranslationPreviewDialog(
            project, label, preview.proposals, listOfNotNull(ReviewLocation.rootOf(project, preview.module))
        )
        if (dialog.showAndGet()) writeChecked(project, preview, reference, dialog)
    }

    /**
     * What [dialog] keeps of [preview], written in one command: a replaced value only while it is
     * still the one previewed, marked to review with its [reference] source only when the box is checked.
     */
    fun writeChecked(project: Project, preview: Preview, reference: String, dialog: MachineTranslationPreviewDialog) {
        val marks = ReviewLocation.rootOf(project, preview.module)?.let { root ->
            dialog.reviewOrigins()?.let { MachineFill.ReviewMarks(root, it, MachineFill.reviewSourcesOf(preview.proposals, reference)) }
        }
        MachineFill.write(
            project, preview.module, dialog.acceptedByLocale(), marks, MachineFill.replacedOf(preview.proposals),
            PluginBundle.message("diff.translation.retranslate.command")
        )
    }

    private fun moduleName(module: ModuleConfig) = module.name.ifBlank { module.rootDirectory }

    /** [planOf]'s batches. */
    fun batchesOf(project: Project, found: TranslationChanges): List<Batch> = planOf(project, found).batches

    /**
     * [found]'s lagging keys by module, each with what to translate per locale. With fewer than two
     * modules the project is one scope, as *Fill Missing Translations* takes it. Reads the
     * translation files: not on the EDT for a real project.
     *
     * The lagging keys were found against one reference, the project's unless the dialog picked
     * another: a configured module whose own reference ([LocalTranslationChanges.referenceOf]) is
     * another one is left out and named in [Plan.otherReference], whether or not it holds a file in
     * that reference — retranslating it would overwrite its source locale from a translation.
     */
    fun planOf(project: Project, found: TranslationChanges): Plan {
        val reference = found.referenceLocale ?: return Plan(emptyList(), emptyList())
        if (found.lagging.isEmpty()) return Plan(emptyList(), emptyList())
        val config = Settings.getInstance(project).config()
        val modules = config.modules.filter { it.rootDirectory.isNotBlank() }
        // Every configured module, not only those holding a lagging key: one with no file in the project's reference is named too.
        val otherReference = if (modules.size < 2) emptyList() else modules.filter { LocalTranslationChanges.referenceOf(project, it, config) != reference }
        val scopes: List<ModuleConfig?> = if (modules.size < 2) listOf(null)
        else ownersOf(project, found, reference, modules, config).filter { it !in otherReference }
        // The reference text each lagging key had after the change: a module holding another one is not where it changed.
        val changed = found.changes
            .filter { it.locale == reference && it.kind != TranslationChange.Kind.REMOVED }
            .associate { (it.namespace to it.path) to it.after.orEmpty() }
        val batches = scopes.mapNotNull { module ->
            val translations = TranslationDataLoader.loadAllTranslations(project, module)
            val items = itemsOf(found.lagging, changed, translations, reference, config)
            if (items.isEmpty()) null else Batch(module, items, KeyNotes.spelled(project, module), translations, config)
        }
        return Plan(batches, otherReference)
    }

    /**
     * The modules owning a [reference] file of a namespace some key lags in — null among them for a
     * file no module holds.
     */
    private fun ownersOf(
        project: Project, found: TranslationChanges, reference: String, modules: List<ModuleConfig>, config: Config,
    ): List<ModuleConfig?> {
        val namespaces = found.lagging.mapTo(HashSet()) { it.namespace }
        val defaultNamespace = config.defaultNamespaces().first()
        val basePath = project.basePath ?: ""
        return ReadAction.compute<List<ModuleConfig?>, RuntimeException> {
            project.service<LocalizationSourceService>().findAllSources(project)
                .filter { TranslationDataLoader.isOfLocale(it, reference) }
                .filter { TranslationDataLoader.extractNamespace(it, defaultNamespace) in namespaces }
                .mapNotNull { source -> (source.tree?.value() ?: source.host)?.containingFile?.virtualFile }
                .map { file -> ModuleSources.owner(modules, ModuleSources.FilePath.of(file, basePath)) }
                .distinct()
        }
    }

    /**
     * What to translate again in [translations] (`key -> locale -> value`, one module's) for each
     * locale of [lagging], `locale -> items` sorted by key: each lagging key whose [reference] text is
     * still the one [changed] records (`(namespace, path) -> text after the change`), with the value
     * it replaces as [MachineFill.Item.current] — none for a key the locale lacks, which is filled.
     *
     * A plural form brings its whole group: every form the target language needs, from the source
     * form of its category or, for review, from `other` — [TranslationDiff.lagging] already left out
     * a group the locale followed through any of its forms. An ICU plural is rebuilt with the target's
     * branches ([MachineFill.itemOf]); one inside a plural group is listed, not translated.
     */
    fun itemsOf(
        lagging: List<LaggingLocale>,
        changed: Map<Pair<String, List<String>>, String>,
        translations: Map<String, Map<String, String>>,
        reference: String,
        config: Config,
    ): Map<String, List<MachineFill.Item>> {
        val defaultNamespaces = config.defaultNamespaces()
        val icu = PluginBundle.message("action.fill.icu")
        val byLocale = mutableMapOf<String, MutableMap<String, MachineFill.Item>>()
        for (entry in lagging) {
            if (entry.locale == reference) continue
            val expected = changed[entry.namespace to entry.path]?.takeIf { it.isNotBlank() } ?: continue
            val key = keyOf(entry.namespace, entry.path, defaultNamespaces, config)
            val values = translations[key] ?: continue
            if (values[reference] != expected) continue
            val items = byLocale.getOrPut(entry.locale) { sortedMapOf<String, MachineFill.Item>() }
            val form = TranslationDialog.pluralFormOf(key, config.keySeparator, CLDR_SUFFIX_SEPARATOR)
            if (form == null || form.second !in translations) {
                val current = values[entry.locale]?.takeIf { it.isNotEmpty() }
                items[key] = MachineFill.itemOf(key, expected, entry.locale, current)
                continue
            }
            val otherKey = form.second
            val base = otherKey.removeSuffix(PluralCategories.OTHER)
            val group = PluralCategories.ALL.associateWith { base + it }.filterValues { it in translations }
            val sourceForms = group.mapNotNull { (category, k) -> translations.getValue(k)[reference]?.let { category to it } }.toMap()
            val existing = group.mapNotNull { (category, k) ->
                translations.getValue(k)[entry.locale]?.takeIf { it.isNotEmpty() }?.let { category to it }
            }.toMap()
            when (val plan = PluralTranslationPlan.of(sourceForms, entry.locale, ordinal = PluralTranslationPlan.isOrdinalGroup(otherKey))) {
                PluralTranslationPlan.Plan.IcuPlural ->
                    items[otherKey] = MachineFill.Item(otherKey, sourceForms[PluralCategories.OTHER].orEmpty(), skipped = icu, current = existing[PluralCategories.OTHER])
                is PluralTranslationPlan.Plan.Forms -> plan.forms.forEach { planned ->
                    val formKey = base + planned.category
                    items[formKey] = MachineFill.Item(formKey, planned.source, planned.needsReview, current = existing[planned.category])
                }
            }
        }
        return byLocale.mapValues { it.value.values.toList() }.filterValues { it.isNotEmpty() }
    }

    /** [path] in [namespace] as the table spells it: `common:menu.home`, no prefix in a default namespace. */
    private fun keyOf(namespace: String, path: List<String>, defaultNamespaces: List<String>, config: Config): String {
        val prefix = if (namespace in defaultNamespaces) "" else namespace + KeySpelling.NAMESPACE_SEPARATOR
        return prefix + path.fold("") { spelled, segment -> KeySpelling.child(config, spelled, segment) }
    }

    /** Between a base and its CLDR category in i18next's flat convention, as [MachineFill] reads it. */
    private const val CLDR_SUFFIX_SEPARATOR = "_"
}
