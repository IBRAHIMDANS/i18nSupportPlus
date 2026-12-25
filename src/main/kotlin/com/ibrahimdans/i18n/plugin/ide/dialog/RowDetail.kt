package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JTable

/** The share of the height the table takes; the user can drag the rest. */
private const val TABLE_SHARE = 0.7f

/** Where the row selected in a table is written in full, named [accessibleName]. */
internal fun detailPane(accessibleName: String) = JEditorPane().apply {
    editorKit = HTMLEditorKitBuilder.simple()
    isEditable = false
    border = JBUI.Borders.empty(8)
    // Its own default is white, in a dark theme too.
    background = JBColor.PanelBackground
    accessibleContext.accessibleName = accessibleName
}

/**
 * [table] above its selected row written in full, column by column from [first] on: a cell cuts the very text
 * to read before deciding. The first row is selected, so the detail is there from the start. The columns share
 * [width] ([fitColumns]).
 */
internal fun tableWithDetail(table: JTable, width: Int, height: Int, first: Int = 0): JComponent {
    fitColumns(table, JBUI.scale(width), first)
    val detail = detailPane(PluginBundle.message("preview.detail.name"))
    fun show() {
        detail.text = detailOf(table, first)
        detail.caretPosition = 0
    }
    table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) show() }
    if (table.rowCount > 0 && table.selectedRow < 0) table.setRowSelectionInterval(0, 0) else show()
    return JBSplitter(true, TABLE_SHARE).apply {
        firstComponent = JBScrollPane(table)
        secondComponent = JBScrollPane(detail)
        preferredSize = JBUI.size(width, height)
    }
}

/** The columns of the selected row of [table] that hold something, one per paragraph; empty when none is selected. */
internal fun detailOf(table: JTable, first: Int): String {
    val row = table.selectedRow.takeIf { it in 0 until table.rowCount } ?: return ""
    return (first until table.columnCount).mapNotNull { column ->
        val text = table.getValueAt(row, column)?.toString().orEmpty().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        "<b>${escape(table.getColumnName(column))}</b>&nbsp; ${escape(text).replace("\n", "<br>")}"
    }.joinToString("<br>", "<html><body>", "</body></html>")
}

private fun escape(text: String) = StringUtil.escapeXmlEntities(text)
