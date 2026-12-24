package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.testFramework.PlatformTestUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Container
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JTable
import javax.swing.RowSorter
import javax.swing.SortOrder
import javax.swing.text.JTextComponent

/**
 * A reload of [TableViewPanel] follows every change of a translation file, a `git pull` included:
 * it must not take away what the user is doing in the table.
 */
class TableViewPanelReloadTest : PlatformBaseTest() {

    @AfterEach
    fun tearDownMocks() = unmockkAll()

    @Test
    fun `a reload waits for a cancelled edit to end`() {
        stub(listOf("en"), "a" to mapOf("en" to "A"))
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        reload(panel)
        type(table, 0, 1, "typed")

        stub(listOf("en"), "a" to mapOf("en" to "A"), "b" to mapOf("en" to "B"))
        reload(panel)

        Assertions.assertTrue(table.isEditing, "the editor stays open")
        Assertions.assertEquals("typed", (table.editorComponent as JTextComponent).text)
        Assertions.assertEquals(1, table.rowCount)

        table.cellEditor.cancelCellEditing()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        Assertions.assertEquals(2, table.rowCount, "the loaded rows are shown once the edit ends")
    }

    @Test
    fun `an edit committed after a reload is written and keeps what was loaded`() {
        addFileToProject("locales/en/translation.json", """{"a":"A"}""")
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        reload(panel)
        type(table, 0, 1, "typed")

        addFileToProject("locales/fr/translation.json", """{"a":"Un"}""")
        reload(panel)
        Assertions.assertEquals(3, table.columnCount, "Key + en + Usage while editing")

        table.cellEditor.stopCellEditing()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        Assertions.assertEquals(4, table.columnCount, "Key + en + fr + Usage")
        Assertions.assertEquals("typed", table.getValueAt(0, 1) as String)
        Assertions.assertEquals("Un", table.getValueAt(0, 2) as String)
    }

    @Test
    fun `a reload keeps the user's sort and the selected cell, a locale added in front included`() {
        stub(listOf("en", "fr"), "a" to mapOf("en" to "A", "fr" to "A"), "b" to mapOf("en" to "B", "fr" to "B"))
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        reload(panel)
        table.rowSorter.sortKeys = listOf(RowSorter.SortKey(1, SortOrder.DESCENDING))
        table.changeSelection(rowOf(table, "a"), 2, false, false)

        stub(listOf("de", "en", "fr"), "a" to mapOf("en" to "A"), "b" to mapOf("en" to "B"), "c" to mapOf("en" to "C"))
        reload(panel)

        val sort = table.rowSorter.sortKeys.first()
        Assertions.assertEquals("en", table.model.getColumnName(sort.column))
        Assertions.assertEquals(SortOrder.DESCENDING, sort.sortOrder)
        Assertions.assertEquals("c", table.getValueAt(0, 0) as String)
        Assertions.assertEquals(listOf(rowOf(table, "a")), table.selectedRows.toList())
        Assertions.assertEquals("fr", table.getColumnName(table.selectedColumn))
    }

    @Test
    fun `an untouched sort follows the namespace column a reload brings`() {
        stub(listOf("en"), "a" to mapOf("en" to "A"))
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        reload(panel)

        stub(listOf("en"), "a" to mapOf("en" to "A"), "auth:login" to mapOf("en" to "Log in"))
        reload(panel)

        Assertions.assertEquals(listOf(0, 1), table.rowSorter.sortKeys.map { it.column })
    }

    @Test
    fun `a dragged column keeps its width over a reload, the others the automatic one`() {
        stub(listOf("en", "fr"), "a" to mapOf("en" to "A", "fr" to "A"))
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        reload(panel)
        val automatic = table.columnModel.getColumn(2).preferredWidth
        drag(table, 1, automatic + 165)

        stub(listOf("en", "fr"), "a" to mapOf("en" to "A", "fr" to "A"), "b" to mapOf("en" to "B"))
        reload(panel)

        Assertions.assertEquals(automatic + 165, table.columnModel.getColumn(1).preferredWidth)
        Assertions.assertEquals(automatic, table.columnModel.getColumn(2).preferredWidth)
    }

    /** What dragging the right border of column [index] does: the header names the column while it resizes. */
    private fun drag(table: JTable, index: Int, width: Int) {
        val column = table.columnModel.getColumn(index)
        table.tableHeader.resizingColumn = column
        column.width = width
        table.tableHeader.resizingColumn = null
    }

    private fun rowOf(table: JTable, key: String): Int = (0 until table.rowCount).first { table.getValueAt(it, 0) == key }

    @Test
    fun `a load ending after a newer one is dropped`() {
        stub(listOf("en"), "a" to mapOf("en" to "A"))
        val panel = TableViewPanel(project)
        val table = tableOf(panel)
        val read = CountDownLatch(1)
        val release = CountDownLatch(1)
        val loads = AtomicInteger()
        // Holds the first load once it has read the rows.
        panel.resolveReviewRoot = {
            if (loads.incrementAndGet() == 1) {
                read.countDown()
                release.await(15, TimeUnit.SECONDS)
            }
            null
        }
        panel.refresh()
        Assertions.assertTrue(read.await(15, TimeUnit.SECONDS), "the first load did not start")

        stub(listOf("en"), "a" to mapOf("en" to "A"), "b" to mapOf("en" to "B"))
        panel.refresh()
        pumpUntil { table.rowCount == 2 }
        release.countDown()
        pumpUntil { !panel.isLoading }

        Assertions.assertEquals(2, table.rowCount, "the older rows do not replace the newer ones")
    }

    private fun type(table: JTable, row: Int, column: Int, text: String) {
        Assertions.assertTrue(table.editCellAt(row, column))
        (table.editorComponent as JTextComponent).text = text
    }

    private fun stub(locales: List<String>, vararg translations: Pair<String, Map<String, String>>) {
        mockkObject(TranslationDataLoader)
        every { TranslationDataLoader.loadAllTranslations(project, null) } returns mapOf(*translations)
        every { TranslationDataLoader.discoverLocales(project, null) } returns locales
    }

    private fun reload(panel: TableViewPanel) {
        panel.refresh()
        pumpUntil { !panel.isLoading }
    }

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!done() && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        Assertions.assertTrue(done(), "the load did not end")
    }

    private fun tableOf(root: Container): JTable = checkNotNull(find(root))

    private fun find(root: Container): JTable? {
        for (child in root.components) {
            if (child is JTable) return child
            if (child is Container) find(child)?.let { return it }
        }
        return null
    }
}
