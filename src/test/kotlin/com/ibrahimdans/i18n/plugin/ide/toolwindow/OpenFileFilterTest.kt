package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.table.JBTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Container
import javax.swing.JCheckBox
import javax.swing.JTable

/** The *Open file* filter: the keys a code file uses, and the table following the editor. */
class OpenFileFilterTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "common")

    private fun usedIn(file: PsiFile, vararg keys: String): Set<String> =
        IdeKeyUsageIndex(project).usedIn(file.virtualFile, keys.toList())

    @Test
    fun `a file uses the keys it names, under a hook's namespace and key prefix too, not those of another file`() =
        myFixture.runWithConfig(config) {
            val cart = myFixture.addFileToProject(
                "src/Cart.tsx",
                "function Cart() { const { t } = useTranslation('shop', { keyPrefix: 'cart' }); return [t('title'), i18n.t('common:save')]; }",
            )
            myFixture.addFileToProject("src/Other.tsx", "export const a = () => i18n.t('common:cancel');")

            assertEquals(
                setOf("shop:cart.title", "common:save"),
                usedIn(cart, "shop:cart.title", "shop:cart.empty", "common:save", "common:cancel"),
            )
        }

    @Test
    fun `the forms of a plural and the keys built at runtime are used, by the file building them only`() =
        myFixture.runWithConfig(config) {
            val list = myFixture.addFileToProject("src/List.tsx", "export const a = (n, k) => [i18n.t('item', { count: n }), i18n.t(`status.\${k}.label`)];")
            val other = myFixture.addFileToProject("src/Other.tsx", "export const b = 1;")
            val keys = arrayOf("item_one", "item_other", "status.open.label", "status.open.hint")

            assertEquals(setOf("item_one", "item_other", "status.open.label"), usedIn(list, *keys))
            assertEquals(emptySet<String>(), usedIn(other, *keys))
        }

    private fun <T> find(root: Container, type: Class<T>): T? = root.components.firstNotNullOfOrNull {
        if (type.isInstance(it)) type.cast(it) else (it as? Container)?.let { child -> find(child, type) }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
            Thread.sleep(20)
        }
        assertTrue(condition(), what)
    }

    private fun onEdt(action: () -> Unit) = ApplicationManager.getApplication().invokeAndWait(action)

    @Test
    fun `ticked, the table shows the keys of the code file open, and follows the editor`() = myFixture.runWithConfig(config) {
        val json = myFixture.addFileToProject("locales/en/common.json", """{"save": "Save", "cancel": "Cancel", "unused": "Unused"}""")
        val save = myFixture.addFileToProject("src/Save.tsx", "export const a = () => i18n.t('common:save');")
        val cancel = myFixture.addFileToProject("src/Cancel.tsx", "export const a = () => i18n.t('common:cancel');")
        val none = myFixture.addFileToProject("src/None.tsx", "export const a = 1;")
        lateinit var panel: TableViewPanel
        onEdt { panel = TableViewPanel(project) }
        val table = find(panel, JTable::class.java) as JBTable
        fun keys() = (0 until table.rowCount).map { table.getValueAt(it, 0).toString().substringAfter(':') }.sorted()
        try {
            onEdt { myFixture.openFileInEditor(save.virtualFile); panel.addNotify(); panel.refresh() }
            waitFor("every key at first") { keys() == listOf("cancel", "save", "unused") }

            onEdt { find(panel, JCheckBox::class.java)!!.isSelected = true }
            waitFor("the keys of Save.tsx") { keys() == listOf("save") }

            onEdt { myFixture.openFileInEditor(cancel.virtualFile) }
            waitFor("the keys of Cancel.tsx") { keys() == listOf("cancel") }

            onEdt { myFixture.openFileInEditor(json.virtualFile) }
            waitFor("a translation file leaves the last code file") { keys() == listOf("cancel") }

            onEdt { myFixture.openFileInEditor(none.virtualFile) }
            val says = PluginBundle.message("toolwindow.table.empty.open.file", "None.tsx")
            waitFor("no key, and why") { table.rowCount == 0 && table.emptyText.text == says }

            onEdt { panel.clearFilters() }
            waitFor("every key again") { keys().size == 3 }
        } finally {
            onEdt { panel.removeNotify() }
        }
    }
}
