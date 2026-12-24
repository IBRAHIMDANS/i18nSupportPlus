package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.check.BundleProblem
import com.ibrahimdans.i18n.plugin.check.BundleProblemKind
import com.ibrahimdans.i18n.plugin.check.BundleReport
import com.ibrahimdans.i18n.plugin.check.TranslationBundleCheck
import com.ibrahimdans.i18n.plugin.check.ValueCheck
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColorUtil
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.TableSpeedSearch
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.io.IOException
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.RowFilter
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.DefaultTableModel
import javax.swing.table.TableRowSorter

/**
 * The problems of an export, shown in a tab of the I18n tool window ([BundleReportContent]): a tab per kind
 * with its count, a locale filter when the export holds several, the selected problem in full below the table,
 * its variables that differ in red. From there: open a key in the project's reference file (double click,
 * Enter or the link of the detail), hand the rows shown to the translators as Markdown or CSV, import the
 * values without a problem. Docked rather than a window of its own: it stays beside the code being fixed.
 *
 * Its host sets [onImported], run once an import is confirmed (the report no longer describes the project), and
 * [moveTo], the button that moves it between the tool window and a window of its own.
 */
internal class BundleReportPanel(
    private val project: Project,
    private val checked: CheckedBundle,
    private val scope: ModuleScope,
) : JPanel(BorderLayout(0, JBUI.scale(6))) {

    private val report = checked.report

    /** The kinds the tabs show, null for every problem; in the order of the report. */
    private val tabKinds: List<BundleProblemKind?> = listOf(null) + report.problems.map { it.kind }.distinct()
    private val tabs = JBTabbedPane()
    private val exportedLocales = report.problems.flatMap { it.locales }.distinct().sorted()
    private val locales = ComboBox((listOf(null) + exportedLocales).toTypedArray<String?>())
    private val showsLocale = exportedLocales.size > 1

    /** Icon, key, then the locale when there are several, source and translation: the rest is in the detail. */
    private val model = object : DefaultTableModel(columnNames().toTypedArray(), 0) {
        override fun isCellEditable(row: Int, column: Int) = false
    }
    private val table = JBTable(model)
    private val sorter = TableRowSorter(model)
    private val detail = JEditorPane().apply {
        editorKit = HTMLEditorKitBuilder.simple()
        isEditable = false
        border = JBUI.Borders.empty(8)
        // Its own default is white, in a dark theme too.
        background = JBColor.PanelBackground
        accessibleContext.accessibleName = PluginBundle.message("action.bundle.detail.name")
    }
    private val openKey = JBLabel(PluginBundle.message("action.bundle.detail.open")).apply { icon = AllIcons.Actions.EditSource }

    private val title = PluginBundle.message("action.bundle.title")

    var onImported: () -> Unit = {}

    private var onMove: () -> Unit = {}
    private val moveButton = JButton().apply {
        isVisible = false
        addActionListener { onMove() }
    }

    /** Shows the button that moves the report to its other host, labelled [text]. */
    fun moveTo(text: String, icon: Icon, action: () -> Unit) {
        onMove = action
        moveButton.text = text
        moveButton.icon = icon
        moveButton.isVisible = true
    }

    init {
        layOut()
    }

    /** The report on the rows the tab and the locale leave. */
    internal fun shown(): BundleReport = report.copy(problems = report.problems.filter(::isShown))

    internal fun filter(kind: BundleProblemKind?, locale: String?) {
        tabs.selectedIndex = tabKinds.indexOf(kind)
        locales.selectedItem = locale
    }

    private fun selectedKind(): BundleProblemKind? = tabKinds.getOrNull(tabs.selectedIndex)

    private fun inLocale(problem: BundleProblem) = locales.selectedItem == null || locales.selectedItem in problem.locales

    private fun isShown(problem: BundleProblem): Boolean =
        (selectedKind() == null || problem.kind == selectedKind()) && inLocale(problem)

    private fun columnNames(): List<String> = buildList {
        add("")
        add(CoreMessages.message("bundle.column.key"))
        if (showsLocale) add(CoreMessages.message("bundle.column.locale"))
        add(CoreMessages.message("bundle.column.source"))
        add(CoreMessages.message("bundle.column.value"))
    }

    private fun rowOf(problem: BundleProblem): Array<Any> = buildList<Any> {
        add(problem.kind)
        add(problem.key)
        if (showsLocale) add(problem.locale)
        add(problem.source)
        add(problem.value)
    }.toTypedArray()

    // ── Actions ──────────────────────────────────────────────────────────────

    /** The preview of the import opens first: nothing is written before it is confirmed. */
    private fun importValues() {
        PluginCoroutineScope.of(project).launch {
            if (BundleImport.previewAndApply(project, checked.importable, scope, checked.conflicts)) {
                withContext(Dispatchers.EDT) { onImported() }
            }
        }
    }

    private fun importButton() = JButton(PluginBundle.message("action.bundle.import", checked.importable.size)).apply {
        isEnabled = checked.importable.size > 0
        addActionListener { importValues() }
    }

    private fun exportButton(): JButton = JButton(PluginBundle.message("action.bundle.export")).apply {
        addActionListener {
            JPopupMenu().apply {
                add(JMenuItem(PluginBundle.message("action.bundle.copy"))).addActionListener {
                    CopyPasteManager.getInstance().setContents(StringSelection(shown().toMarkdown()))
                }
                add(JMenuItem(PluginBundle.message("action.bundle.save"))).addActionListener { save() }
            }.show(this, 0, height)
        }
    }

    private fun save() {
        val descriptor = FileSaverDescriptor(
            PluginBundle.message("action.bundle.save.title"), PluginBundle.message("action.bundle.save.description"), "csv",
        )
        val file = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(null as VirtualFile?, "translation-check.csv")?.file ?: return
        try {
            // With a byte order mark: without one, Excel reads the accents of a UTF-8 CSV wrong.
            file.writeText("\uFEFF" + shown().toCsv())
        } catch (ex: IOException) {
            Messages.showErrorDialog(project, ex.message.orEmpty(), title)
        }
    }

    private fun selectedProblem(): BundleProblem? =
        table.selectedRow.takeIf { it >= 0 }?.let { report.problems[table.convertRowIndexToModel(it)] }

    /** Opens the selected key in the reference locale's file, under its project name when renamed; a new key is in no file yet. */
    private fun openSelectedKey() {
        val problem = selectedProblem()?.takeIf { it.kind != BundleProblemKind.NEW } ?: return
        val key = problem.previousKey ?: problem.key
        PluginCoroutineScope.of(project).launch {
            val (file, offset) = readAction { TableViewModel().locate(project, key, report.reference, scope.config) } ?: return@launch
            withContext(Dispatchers.EDT) { OpenFileDescriptor(project, file, offset).navigate(true) }
        }
    }

    // ── Layout ───────────────────────────────────────────────────────────────

    private fun layOut() {
        report.problems.forEach { model.addRow(rowOf(it)) }
        sorter.rowFilter = object : RowFilter<DefaultTableModel, Int>() {
            override fun include(entry: Entry<out DefaultTableModel, out Int>) = isShown(report.problems[entry.identifier])
        }
        table.rowSorter = sorter
        table.setShowGrid(false)
        table.emptyText.text = PluginBundle.message("action.bundle.noProblem", report.locales.joinToString(", "))
        table.columnModel.getColumn(0).apply {
            cellRenderer = KindRenderer()
            preferredWidth = JBUI.scale(28)
            maxWidth = JBUI.scale(28)
        }
        val widths = if (showsLocale) listOf(300, 70, 280, 280) else listOf(320, 300, 300)
        widths.forEachIndexed { index, width -> table.columnModel.getColumn(index + 1).preferredWidth = JBUI.scale(width) }
        TableSpeedSearch.installOn(table)
        table.selectionModel.addListSelectionListener { showDetail() }

        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                openSelectedKey()
                return true
            }
        }.installOn(table)
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), OPEN_KEY)
        table.actionMap.put(OPEN_KEY, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = openSelectedKey()
        })
        openKey.cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
        openKey.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = openSelectedKey()
        })

        val splitter = JBSplitter(true, 0.6f).apply {
            firstComponent = JBScrollPane(table)
            secondComponent = JPanel(BorderLayout()).apply {
                add(JBScrollPane(detail), BorderLayout.CENTER)
                add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(openKey) }, BorderLayout.SOUTH)
            }
        }
        // Docked at the bottom, the panel is wide and low: the detail goes beside the table rather than below it.
        splitter.addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) {
                val vertical = splitter.height * 3 > splitter.width
                if (splitter.orientation != vertical) splitter.orientation = vertical
            }
        })
        // One table for every tab: it moves into the tab selected.
        tabKinds.forEach { tabs.addTab("", JPanel(BorderLayout())) }
        tabs.addChangeListener {
            (tabs.selectedComponent as? JPanel)?.add(splitter, BorderLayout.CENTER)
            sorter.sort()
            selectFirstRow()
        }
        (tabs.getComponentAt(0) as JPanel).add(splitter, BorderLayout.CENTER)
        updateTabTitles()

        locales.renderer = textListCellRenderer { it ?: PluginBundle.message("action.bundle.filter.locales") }
        locales.addActionListener {
            updateTabTitles()
            sorter.sort()
            selectFirstRow()
        }

        val notes = buildList {
            if (checked.importable.ignoredColumns.isNotEmpty())
                add(PluginBundle.message("action.bundle.note.locales", checked.importable.ignoredColumns.joinToString(", ")))
            if (report.unread.isNotEmpty()) add(CoreMessages.message("bundle.report.unread", report.unread.joinToString(", ")))
        }
        selectFirstRow()
        // The actions first, where a docked panel's eye starts; the filter at the other end.
        val bar = JPanel(BorderLayout()).apply {
            add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
                add(importButton())
                add(exportButton())
            }, BorderLayout.WEST)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(6), 0)).apply {
                if (showsLocale) add(locales)
                add(moveButton)
            }, BorderLayout.EAST)
        }
        border = JBUI.Borders.empty(6)
        add(bar, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)
        if (notes.isNotEmpty()) add(JBLabel("<html>${notes.joinToString("<br>") { StringUtil.escapeXmlEntities(it) }}</html>"), BorderLayout.SOUTH)
    }

    /** The component to focus when the tab is shown. */
    internal val focusTarget: JComponent get() = table

    /** Each tab's kind with the count of its problems in the locale chosen. */
    private fun updateTabTitles() {
        tabKinds.forEachIndexed { index, kind ->
            val count = report.problems.count { (kind == null || it.kind == kind) && inLocale(it) }
            val name = kind?.label ?: PluginBundle.message("action.bundle.tab.all")
            tabs.setTitleAt(index, "$name  $count")
            tabs.setIconAt(index, kind?.let(::iconOf))
        }
    }

    private fun selectFirstRow() {
        if (table.rowCount > 0) table.setRowSelectionInterval(0, 0) else showDetail()
    }

    /** The selected problem in full: no cell cuts it. The variables one side lacks are in red. */
    private fun showDetail() {
        val problem = selectedProblem()
        openKey.isVisible = problem != null && problem.kind != BundleProblemKind.NEW
        detail.text = if (problem == null) "" else buildString {
            val sourceVariables = TranslationBundleCheck.variablesOf(problem.source)
            val valueVariables = TranslationBundleCheck.variablesOf(problem.value)
            append("<html><body><b>").append(escape(problem.kind.label)).append("</b> · ").append(escape(problem.locale))
            append("<br><code>").append(escape(problem.key)).append("</code><br><br>")
            row(CoreMessages.message("bundle.column.source"), problem.source, sourceVariables - valueVariables + ValueCheck.lostVariables(problem.value, problem.source))
            row(CoreMessages.message("bundle.column.value"), problem.value, valueVariables - sourceVariables)
            if (problem.detail.isNotEmpty()) row(CoreMessages.message("bundle.column.detail"), problem.detail, emptySet())
            append("</body></html>")
        }
        detail.caretPosition = 0
    }

    private fun StringBuilder.row(label: String, text: String, differing: Set<String>) {
        append("<b>").append(escape(label)).append("</b><br>")
        var html = escape(text).replace("\n", "<br>")
        for (variable in differing) {
            html = html.replace(escape(variable), "<span style='color:$errorColor'><b>${escape(variable)}</b></span>")
        }
        append(html.ifEmpty { "—" }).append("<br><br>")
    }

    private fun escape(text: String) = StringUtil.escapeXmlEntities(text)

    // A getter: read while the panel lays itself out, before the properties below the constructor are set.
    private val errorColor get() = "#" + ColorUtil.toHex(NamedColorUtil.getErrorForeground())

    /** The kind's icon, its name as tooltip. */
    private class KindRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(table: JTable, value: Any?, selected: Boolean, focused: Boolean, row: Int, column: Int): Component {
            super.getTableCellRendererComponent(table, null, selected, false, row, column)
            val kind = value as? BundleProblemKind
            icon = kind?.let(::iconOf)
            toolTipText = kind?.label
            horizontalAlignment = CENTER
            return this
        }
    }

    private companion object {
        const val OPEN_KEY = "i18n.openKey"

        /** An error stops a translation from working, a warning is likely wrong, an information is to look at. */
        fun iconOf(kind: BundleProblemKind): Icon = when (kind) {
            BundleProblemKind.MISSING, BundleProblemKind.VARIABLES -> AllIcons.General.Error
            BundleProblemKind.PLURALS, BundleProblemKind.UNTRANSLATED -> AllIcons.General.Warning
            BundleProblemKind.SOURCE_CHANGED -> AllIcons.Actions.Edit
            BundleProblemKind.RENAMED -> AllIcons.Actions.Replace
            BundleProblemKind.NEW -> AllIcons.General.Add
            BundleProblemKind.TO_REVIEW -> AllIcons.General.Information
        }
    }
}
