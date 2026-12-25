package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import javax.swing.JTable
import javax.swing.JTree

/** The key selected in the Tree or in the Table is the one selected in the other view once it is shown. */
class SharedSelectionTest : PlatformBaseTest() {

    @AfterEach
    fun tearDownMocks() = unmockkAll()

    private class Views(val shell: ShellContent, val tree: JTree, val table: JTable) {

        val treeKeys get() = (0 until tree.rowCount).map { tree.getPathForRow(it).lastPathComponent.toString() }
        val tableKeys get() = (0 until table.rowCount).map { table.getValueAt(it, 0).toString() }
        val inTree get() = tree.selectionPath?.lastPathComponent?.toString()
        val inTable get() = table.selectedRows.map { table.getValueAt(it, 0).toString() }

        fun selectInTree(key: String) = tree.setSelectionRow(treeKeys.indexOf(key))
        fun show(vararg views: ToolWindowTab) = views.forEach { shell.selectedView = it }
    }

    private fun views(): Views {
        mockkObject(TranslationDataLoader)
        every { TranslationDataLoader.loadAllTranslations(project, null) } returns
            listOf("menu.file.open", "menu.home", "title", "zed").associateWith { mapOf("en" to "Value of $it") }
        every { TranslationDataLoader.discoverLocales(project, null) } returns listOf("en")
        val shell = ShellContent(project, ShellDiagnostics(emptyList(), sourceCount = 1, modules = emptyList()), {}, {})
        val tablePanel = UIUtil.findComponentOfType(shell.views, TableViewPanel::class.java)!!
        val views = Views(shell, UIUtil.findComponentOfType(shell.views, JTree::class.java)!!, UIUtil.findComponentOfType(tablePanel, JTable::class.java)!!)
        shell.refresh()
        PlatformTestUtil.waitWithEventsDispatching("not loaded", { "zed" in views.treeKeys && "zed" in views.tableKeys }, 15)
        return views
    }

    @Test
    fun `the key selected in the tree is selected in the table, the Stats seen in between or not`() {
        val views = views()
        views.selectInTree("zed")
        views.show(ToolWindowTab.TABLE)
        Assertions.assertEquals(listOf("zed"), views.inTable)

        views.show(ToolWindowTab.TREE)
        views.selectInTree("title")
        views.show(ToolWindowTab.STATS, ToolWindowTab.TABLE)
        Assertions.assertEquals(listOf("title"), views.inTable)
    }

    @Test
    fun `the key selected in the table is selected in the tree, its groups opened`() {
        val views = views()
        views.show(ToolWindowTab.TABLE)
        views.table.changeSelection(views.tableKeys.indexOf("menu.file.open"), 1, false, false)

        views.show(ToolWindowTab.TREE)

        Assertions.assertEquals("open", views.inTree)
        Assertions.assertEquals(listOf("Translations", "menu", "file", "open", "home", "title", "zed"), views.treeKeys)
    }

    @Test
    fun `a group of the tree and a key the table hides leave its selection alone`() {
        val views = views()
        views.show(ToolWindowTab.TABLE)
        views.table.changeSelection(views.tableKeys.indexOf("title"), 1, false, false)
        views.show(ToolWindowTab.TREE)

        views.selectInTree("menu")
        views.show(ToolWindowTab.TABLE)
        Assertions.assertEquals(listOf("title"), views.inTable, "a group has no row")

        views.show(ToolWindowTab.TREE)
        views.selectInTree("zed")
        UIUtil.findComponentOfType(views.shell.views, TableViewPanel::class.java)!!.applyFilter("title")
        views.show(ToolWindowTab.TABLE)
        Assertions.assertEquals(listOf("title"), views.inTable, "zed has no row while filtered out")
    }

    @Test
    fun `several rows selected are still selected after a look at the tree`() {
        val views = views()
        views.show(ToolWindowTab.TABLE)
        views.table.setColumnSelectionInterval(0, 0)
        views.table.setRowSelectionInterval(1, 2)
        val selected = views.inTable

        views.show(ToolWindowTab.TREE, ToolWindowTab.TABLE)

        Assertions.assertEquals(2, selected.size)
        Assertions.assertEquals(selected, views.inTable)
    }
}
