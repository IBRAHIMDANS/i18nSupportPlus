package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.actions.BundleReportContent
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.browser.BrowserKeyOpener
import com.ibrahimdans.i18n.plugin.ide.browser.RuntimeMissingKey
import com.ibrahimdans.i18n.plugin.ide.browser.RuntimeMissingKeys
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.dialog.fitColumns
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColoredTableCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.intellij.ui.table.JBTable
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.ListTableModel
import org.jetbrains.concurrency.CancellablePromise
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel

/**
 * The tab of the tool window listing the keys the running application misses. It is there only while
 * there are some: a project whose application reports nothing never sees it.
 */
internal class RuntimeMissingKeysTab(
    private val project: Project,
    private val manager: ContentManager,
    private val parent: Disposable,
    onCreated: () -> Unit,
) {

    private val panel = RuntimeMissingKeysPanel(project, onCreated = {
        onCreated()
        refresh()
    })

    /** Looks for the keys still missing in the background, then shows them. Callable from any thread. */
    fun refresh(): CancellablePromise<List<RuntimeMissingKey>> =
        ReadAction.nonBlocking<List<RuntimeMissingKey>> { RuntimeMissingKeys.getInstance(project).missing() }
            .inSmartMode(project)
            .expireWith(parent)
            .coalesceBy(this)
            .finishOnUiThread(ModalityState.nonModal()) { show(it) }
            .submit(AppExecutorUtil.getAppExecutorService())

    internal fun show(keys: List<RuntimeMissingKey>) {
        panel.show(keys)
        val content = manager.getContent(panel)
        val title = PluginBundle.message("toolwindow.runtime.missing.tab", keys.size)
        when {
            keys.isEmpty() -> content?.let { manager.removeContent(it, true) }
            content != null -> content.displayName = title
            else -> {
                BundleReportContent.nameTheTranslations(manager)
                manager.addContent(ContentFactory.getInstance().createContent(panel, title, false).apply { isCloseable = false })
            }
        }
    }
}

/**
 * The missing keys, and *Create…*, which opens the dialog of *Add Translation* on the one selected: the
 * text its call shows meanwhile is proposed for the reference locale, and nothing is written before OK.
 *
 * [confirm] shows the dialog and tells whether it was confirmed; a test acts on it instead.
 */
internal class RuntimeMissingKeysPanel(
    private val project: Project,
    private val onCreated: () -> Unit,
    private val confirm: (TranslationDialog) -> Boolean = { it.showAndGet() },
) : JPanel(BorderLayout()) {

    private val model = ListTableModel<RuntimeMissingKey>(
        TextColumn(PluginBundle.message("toolwindow.table.column.key")) { it.key },
        TextColumn(PluginBundle.message("toolwindow.table.column.namespace")) { it.namespace },
        TextColumn(PluginBundle.message("toolwindow.runtime.missing.column.locale")) { it.locale },
        TextColumn(PluginBundle.message("toolwindow.runtime.missing.column.default")) { it.defaultValue },
    )

    internal val table = JBTable(model)

    private val createButton = JButton(PluginBundle.message("toolwindow.runtime.missing.create")).apply {
        isEnabled = false
        addActionListener { createSelected() }
    }

    init {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.setDefaultRenderer(Any::class.java, PlainTextRenderer())
        table.selectionModel.addListSelectionListener { createButton.isEnabled = selected() != null }
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACTION_CREATE)
        table.actionMap.put(ACTION_CREATE, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = createSelected()
        })
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                if (table.rowAtPoint(event.point) < 0) return false
                createSelected()
                return true
            }
        }.installOn(table)

        add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(4, 8)
            add(JBLabel(PluginBundle.message("toolwindow.runtime.missing.hint")).apply { foreground = secondaryForeground }, BorderLayout.CENTER)
            add(createButton, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
    }

    /** The keys listed. */
    internal val keys: List<RuntimeMissingKey> get() = model.items

    fun show(keys: List<RuntimeMissingKey>) {
        // Left alone when nothing changed: the selection and the scroll position stay.
        if (keys == model.items) return
        val selected = selected()
        val opening = model.items.isEmpty()
        model.items = keys
        // Once: a width the user gave is kept when the application reports another key.
        if (opening) fitColumns(table)
        val row = keys.indexOf(selected)
        if (row >= 0) table.setRowSelectionInterval(row, row)
    }

    private fun selected(): RuntimeMissingKey? =
        table.selectedRow.takeIf { it >= 0 }?.let { model.items.getOrNull(table.convertRowIndexToModel(it)) }

    internal fun createSelected() {
        val missing = selected() ?: return
        // The dialog looks the files up in the index: while the IDE indexes, it opens afterwards.
        DumbService.getInstance(project).runWhenSmart { create(missing) }
    }

    private fun create(missing: RuntimeMissingKey) {
        val config = Settings.getInstance(project).config()
        val spelled = listOfNotNull(missing.namespace, missing.key).joinToString(KeySpelling.NAMESPACE_SEPARATOR)
        // The source without its namespace: the dialog would look for the project's own separator there.
        val fullKey = KeysSynchronizer().buildFullKey(spelled, config).copy(source = missing.key)
        val dialog = TranslationDialog(
            project, fullKey, Mode.CREATE,
            tabModule = BrowserKeyOpener.moduleOf(config, project, missing.directory),
            initialValue = missing.defaultValue,
        )
        if (confirm(dialog)) onCreated()
    }

    private class TextColumn(name: String, private val text: (RuntimeMissingKey) -> String?) : ColumnInfo<RuntimeMissingKey, String>(name) {
        override fun valueOf(item: RuntimeMissingKey): String = text(item).orEmpty()
    }

    /** Draws a text as it is: a Swing label would read one starting with `<html>`, and it comes from a page. */
    private class PlainTextRenderer : ColoredTableCellRenderer() {
        override fun customizeCellRenderer(table: JTable, value: Any?, selected: Boolean, hasFocus: Boolean, row: Int, column: Int) {
            append(StringUtil.shortenTextWithEllipsis(MissingKeysPopup.displayValue(value?.toString().orEmpty()), MAX_SHOWN, 0))
        }
    }

    private companion object {
        const val ACTION_CREATE = "i18n.create.runtime.missing"
        const val MAX_SHOWN = 200
    }
}
