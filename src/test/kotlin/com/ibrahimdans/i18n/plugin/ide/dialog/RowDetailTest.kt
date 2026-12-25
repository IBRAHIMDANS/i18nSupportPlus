package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.ImportPreviewDialog
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportPlan
import com.intellij.openapi.util.Disposer
import com.intellij.ui.table.JBTable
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
