package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.testFramework.PlatformTestUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JTable
import javax.swing.KeyStroke

/**
 * What the statistics tab lays out, through its public component tree only — the
 * analyzer's arithmetic is `TranslationStatsAnalyzerTest`'s.
 */
class TranslationStatsPanelLayoutTest : PlatformBaseTest() {

    @AfterEach
    fun tearDownMocks() = unmockkAll()

    @Test
    fun `several namespaces lay out a total row then one row per namespace, a column per locale`() {
        stub(
            "common:title" to mapOf("en" to "Title", "fr" to "Titre"),
            "common:save" to mapOf("en" to "Save"),
            "auth:login" to mapOf("en" to "Log in", "fr" to "Connexion"),
        )
        val table = loadedTable(TranslationStatsPanel(project))

        assertEquals(5, table.columnCount, "Namespace + Keys + en + fr + To do")
        assertEquals(PluginBundle.message("toolwindow.stats.column.namespace"), table.getColumnName(0))
        assertEquals(PluginBundle.message("toolwindow.stats.column.keys"), table.getColumnName(1))
        // Spelled as the project spells them. No message: with a String expected value the inherited
        // junit.framework assertEquals(message, expected, actual) wins the overload.
        assertEquals("en (reference)", table.getColumnName(2))
        assertEquals("fr", table.getColumnName(3))
        assertEquals(PluginBundle.message("toolwindow.stats.column.todo"), table.getColumnName(4))
        assertTrue(table.columnModel.getColumn(1).maxWidth < table.columnModel.getColumn(4).preferredWidth, "two digits never get a wide column")

        assertEquals(3, table.rowCount)
        assertEquals(PluginBundle.message("toolwindow.stats.row.total"), table.getValueAt(0, 0))
        assertEquals(3, table.getValueAt(0, 1))
        assertEquals("auth", table.getValueAt(1, 0))
        assertEquals("common", table.getValueAt(2, 0))
        assertEquals(2, table.getValueAt(2, 1))
        assertEquals("100%", table.getValueAt(2, 2))
        assertEquals("50%", table.getValueAt(2, 3))
        assertEquals("66%", table.getValueAt(0, 3))
        assertEquals("Complete", table.getValueAt(1, 4))
        assertEquals("1 missing", table.getValueAt(2, 4))
    }

    /** The most translated locale used to take the mark, while the tree named the one of the settings. */
    @Test
    fun `the reference is the one of the settings, not the most translated locale, and comes first`() {
        stub("title" to mapOf("de" to "Titel", "en" to "Title", "fr" to "Titre"), "old" to mapOf("fr" to "Ancien"))
        every { TranslationDataLoader.discoverLocales(project, null) } returns listOf("de", "en", "fr")
        val table = loadedTable(TranslationStatsPanel(project))

        assertEquals(listOf("en (reference)", "de", "fr"), (2..4).map { table.getColumnName(it) })
        assertEquals(listOf("50%", "50%", "100%"), (2..4).map { table.getValueAt(0, it) })
    }

    @Test
    fun `the table is reached and left with the keyboard, Enter lists the missing keys`() {
        stub("title" to mapOf("en" to "Title"), "save" to mapOf("en" to "Save", "fr" to "Enregistrer"))
        val table = loadedTable(TranslationStatsPanel(project))

        assertTrue(table.isFocusable)
        assertTrue(table.cellSelectionEnabled, "the arrows move from cell to cell")
        assertNotNull(table.actionMap.get(table.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))))
        assertTrue(table.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS).any { it.keyCode == KeyEvent.VK_TAB && it.modifiers == 0 })
    }

    @Test
    fun `a single namespace is one row, without a total repeating it`() {
        stub("menu.home" to mapOf("en" to "Home", "fr" to "Accueil"))
        val table = loadedTable(TranslationStatsPanel(project))

        assertEquals(1, table.rowCount)
        assertEquals(NamespaceFilter.Default.label(Config()), table.getValueAt(0, 0))
        assertNull(table.rowSorter, "rows keep the report's order")
    }

    @Test
    fun `a reload keeps the selected cell on its namespace`() {
        stub("common:a" to mapOf("en" to "A"), "zed:b" to mapOf("en" to "B"))
        val panel = TranslationStatsPanel(project)
        val table = loadedTable(panel)
        table.setRowSelectionInterval(1, 1)
        table.setColumnSelectionInterval(2, 2)

        stub("auth:c" to mapOf("en" to "C"), "common:a" to mapOf("en" to "A"), "zed:b" to mapOf("en" to "B"))
        panel.refresh()
        val deadline = System.currentTimeMillis() + 15_000
        while (table.rowCount != 4 && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }

        Assertions.assertEquals(2, table.selectedRow, "common moved down one row")
        Assertions.assertEquals(2, table.selectedColumn)
    }

    private fun stub(vararg translations: Pair<String, Map<String, String>>) {
        mockkObject(TranslationDataLoader)
        every { TranslationDataLoader.loadAllTranslations(project, null) } returns mapOf(*translations)
    }

    private fun loadedTable(panel: TranslationStatsPanel): JTable {
        val table = find(panel, JTable::class.java)!!
        panel.refresh()
        val deadline = System.currentTimeMillis() + 15_000
        while (table.rowCount == 0 && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        return table
    }

    private fun <T> find(root: Container, type: Class<T>): T? {
        for (child in root.components) {
            if (type.isInstance(child)) return type.cast(child)
            if (child is Container) find(child, type)?.let { return it }
        }
        return null
    }
}
