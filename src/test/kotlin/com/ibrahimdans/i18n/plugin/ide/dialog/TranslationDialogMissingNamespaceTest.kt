package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import io.mockk.every
import io.mockk.spyk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** *Create Translation* on a key whose namespace has no file yet. */
class TranslationDialogMissingNamespaceTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")
    private val key get() = KeysSynchronizer().buildFullKey("checkout:title", config)

    private fun text(path: String): String =
        FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text

    @Test
    fun `the key is not written under another namespace`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/cart.json", "{}")
        val dialog = TranslationDialog(project, key, Mode.CREATE)
        try {
            assertNull(dialog.valueOf("en"), "no row before the namespace has a file")
            dialog.confirm()
        } finally {
            Disposer.dispose(dialog.disposable)
        }
        assertEquals("{}", text("locales/en/cart.json"))
    }

    /** The files are added by the fixture: the light project's files are not under its base path, where the real ones go. */
    @Test
    fun `the add button creates the missing namespace without asking its name`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/cart.json", "{}")
        val viewModel = spyk(DialogViewModel(project))
        every { viewModel.createNamespace("checkout") } answers { addFileToProject("locales/en/checkout.json", "{}") }
        val selected = mutableListOf<String>()
        val field = DialogKeyField(project, key, Mode.CREATE, viewModel) { selected += it }
        val combo = field.namespaceComboBox()

        assertEquals("checkout", field.selectedNamespace())
        field.refreshStatus()
        assertTrue("checkout" in field.statusLabel.text, field.statusLabel.text)
        assertNotNull(field.validate())

        field.addNamespaceButton(combo).doClick()

        assertEquals("checkout", field.selectedNamespace())
        assertEquals("checkout", selected.last())
        assertEquals(listOf("cart", "checkout"), (0 until combo.itemCount).map(combo::getItemAt))
        assertNull(field.validate())
        assertEquals("checkout:title", field.effectiveKey()?.source)
    }

    @Test
    fun `another namespace can be selected instead`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/cart.json", "{}")
        val field = DialogKeyField(project, key, Mode.CREATE, DialogViewModel(project)) {}
        field.namespaceComboBox().selectedItem = "cart"
        assertNull(field.validate())
    }

    @Test
    fun `a project of one file per locale is offered no namespace to create`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en.json", "{}")
        val field = DialogKeyField(project, key, Mode.CREATE, DialogViewModel(project)) {}
        field.namespaceComboBox()
        assertEquals("translation", field.selectedNamespace())
        assertNull(field.validate())
    }
}
