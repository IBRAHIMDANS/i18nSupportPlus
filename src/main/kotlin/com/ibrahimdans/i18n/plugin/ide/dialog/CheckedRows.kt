package com.ibrahimdans.i18n.plugin.ide.dialog

import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.table.DefaultTableModel

private const val CHECKBOX_WIDTH = 36
private const val MAX_COLUMN_WIDTH = 420

/** Up to this width a column keeps it, whatever the others ask for: a locale, a kind of change. */
private const val SHORT_COLUMN_WIDTH = 140

/** Rows measured by [fitColumns]: enough to be right, few enough to open at once on a large project. */
private const val MEASURED_ROWS = 200

/**
 * The table every preview before a write is made of: a check box per row, checked at first, and one
 * above for them all, whose text says how many are ([headline]: checked, total). [onChange] runs
 * after each change, for the dialog to say what its button will do.
 *
 * Space checks or unchecks the selected rows. Opened on it, a dialog takes no stray Enter as an
 * answer: the table keeps the key to itself.
 */
internal class CheckedRows(
    columns: List<String>,
    private val rows: List<List<String>>,
    accessibleName: String,
    private val headline: (checked: Int, total: Int) -> String,
    private val onChange: () -> Unit,
) {
    val model = object : DefaultTableModel((listOf("") + columns).toTypedArray(), 0) {
        override fun getColumnClass(columnIndex: Int): Class<*> =
            if (columnIndex == 0) java.lang.Boolean::class.java else String::class.java
        override fun isCellEditable(row: Int, column: Int) = column == 0
    }

    val selectAll = JBCheckBox().apply { addActionListener { check(isSelected) } }

    val table = JBTable(model)

    /** True while [check] changes every row: one refresh is enough for them all. */
    private var checkingAll = false

    init {
        rows.forEach { model.addRow((listOf<Any>(true) + it).toTypedArray()) }
        table.setShowGrid(false)
        table.accessibleContext.accessibleName = accessibleName
        table.columnModel.getColumn(0).maxWidth = JBUI.scale(CHECKBOX_WIDTH)
        table.getInputMap(JTable.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), TOGGLE)
        table.actionMap.put(TOGGLE, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = toggleSelected()
        })
        model.addTableModelListener { refresh() }
        refreshHeadline()
    }

    /** The indices of the rows checked. */
    fun checked(): List<Int> = rows.indices.filter { model.getValueAt(it, 0) == true }

    /** Checks or unchecks every row. */
    fun check(checked: Boolean) = checkRows(rows.indices, checked)

    fun scrollPane(width: Int, height: Int): JBScrollPane {
        fitColumns(table, JBUI.scale(width), first = 1)
        return JBScrollPane(table).apply { preferredSize = JBUI.size(width, height) }
    }

    /** The table above its selected row in full ([tableWithDetail]), for rows of texts to compare. */
    fun withDetail(width: Int, height: Int) = tableWithDetail(table, width, height, first = 1)

    private fun toggleSelected() {
        val selected = table.selectedRows.map(table::convertRowIndexToModel)
        checkRows(selected, selected.any { model.getValueAt(it, 0) != true })
    }

    private fun checkRows(indices: Iterable<Int>, checked: Boolean) {
        checkingAll = true
        try {
            indices.forEach { model.setValueAt(checked, it, 0) }
        } finally {
            checkingAll = false
        }
        refresh()
    }

    private fun refresh() {
        if (checkingAll) return
        refreshHeadline()
        onChange()
    }

    private fun refreshHeadline() {
        val checked = checked().size
        selectAll.isSelected = checked == rows.size
        selectAll.text = headline(checked, rows.size)
    }

    private companion object {
        const val TOGGLE = "i18n.preview.toggle"
    }
}

/**
 * Gives the columns of [table] from [first] on the width of what they hold, within reason: equal
 * shares cut a key short next to a column of two letters. They share [available], the width of the table when
 * it is known ([shareWidth]). A short column shown whole is never squeezed: cut to its first letters it says
 * nothing, and hardly helps the others.
 */
internal fun fitColumns(table: JTable, available: Int = Int.MAX_VALUE, first: Int = 0) {
    val columns = (first until table.columnCount).map(table.columnModel::getColumn)
    val needs = columns.indices.map { contentWidth(table, first + it) }
    val shares = shareWidth(needs, available - (0 until first).sumOf { table.columnModel.getColumn(it).maxWidth })
    columns.forEachIndexed { index, column ->
        column.preferredWidth = shares[index]
        if (shares[index] == needs[index] && needs[index] <= JBUI.scale(SHORT_COLUMN_WIDTH)) column.minWidth = needs[index]
    }
}

/**
 * [available] shared between columns that need [needs]: each gets what it needs, and those that need more than an
 * even share split what the others leave. Left to the table, a key is cut as much as a paragraph next to it.
 */
internal fun shareWidth(needs: List<Int>, available: Int): List<Int> {
    val shares = needs.toMutableList()
    var left = available
    needs.indices.sortedBy(needs::get).forEachIndexed { rank, index ->
        shares[index] = minOf(needs[index], left / (needs.size - rank))
        left -= shares[index]
    }
    return shares
}

/** The width view column [index] of [table] needs to show its header and its first rows whole, up to a maximum. */
internal fun contentWidth(table: JTable, index: Int): Int {
    val header = table.tableHeader.defaultRenderer
        .getTableCellRendererComponent(table, table.getColumnName(index), false, false, -1, index).preferredSize.width
    val widest = (0 until minOf(table.rowCount, MEASURED_ROWS)).maxOfOrNull { row ->
        table.prepareRenderer(table.getCellRenderer(row, index), row, index).preferredSize.width
    } ?: 0
    return minOf(maxOf(header, widest) + JBUI.scale(12), JBUI.scale(MAX_COLUMN_WIDTH))
}
