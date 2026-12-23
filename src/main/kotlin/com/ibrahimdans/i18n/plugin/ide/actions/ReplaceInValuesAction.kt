package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.edit.ValueReplacement
import com.ibrahimdans.i18n.plugin.ide.dialog.CheckedRows
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

/**
 * *Replace in Translation Values*: a text replaced in the values of one locale or of all, after a preview
 * of each value before and after. The IDE's own *Replace in Files* reaches keys, variables and code too;
 * here the keys are never touched, nor what the application reads in a value ([ValueReplacement]).
 */
class ReplaceInValuesAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val title = PluginBundle.message("action.replace.title")
        val module = (chooseModuleScope(project, title) ?: return).config
        val translations = ProgressManager.getInstance().runProcessWithProgressSynchronously<Map<String, Map<String, String>>, RuntimeException>(
            { ReadAction.compute<Map<String, Map<String, String>>, RuntimeException> { TranslationDataLoader.loadAllTranslations(project, module) } },
            title, true, project
        )
        val dialog = ReplaceInValuesDialog(project, translations.values.flatMap { it.keys }.distinct().sorted())
        if (!dialog.showAndGet()) return
        val changes = changesOf(translations, dialog.locale, dialog.replacement())
        if (changes.isEmpty()) {
            PluginNotifications.notify(project, PluginBundle.message("action.replace.nothing", dialog.searched), title = title)
            return
        }
        val preview = ReplaceInValuesPreview(project, changes)
        if (preview.showAndGet()) write(project, module, preview.selected())
    }

    /** One value of [key] in [locale], [before] the replacement and [after] it. */
    internal data class Change(val key: String, val locale: String, val before: String, val after: String)

    internal companion object {
        /** What [replacement] changes in [translations] (`key -> locale -> value`), in [locale] or in all of them when null, sorted. */
        fun changesOf(translations: Map<String, Map<String, String>>, locale: String?, replacement: ValueReplacement): List<Change> =
            translations.toSortedMap().flatMap { (key, values) ->
                values.toSortedMap().filterKeys { locale == null || it == locale }.mapNotNull { (inLocale, before) ->
                    replacement.replaceIn(before)?.let { Change(key, inLocale, before, it) }
                }
            }

        /** Writes [changes] in one command; a value edited since the preview is left as it is. */
        fun write(project: Project, module: ModuleConfig?, changes: List<Change>) {
            fun byLocale(value: (Change) -> String) = changes.groupBy { it.locale }.mapValues { (_, inLocale) -> inLocale.associate { it.key to value(it) } }
            MachineFill.write(project, module, byLocale { it.after }, replaced = byLocale { it.before }, command = PluginBundle.message("action.replace.command"))
        }
    }
}

/** What to replace, by what, and in which locale. */
internal class ReplaceInValuesDialog(project: Project, locales: List<String>) : DialogWrapper(project) {

    internal val searchField = JBTextField()
    internal val replacementField = JBTextField()
    internal val localeBox = ComboBox((listOf(PluginBundle.message("action.fill.target.all")) + locales).toTypedArray())
    private val matchCase = JBCheckBox(PluginBundle.message("action.replace.matchCase"))
    private val wholeWords = JBCheckBox(PluginBundle.message("action.replace.wholeWords"))

    val searched: String get() = searchField.text

    /** The locale chosen, null for all of them. */
    val locale: String? get() = (localeBox.selectedItem as? String)?.takeIf { localeBox.selectedIndex > 0 }

    init {
        title = PluginBundle.message("action.replace.title")
        setOKButtonText(PluginBundle.message("action.replace.preview"))
        init()
        isOKActionEnabled = false
        searchField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                isOKActionEnabled = searchField.text.isNotEmpty()
            }
        })
    }

    fun replacement() = ValueReplacement(searchField.text, replacementField.text, matchCase.isSelected, wholeWords.isSelected)

    override fun getPreferredFocusedComponent(): JComponent = searchField

    override fun createCenterPanel(): JComponent = panel {
        row(PluginBundle.message("action.replace.search")) { cell(searchField).align(AlignX.FILL).resizableColumn() }
        row(PluginBundle.message("action.replace.replacement")) { cell(replacementField).align(AlignX.FILL).resizableColumn() }
        row(PluginBundle.message("action.replace.locale")) { cell(localeBox) }
        row("") {
            cell(matchCase)
            cell(wholeWords)
        }
        row { comment(PluginBundle.message("action.replace.comment")) }
    }
}

/** Every value before and after, checked at first; unchecking one leaves it as it is. */
internal class ReplaceInValuesPreview(project: Project, private val changes: List<ReplaceInValuesAction.Change>) : DialogWrapper(project) {

    private val rows = CheckedRows(
        listOf("action.fill.column.key", "action.fill.column.locale", "action.replace.column.before", "action.replace.column.after").map { PluginBundle.message(it) },
        changes.map { listOf(it.key, it.locale, it.before, it.after) },
        accessibleName = PluginBundle.message("action.replace.title"),
        headline = { checked, total -> PluginBundle.message("action.replace.selected", checked, total) },
        onChange = ::refresh,
    )

    init {
        title = PluginBundle.message("action.replace.title")
        init()
        refresh()
    }

    fun selected(): List<ReplaceInValuesAction.Change> = rows.checked().map(changes::get)

    /** Checks or unchecks every row. */
    fun check(checked: Boolean) = rows.check(checked)

    private fun refresh() {
        val count = rows.checked().size
        setOKButtonText(PluginBundle.message("action.replace.ok", count))
        isOKActionEnabled = count > 0
    }

    override fun getPreferredFocusedComponent(): JComponent = rows.table

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row { cell(rows.scrollPane(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
    }

    private companion object {
        const val WIDTH = 860
        const val HEIGHT = 340
    }
}
