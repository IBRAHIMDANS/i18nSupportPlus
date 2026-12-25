package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.PseudoLocaleDialog
import com.ibrahimdans.i18n.plugin.ide.actions.moduleNames
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The dialogs asking for one name: nothing outside a list can be typed, and a free name is refused while it is typed. */
class ChoiceDialogTest : PlatformBaseTest() {

    private fun <D : DialogWrapper> D.use(check: (D) -> Unit) = try {
        check(this)
    } finally {
        Disposer.dispose(disposable)
    }

    @Test
    fun `a list is chosen from, never typed in`() =
        ChoiceDialog(project, "Compare", "Branch:", listOf("main", "origin/main"), selected = "origin/main").use {
            assertFalse(it.combo.isEditable)
            assertEquals("origin/main", it.combo.item)
        }

    @Test
    fun `modules of the same name are told apart by their folder`() {
        val modules = listOf(ModuleConfig(name = "web", rootDirectory = "a"), ModuleConfig(name = "web", rootDirectory = "b"),
            ModuleConfig(name = "api", rootDirectory = "c"), ModuleConfig(rootDirectory = "d"))

        assertEquals(listOf("web (a)", "web (b)", "api", "d"), modules.map(moduleNames(modules)::getValue))
    }

    @Test
    fun `a pseudo-locale that cannot name a file is refused while it is typed`() = PseudoLocaleDialog(project).use {
        assertNull(it.doValidate())
        listOf("en/XA", "..").forEach { name ->
            it.combo.editor.item = name
            assertTrue(it.doValidate()!!.message.startsWith(name))
        }
        it.combo.editor.item = " qps "
        assertNull(it.doValidate())
        assertEquals("qps", it.locale)
    }
}
