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
import javax.swing.JTable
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
        val deadline = System.currentTimeMillis() + 15_000
        while (panel.isLoading && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        Assertions.assertFalse(panel.isLoading, "the load did not end")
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
