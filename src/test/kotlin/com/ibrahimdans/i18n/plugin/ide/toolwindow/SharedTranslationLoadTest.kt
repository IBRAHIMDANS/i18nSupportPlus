package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.testFramework.PlatformTestUtil
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Container
import javax.swing.JTable
import javax.swing.JTree

/** The Tree, the Table and Stats, reloaded together, read the translation files once. */
class SharedTranslationLoadTest : PlatformBaseTest() {

    @AfterEach
    fun restoreLoader() = unmockkObject(TranslationDataLoader)

    @Test
    fun `a refresh reads the translations once for the three views, and the next one again`() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        mockkObject(TranslationDataLoader)
        val shell = ShellContent(project, ShellDiagnostics(emptyList(), sourceCount = 2, emptyList()), onRunWizard = {}, onOpenSettings = {})
        val tables = descendants(shell.component).filterIsInstance<JTable>()
        val tree = descendants(shell.component).filterIsInstance<JTree>().single()

        shell.refresh()
        pumpUntil { tables.size == 2 && tables.all { it.rowCount > 0 } && childrenOf(tree) > 0 }
        verify(exactly = 1) { TranslationDataLoader.loadAllTranslations(project, null) }

        addFileToProject("locales/en/auth.json", """{"login": "Log in"}""")
        val rows = tables.map { it.rowCount }
        val children = childrenOf(tree)
        shell.refresh()
        pumpUntil { tables.zip(rows).all { (table, before) -> table.rowCount > before } && childrenOf(tree) > children }
        verify(exactly = 2) { TranslationDataLoader.loadAllTranslations(project, null) }
    }

    private fun childrenOf(tree: JTree): Int = tree.model.getChildCount(tree.model.root)

    private fun descendants(root: Container): List<Container> =
        root.components.filterIsInstance<Container>().flatMap { listOf(it) + descendants(it) }

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!done() && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        Assertions.assertTrue(done(), "the three views did not load")
    }
}
