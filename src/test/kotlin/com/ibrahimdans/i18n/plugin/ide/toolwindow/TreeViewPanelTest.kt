package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.ui.UIUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Color
import javax.swing.JTree

class TreeViewPanelTest : PlatformBaseTest() {

    @AfterEach
    fun tearDownMocks() = unmockkAll()

    /** The tree of [translations] in [locales], loaded: row 0 is the root. */
    private fun treeOf(locales: List<String>, translations: Map<String, Map<String, String>>, rows: Int): JTree {
        mockkObject(TranslationDataLoader)
        every { TranslationDataLoader.loadAllTranslations(project, null) } returns translations
        every { TranslationDataLoader.discoverLocales(project, null) } returns locales
        val panel = TreeViewPanel(project)
        panel.refresh()
        val tree = UIUtil.findComponentOfType(panel, JTree::class.java)!!
        PlatformTestUtil.waitWithEventsDispatching("the tree is not loaded", { tree.rowCount >= rows }, 15)
        return tree
    }

    private fun text(tree: JTree, row: Int) = fragments(tree, row).map { it.first.trim() }.filter { it.isNotEmpty() }

    /** Red used to paint in the tree the namespace that the statistics painted in orange. */
    @Test
    fun anIncompleteNamespaceIsAWarningAndSaysHowManyKeysAreDone() {
        val tree = treeOf(
            listOf("en", "fr"),
            mapOf("common:title" to mapOf("en" to "Title"), "common:save" to mapOf("en" to "Save", "fr" to "Enregistrer")), 4
        )
        val warning = JBColor.namedColor("Label.warningForeground", JBColor(Color(0xA1740B), Color(0xF2C55C)))
        Assertions.assertEquals(warning.rgb, fragments(tree, 1).last().second.fgColor?.rgb)
        Assertions.assertEquals(listOf("common", "1 of 2 keys complete"), text(tree, 1))
    }

    /** A badge per locale on every key hid the few that said something. */
    @Test
    fun aKeyShowsItsReferenceValueThenOnlyItsProblems() {
        val tree = treeOf(
            listOf("de", "en", "fr"),
            mapOf(
                "done" to mapOf("de" to "Fertig", "en" to "All\n  done", "fr" to "Fini"),
                "partial" to mapOf("en" to "Partial", "fr" to " "),
                "unreferenced" to mapOf("de" to "Nur hier", "fr" to "Ici"),
            ),
            4
        )
        Assertions.assertEquals(listOf("done", "All done"), text(tree, 1))
        Assertions.assertEquals(listOf("partial", "Partial", "missing in de", "empty in fr"), text(tree, 2))
        Assertions.assertEquals(listOf("unreferenced", "missing in en"), text(tree, 3))
    }

    @Test
    fun manyMissingLocalesAreCounted() {
        val tree = treeOf(listOf("de", "en", "es", "fr", "it", "nl", "pt"), mapOf("only" to mapOf("en" to "Only")), 2)
        Assertions.assertEquals("missing in de, es, fr, it and 2 more", text(tree, 1).last())
    }

    private fun fragments(tree: JTree, row: Int): List<Pair<String, SimpleTextAttributes>> {
        val renderer = tree.cellRenderer.getTreeCellRendererComponent(
            tree, tree.getPathForRow(row).lastPathComponent, false, true, false, row, false
        ) as ColoredTreeCellRenderer
        val result = mutableListOf<Pair<String, SimpleTextAttributes>>()
        val fragments = renderer.iterator()
        while (fragments.hasNext()) {
            fragments.next()
            result += fragments.fragment to fragments.textAttributes
        }
        return result
    }
}
