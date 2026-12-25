package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.check.BundleImportPlan
import com.ibrahimdans.i18n.plugin.check.BundleNewLocale
import com.ibrahimdans.i18n.plugin.check.BundleRename
import com.ibrahimdans.i18n.plugin.ide.dialog.fitColumns
import com.ibrahimdans.i18n.plugin.ide.dialog.tableWithDetail
import com.ibrahimdans.i18n.plugin.mcp.KeyMaintenanceTools
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportPlan
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.GridLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.table.AbstractTableModel

/**
 * The import of an export once checked: a preview where each change is chosen — a group at once or row by row —
 * then the keys renamed (Shift+F6's rename: translation files and code), the files of new languages created, and
 * the values written. A value [conflicts] names was changed in the project after the export: it starts unchosen.
 */
internal object BundleImport {

    /** Shows the preview of [plan]; false when cancelled. Runs the writes once confirmed. */
    suspend fun previewAndApply(project: Project, plan: BundleImportPlan, scope: ModuleScope, conflicts: Map<Pair<String, String>, String> = emptyMap()): Boolean {
        val chosen = withContext(Dispatchers.EDT) {
            val dialog = BundleImportDialog(project, plan, conflicts)
            if (dialog.showAndGet()) dialog.chosen() else null
        } ?: return false
        apply(project, chosen, scope)
        return true
    }

    /** What the preview leaves chosen. */
    internal data class Choice(
        val values: List<ImportEntry>,
        val renames: List<BundleRename>,
        val newLocales: List<BundleNewLocale>,
    )

    /** One line of the preview: a value to write, or a key to rename, in its [group]. */
    internal class Row(val group: String, val entry: ImportEntry?, val rename: BundleRename?, val conflict: String?, var chosen: Boolean)

    /** The rows of [plan], grouped as the preview shows them; a value in [conflicts] starts unchosen. */
    internal fun rowsOf(plan: BundleImportPlan, conflicts: Map<Pair<String, String>, String>): List<Row> = buildList {
        fun values(group: String, entries: List<ImportEntry>) = entries.forEach { entry ->
            val conflict = conflicts[entry.key to entry.locale]
            add(Row(group, entry, null, conflict, chosen = conflict == null))
        }
        values(PluginBundle.message("action.bundle.import.group.updates"), plan.updates)
        values(PluginBundle.message("action.bundle.import.group.sources"), plan.sourceChanges)
        plan.renames.forEach { add(Row(PluginBundle.message("action.bundle.import.group.renames"), null, it, null, chosen = true)) }
        values(PluginBundle.message("action.bundle.import.group.new"), plan.newKeys)
        plan.newLocales.forEach { values(PluginBundle.message("action.bundle.import.group.locale", it.locale), it.values) }
    }

    /**
     * What [rows] leave chosen. A new key or a rename left out takes its values in a new language with it:
     * they would create the key there alone.
     */
    internal fun choiceOf(plan: BundleImportPlan, rows: List<Row>): Choice {
        val chosenRenames = rows.filter { it.chosen }.mapNotNull { it.rename }
        val leftOutKeys = plan.renames.map { it.to }.toSet() - chosenRenames.map { it.to }.toSet() +
            plan.newKeys.map { it.key }.toSet() - rows.filter { it.chosen }.mapNotNull { it.entry }.filter { it in plan.newKeys }.map { it.key }.toSet()
        val chosenValues = rows.filter { it.chosen }.mapNotNull { it.entry }.filter { it.key !in leftOutKeys }.toSet()
        val values = (plan.updates + plan.sourceChanges + plan.newKeys).filter { it in chosenValues } +
            chosenRenames.flatMap { it.values }
        val newLocales = plan.newLocales.map { locale -> locale.copy(values = locale.values.filter { it in chosenValues }) }.filter { it.values.isNotEmpty() }
        return Choice(values, chosenRenames, newLocales)
    }

    /**
     * Renames first, so that the values of a renamed key are written under its new name; a rename refused (another
     * level or namespace, a name taken) creates the new key instead, its old one left for the unused-key inspection.
     * Then the files of the new languages, then every value in one command.
     */
    internal suspend fun apply(project: Project, choice: Choice, scope: ModuleScope) {
        val done = mutableListOf<String>()
        val tools = KeyMaintenanceTools(project)
        val moduleName = scope.config?.let { it.name.ifBlank { it.rootDirectory } }
        val created = mutableListOf<ImportEntry>()
        var renamed = 0
        for (rename in choice.renames) {
            try {
                val plan = readAction { tools.planRename(moduleName, rename.from, rename.to) }
                withContext(Dispatchers.EDT) { tools.applyRename(plan) }
                renamed++
            } catch (refused: TranslationAgentTools.Refused) {
                val reference = readAction { com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader.loadAllTranslations(project, scope.config)[rename.from] }.orEmpty()
                // Created with every value the old key holds, then the export's on top: no locale is left without one.
                created += reference.map { (locale, value) -> ImportEntry(rename.to, locale, value, null) }
                    .filter { kept -> rename.values.none { it.locale == kept.locale } }
                done += PluginBundle.message("action.bundle.import.done.renameRefused", rename.from, rename.to, refused.message.orEmpty())
            }
        }
        if (renamed > 0) done += PluginBundle.message("action.bundle.import.done.renamed", renamed)
        for (locale in choice.newLocales) {
            val files = readAction { GeneratePseudoLocaleAction.emptyLocaleFiles(project, scope.config, locale.locale) }
            val written = withContext(Dispatchers.EDT) {
                GeneratePseudoLocaleAction.write(project, files, PluginBundle.message("action.import.command"), keepExisting = true)
            }
            if (written.isNotEmpty()) done += PluginBundle.message("action.bundle.import.done.locale", locale.locale, written.size)
        }
        val values = created + choice.values + choice.newLocales.flatMap { it.values }
        ImportTranslationsAction.applyPlan(project, ImportPlan(values, emptyList(), emptyList()), scope, done)
    }
}

/** The preview: a check box per group above the table, one per row in it. */
private class BundleImportDialog(
    project: Project,
    private val plan: BundleImportPlan,
    conflicts: Map<Pair<String, String>, String>,
) : DialogWrapper(project) {

    private val rows = BundleImport.rowsOf(plan, conflicts)
    private val groups = rows.map { it.group }.distinct()
    private val groupBoxes = groups.associateWith { group ->
        JBCheckBox(PluginBundle.message("action.bundle.import.group.count", group, rows.count { it.group == group }))
    }

    private val model = object : AbstractTableModel() {
        private val columns = listOf(
            "", PluginBundle.message("action.import.preview.column.action"), PluginBundle.message("action.import.preview.column.key"),
            PluginBundle.message("action.import.preview.column.locale"), PluginBundle.message("action.import.preview.column.current"),
            PluginBundle.message("action.import.preview.column.value"),
        )

        override fun getRowCount() = rows.size
        override fun getColumnCount() = columns.size
        override fun getColumnName(column: Int) = columns[column]
        override fun getColumnClass(column: Int) = if (column == 0) java.lang.Boolean::class.java else String::class.java
        override fun isCellEditable(row: Int, column: Int) = column == 0

        override fun getValueAt(index: Int, column: Int): Any {
            val row = rows[index]
            val rename = row.rename
            return when (column) {
                0 -> row.chosen
                1 -> row.group
                2 -> rename?.let { "${it.from} → ${it.to}" } ?: row.entry?.key.orEmpty()
                3 -> row.entry?.locale.orEmpty()
                4 -> row.conflict?.let { "${row.entry?.current.orEmpty()}  ⚠ $it" } ?: row.entry?.current.orEmpty()
                else -> row.entry?.value.orEmpty()
            }
        }

        override fun setValueAt(value: Any?, index: Int, column: Int) {
            rows[index].chosen = value == true
            fireTableCellUpdated(index, column)
            syncGroupBoxes()
            updateOk()
        }
    }

    init {
        title = PluginBundle.message("action.bundle.import.title", plan.size)
        setOKButtonText(PluginBundle.message("action.import.preview.ok"))
        groupBoxes.forEach { (group, box) ->
            box.addActionListener {
                rows.filter { it.group == group }.forEach { it.chosen = box.isSelected }
                // Not the whole table: the selection, and the row told below, would go.
                model.fireTableRowsUpdated(0, rows.lastIndex)
                updateOk()
            }
        }
        syncGroupBoxes()
        init()
        updateOk()
    }

    fun chosen(): BundleImport.Choice = BundleImport.choiceOf(plan, rows)

    private fun syncGroupBoxes() = groupBoxes.forEach { (group, box) -> box.isSelected = rows.filter { it.group == group }.all { it.chosen } }

    private fun updateOk() {
        isOKActionEnabled = rows.any { it.chosen }
    }

    override fun createCenterPanel(): JComponent {
        val table = JBTable(model).apply {
            setShowGrid(false)
            accessibleContext.accessibleName = title
            columnModel.getColumn(0).apply { maxWidth = JBUI.scale(32) }
        }
        fitColumns(table, first = 1)
        val boxes = JPanel(GridLayout(0, 2, JBUI.scale(12), 0)).apply { groupBoxes.values.forEach(::add) }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(boxes, BorderLayout.NORTH)
            add(tableWithDetail(table, WIDTH, HEIGHT, first = 1), BorderLayout.CENTER)
            val notes = buildList {
                if (rows.any { it.conflict != null }) add(PluginBundle.message("action.bundle.import.note.conflicts"))
                if (plan.renames.isNotEmpty()) add(PluginBundle.message("action.bundle.import.note.renames"))
                if (plan.ignoredColumns.isNotEmpty()) add(PluginBundle.message("action.import.preview.note.columns", plan.ignoredColumns.joinToString(", ")))
            }
            if (notes.isNotEmpty()) add(JBLabel("<html>${notes.joinToString("<br>")}</html>"), BorderLayout.SOUTH)
        }
    }

    private companion object {
        const val WIDTH = 1000
        const val HEIGHT = 500
    }
}
