package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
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
import javax.swing.JMenuItem
import javax.swing.JTree

class TreeViewPanelTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    @AfterEach
    fun tearDownMocks() = unmockkAll()

    @AfterEach
    fun resetDialogs() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
    }

    private fun textOf(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    private fun answer(name: String) {
        TestDialogManager.setTestInputDialog(object : TestInputDialog {
            override fun show(message: String): String = name
            override fun show(message: String, validator: InputValidator?): String = name
        })
        TestDialogManager.setTestDialog { Messages.YES }
    }

    private fun keysOf(tree: JTree): List<String> {
        var row = 0
        while (row < tree.rowCount) tree.expandRow(row++)
        return (0 until tree.rowCount).map { tree.getPathForRow(it).lastPathComponent.toString() }
    }

    /** The panel over the project's own files, once [key] is in its tree. */
    private fun loadedPanel(key: String): Pair<TreeViewPanel, JTree> {
        val panel = TreeViewPanel(project)
        panel.refresh()
        val tree = UIUtil.findComponentOfType(panel, JTree::class.java)!!
        waitForKey(tree, key)
        return panel to tree
    }

    private fun waitForKey(tree: JTree, key: String) =
        PlatformTestUtil.waitWithEventsDispatching("$key is not in the tree", { key in keysOf(tree) }, 15)

    /** The menu entries of the node named [key], by label. */
    private fun menuOf(panel: TreeViewPanel, tree: JTree, key: String): Map<String, JMenuItem> {
        tree.setSelectionRow(keysOf(tree).indexOf(key))
        return panel.contextMenu()!!.components.filterIsInstance<JMenuItem>().associateBy { it.text }
    }

    private fun label(messageKey: String) = PluginBundle.message(messageKey)

    private fun addTranslations(): PsiFile =
        addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "ok": "OK"}, "title": "Title"}""")

    @Test
    fun `the menu of a key offers to rename, move and delete it`() = myFixture.runWithConfig(config) {
        addTranslations()
        val (panel, tree) = loadedPanel("title")
        val menu = menuOf(panel, tree, "title")

        for (key in listOf("toolwindow.table.rename.key", "toolwindow.table.move.key", "toolwindow.table.delete.key")) {
            Assertions.assertTrue(menu.getValue(label(key)).isEnabled, key)
        }
    }

    @Test
    fun `a group of keys is only renamed, and a namespace neither`() = myFixture.runWithConfig(config) {
        addTranslations()
        val (panel, tree) = loadedPanel("title")

        val group = menuOf(panel, tree, "button")
        Assertions.assertTrue(group.getValue(label("toolwindow.tree.menu.rename.level")).isEnabled)
        Assertions.assertFalse(group.getValue(label("toolwindow.table.move.key")).isEnabled)
        Assertions.assertFalse(group.getValue(label("toolwindow.table.delete.key")).isEnabled)

        val namespace = menuOf(panel, tree, "common")
        for (key in listOf("toolwindow.table.rename.key", "toolwindow.table.move.key", "toolwindow.table.delete.key")) {
            Assertions.assertFalse(namespace.getValue(label(key)).isEnabled, key)
        }
    }

    @Test
    fun `a key and a group renamed from the tree follow their calls`() = myFixture.runWithConfig(config) {
        val en = addTranslations()
        val app = addFileToProject("src/App.tsx", "const a = t('common:button.save'); const b = t('common:title');")
        val (panel, tree) = loadedPanel("title")

        answer("heading")
        menuOf(panel, tree, "title").getValue(label("toolwindow.table.rename.key")).doClick()
        waitForKey(tree, "heading")
        answer("actions")
        menuOf(panel, tree, "button").getValue(label("toolwindow.tree.menu.rename.level")).doClick()
        waitForKey(tree, "actions")

        Assertions.assertEquals("""{"actions": {"save": "Save", "ok": "OK"}, "heading": "Title"}""", textOf(en))
        Assertions.assertEquals("const a = t('common:actions.save'); const b = t('common:heading');", textOf(app))
    }

    @Test
    fun `a key deleted from the tree leaves it`() = myFixture.runWithConfig(config) {
        val en = addTranslations()
        val (panel, tree) = loadedPanel("title")
        TestDialogManager.setTestDialog { Messages.YES }

        menuOf(panel, tree, "title").getValue(label("toolwindow.table.delete.key")).doClick()
        PlatformTestUtil.waitWithEventsDispatching("title is still in the tree", { "title" !in keysOf(tree) }, 15)

        Assertions.assertEquals("""{"button":{"save":"Save","ok":"OK"}}""", textOf(en).filterNot { it.isWhitespace() })
    }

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
