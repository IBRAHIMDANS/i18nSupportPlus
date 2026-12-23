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

    /** Red used to paint in the tree the namespace that the statistics painted in orange. */
    @Test
    fun anIncompleteNamespaceIsAWarningAndLocalesAreSpelledAsInTheProject() {
        mockkObject(TranslationDataLoader)
        every { TranslationDataLoader.loadAllTranslations(project, null) } returns
            mapOf("common:title" to mapOf("en" to "Title"), "common:save" to mapOf("en" to "Save", "fr" to "Enregistrer"))
        every { TranslationDataLoader.discoverLocales(project, null) } returns listOf("en", "fr")

        val panel = TreeViewPanel(project)
        panel.refresh()
        val tree = UIUtil.findComponentOfType(panel, JTree::class.java)!!
        PlatformTestUtil.waitWithEventsDispatching("the tree is not loaded", { tree.rowCount >= 4 }, 15)

        val warning = JBColor.namedColor("Label.warningForeground", JBColor(Color(0xA1740B), Color(0xF2C55C)))
        Assertions.assertEquals(warning.rgb, fragments(tree, 1).last().second.fgColor?.rgb)
        Assertions.assertEquals(listOf("en✓", "fr✓"), fragments(tree, 2).map { it.first.trim() }.filter { it.isNotEmpty() }.drop(1))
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
