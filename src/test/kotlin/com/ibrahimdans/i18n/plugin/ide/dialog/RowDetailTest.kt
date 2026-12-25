package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.ImportPreviewDialog
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportPlan
import com.intellij.openapi.util.Disposer
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.table.DefaultTableModel

/** What a preview shows of its texts: no short column cut, and the selected row in full below the table. */
class RowDetailTest : PlatformBaseTest() {

    private val long = "Monthly recurring revenue, taxes excluded, for the accounts opened before this month and still active today"

    private fun table() = JBTable(DefaultTableModel(
        arrayOf(arrayOf("common:save", "fr", "", "<b>Save</b>\nnow"), arrayOf("dashboard:revenue", "fr", "", long)),
        arrayOf("Key", "Locale", "Note", "Value"),
    ))

    @Test
    fun `a short column keeps its width, a long one gives way`() {
        val table = table()

        fitColumns(table)

        val (_, locale, _, value) = (0 until 4).map(table.columnModel::getColumn)
        assertEquals(locale.preferredWidth, locale.minWidth)
        assertTrue(value.minWidth < value.preferredWidth)
    }

    @Test
    fun `only the longest columns are cut, evenly, when the table is too narrow`() {
        assertEquals(listOf(60, 150, 325, 325), shareWidth(listOf(60, 150, 420, 420), 860))
        assertEquals(listOf(420, 60), shareWidth(listOf(420, 60), 860), "nothing to cut")
    }

    @Test
    fun `a text a little longer than a short column stays whole next to long ones`() {
        val table = JBTable(DefaultTableModel(
            arrayOf(arrayOf("dashboard:widgets.statistics.monthlyRecurringRevenue", "fr", "The former connection page", long)),
            arrayOf("Key", "Locale", "Before", "After"),
        ))
        val needed = contentWidth(table, 2)

        tableWithDetail(table, 860, 300)
        table.setSize(JBUI.scale(860), 100)
        table.doLayout()

        assertTrue(needed > JBUI.scale(140), "longer than a short column: $needed")
        assertTrue(table.columnModel.getColumn(2).width >= needed, "${table.columnModel.getColumn(2).width} for $needed")
    }

    @Test
    fun `the selected row is written in full, as text, without its empty columns`() {
        val table = table()
        tableWithDetail(table, 600, 300)

        assertEquals(0, table.selectedRow, "the detail is there from the start")
        val first = detailOf(table, 0)
        assertTrue("&lt;b&gt;Save&lt;/b&gt;<br>now" in first, first)
        assertFalse("Note" in first, first)
        table.setRowSelectionInterval(1, 1)
        assertTrue(long in detailOf(table, 0))
        table.clearSelection()
        assertEquals("", detailOf(table, 0))
    }

    @Test
    fun `only the entries left checked are imported`() {
        val entries = listOf(ImportEntry("common:save", "fr", "Enregistrer", "Sauver"), ImportEntry("common:quit", "fr", "Quitter", null))
        val dialog = ImportPreviewDialog(project, ImportPlan(entries, listOf("common:unknown"), emptyList()))
        try {
            assertEquals(entries, dialog.chosen().entries)
            dialog.rows.model.setValueAt(false, 0, 0)
            assertEquals(ImportPlan(entries.drop(1), listOf("common:unknown"), emptyList()), dialog.chosen())
            dialog.rows.check(false)
            assertFalse(dialog.isOKActionEnabled, "nothing to import")
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }
}
