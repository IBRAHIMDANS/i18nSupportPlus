package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.ProofreadTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.waitForAsyncWork
import com.ibrahimdans.i18n.plugin.review.ui.ReviewCell
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.table.JBTable
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JMenuItem
import javax.swing.JTable
import javax.swing.table.DefaultTableModel

/** [TableContextMenu] against a host of its own: the cells a review applies to, the entries offered, the row actions. */
class TableContextMenuTest : PlatformBaseTest() {

    /** Key, en, fr, Usage; `a` has no French value. */
    private class Host(override val table: JTable) : TableMenuHost {
        override val keyColumn = 0
        override val usageColumn = 3
        override val locales = listOf("en", "fr")
        override val shownLocales = listOf("en", "fr")
        override val hiddenLocales = emptySet<String>()
        override var rows = listOf(
            TranslationRow("a", mapOf("en" to "A")), TranslationRow("b", mapOf("en" to "B", "fr" to "Bf"))
        )
        override val reviews = TableReviews.OFF
        override val reviewRoot: VirtualFile? = null
        var refreshed = 0
        override fun localeAt(column: Int): String? = shownLocales.getOrNull(column - 1)
        override fun sourceText(key: String): String = "source of $key"
        override fun toggleLocale(locale: String) = Unit
        override fun refresh() {
            refreshed++
        }
        override fun reloadReviews() = Unit
    }

    private fun host(): Host {
        val model = DefaultTableModel(
            arrayOf(arrayOf<Any>("a", "A", "", 0), arrayOf<Any>("b", "B", "Bf", 0)),
            arrayOf<Any>("Key", "en", "fr", "Usage")
        )
        return Host(JBTable(model).apply { cellSelectionEnabled = true })
    }

    private fun menu(host: Host) = TableContextMenu(project, null, TableViewModel(), host)

    @Test
    fun `the menu shows the keys that do the same without it`() {
        val host = host()
        host.table.changeSelection(0, 1, false, false)
        val shown = menu(host).rowMenu(1).components.filterIsInstance<JMenuItem>()
            .filter { it.accelerator != null }.associate { it.text to it.accelerator.keyCode }

        Assertions.assertEquals(
            mapOf(
                PluginBundle.message("toolwindow.table.edit.key") to KeyEvent.VK_ENTER,
                PluginBundle.message("toolwindow.table.open.file") to KeyEvent.VK_F4,
            ),
            shown
        )
    }

    /** Right-clicks the cell at [row], [column] of [host]'s table, as the platform handles it, before the menu opens. */
    private fun rightClick(host: Host, row: Int, column: Int) {
        val table = host.table.apply { setSize(400, 100); doLayout() }
        val cell = table.getCellRect(row, column, true)
        val point = Point(cell.x + cell.width / 2, cell.y + cell.height / 2)
        table.dispatchEvent(MouseEvent(table, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON3_DOWN_MASK, point.x, point.y, 1, true, MouseEvent.BUTTON3))
        menu(host).selectCellAt(point)
    }

    @Test
    fun `a right-click acts on the cell clicked, not on the language selected before`() {
        val host = host()
        host.table.changeSelection(0, 1, false, false)

        rightClick(host, 1, 2)

        Assertions.assertEquals(listOf(ReviewCell("b", "fr", "Bf", "source of b")), menu(host).selectedReviewCells())
        Assertions.assertTrue(host.table.isCellSelected(1, 2), "the cell shows as selected")
    }

    @Test
    fun `a right-click on one of several selected rows keeps them all`() {
        val host = host()
        host.table.setRowSelectionInterval(0, 1)
        host.table.setColumnSelectionInterval(0, 0)

        rightClick(host, 1, 0)

        Assertions.assertEquals(listOf(0, 1), host.table.selectedRows.toList())
    }

    @Test
    fun `a review applies to the selected locale cells holding a value`() {
        val host = host()
        host.table.setRowSelectionInterval(0, 1)
        host.table.setColumnSelectionInterval(0, 2)

        val cells = menu(host).selectedReviewCells()

        Assertions.assertEquals(
            listOf(
                ReviewCell("a", "en", "A", "source of a"),
                ReviewCell("b", "en", "B", "source of b"),
                ReviewCell("b", "fr", "Bf", "source of b"),
            ),
            cells
        )
    }

    @Test
    fun `accepting a draft is offered on a selected fuzzy cell only`() {
        val host = host()
        host.rows = listOf(TranslationRow("a", mapOf("en" to "A")), TranslationRow("b", mapOf("fr" to "Bf"), fuzzy = setOf("fr")))
        host.table.changeSelection(1, 1, false, false)
        Assertions.assertNull(menu(host).acceptDraftsMenuItem(), "en holds no draft")

        host.table.changeSelection(1, 2, false, false)
        Assertions.assertEquals(
            PluginBundle.message("toolwindow.table.accept.draft"), menu(host).acceptDraftsMenuItem()?.text
        )
    }

    @Test
    fun `a fuzzy draft is among the values the selected keys lack`() {
        val host = host()
        host.rows = listOf(TranslationRow("b", mapOf("en" to "B", "fr" to "Bf"), fuzzy = setOf("fr")))
        host.table.changeSelection(1, 0, false, false)

        Assertions.assertEquals(mapOf("fr" to listOf("b")), menu(host).selectedToTranslate("en"))
    }

    @Test
    fun `without reviews the menu offers no review decision`() {
        Assertions.assertTrue(menu(host()).reviewMenuItems().isEmpty())
    }

    @Test
    fun `machine translation entries need a locale column and an opt-in`() {
        val menu = menu(host())

        Assertions.assertNull(menu.fillMenuItem(0), "the key column has no locale")
        Assertions.assertNull(menu.fillMenuItem(2), "machine translation is off")
        Assertions.assertNull(menu.retranslateMenuItem(2), "no reviews, no opt-in")
    }

    @Test
    fun `editing a locale cell starts its in-place editor`() {
        val host = host()
        host.table.changeSelection(1, 2, false, false)

        menu(host).editSelectedRow()

        Assertions.assertTrue(host.table.isEditing)
        Assertions.assertEquals(2, host.table.editingColumn)
        Assertions.assertEquals(0, host.refreshed, "no dialog, nothing to reload")
    }

    @Test
    fun `only the selected cells are translated, the missing ones when no locale is selected`() {
        val host = host()
        host.table.setRowSelectionInterval(0, 1)
        host.table.setColumnSelectionInterval(1, 2)
        Assertions.assertEquals(mapOf("fr" to listOf("a", "b")), menu(host).selectedToTranslate("en"), "the reference is never a target")

        host.table.setColumnSelectionInterval(0, 0)
        Assertions.assertEquals(mapOf("fr" to listOf("a")), menu(host).selectedToTranslate("en"))

        host.table.setRowSelectionInterval(1, 1)
        Assertions.assertTrue(menu(host).selectedToTranslate("en").isEmpty(), "b lacks nothing")
        Assertions.assertNull(menu(host).translateSelectionMenuItem(), "machine translation is off")
    }

    /** The messages shown while [keys] are deleted, every question answered yes. */
    private fun delete(host: Host, vararg keys: String): List<String> {
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { shown += it; Messages.YES }
        try {
            menu(host).deleteOrphanKeys(keys.toList())
            waitForAsyncWork()
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        return shown
    }

    @Test
    fun `keys of a format without deletion are told before the question, which counts the others`() {
        val json = addFileToProject("locales/en/common.json", """{"dead": "x", "ok": "OK"}""")
        val catalogue = addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        val before = ReadAction.compute<String, RuntimeException> { catalogue.text }
        val host = host()

        val refused = delete(host, "translations:home")
        Assertions.assertTrue("translations.ts" in refused.single(), "$refused")
        Assertions.assertEquals(0, host.refreshed, "nothing deleted")

        val asked = delete(host, "common:dead", "translations:home").single()
        Assertions.assertTrue("common:dead" in asked && "translations.ts" in asked, asked)
        Assertions.assertFalse("  translations:home" in asked, asked)
        Assertions.assertEquals(1, host.refreshed)
        ReadAction.run<RuntimeException> {
            Assertions.assertFalse("dead" in json.text, json.text)
            Assertions.assertEquals(before, catalogue.text)
        }
    }

    @Test
    fun `a key is renamed or moved alone, several are only copied`() {
        val menu = menu(host())

        Assertions.assertEquals(listOf(true, true, true, true, true), menu.keyMenuItems(listOf("a")).map { it.isEnabled })
        Assertions.assertEquals(listOf(true, true, false, false, false), menu.keyMenuItems(listOf("a", "b")).map { it.isEnabled })
    }

    @Test
    fun `the usages of a key are shown for one key only`() {
        val menu = menu(host())

        Assertions.assertTrue(menu.showUsagesMenuItem(listOf("a")).isEnabled)
        Assertions.assertFalse(menu.showUsagesMenuItem(listOf("a", "b")).isEnabled)
    }

    @Test
    fun `the selected keys are proofread in the selected locales, else in those shown`() {
        val host = host()
        host.table.setRowSelectionInterval(0, 1)
        host.table.setColumnSelectionInterval(0, 0)
        Assertions.assertEquals(mapOf("fr" to listOf("a", "b")), menu(host).selectedToProofread("en"))

        host.table.setColumnSelectionInterval(1, 1)
        Assertions.assertTrue(menu(host).selectedToProofread("en").isEmpty(), "the reference is not proofread")
        Assertions.assertEquals(mapOf("en" to listOf("a", "b")), menu(host).selectedToProofread("fr"))
    }

    @Test
    fun `proofreading says what it lacks without an LLM engine`() {
        val host = host()
        host.table.changeSelection(1, 2, false, false)
        val previous = ProofreadTranslationsAction.proofreader
        ProofreadTranslationsAction.proofreader = { null }
        try {
            val item = menu(host).proofreadMenuItem()

            Assertions.assertFalse(item.isEnabled)
            Assertions.assertEquals(PluginBundle.message("action.proofread.disabled"), item.toolTipText)
        } finally {
            ProofreadTranslationsAction.proofreader = previous
        }
    }
}
