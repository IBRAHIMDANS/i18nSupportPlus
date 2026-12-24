package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** *Create Translation*, driven as a user would: a key, its reference text, and OK. */
class TranslationDialogCreateTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun create(act: (TranslationDialog) -> Unit) = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/cart.json", "{}")
        addFileToProject("locales/fr/cart.json", "{}")
        val dialog = TranslationDialog(project, KeysSynchronizer().buildFullKey("cart:", config), Mode.CREATE)
        try {
            act(dialog)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    private fun compact(path: String): String =
        FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text.replace(Regex("\\s"), "")

    @Test
    fun `the reference text is copied to the locales left empty when asked`() = create { dialog ->
        dialog.setKey("promo.applied")
        dialog.setValue("en", "Applied")
        Assertions.assertTrue(dialog.copyReferenceBox.isVisible)
        dialog.copyReferenceBox.isSelected = true
        dialog.confirm()

        Assertions.assertEquals("""{"promo":{"applied":"Applied"}}""", compact("locales/en/cart.json"))
        Assertions.assertEquals("""{"promo":{"applied":"Applied"}}""", compact("locales/fr/cart.json"))
    }

    @Test
    fun `creating a key that holds other keys keeps them and says so`() = create { dialog ->
        val warnings = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                warnings += notification.content
            }
        })
        dialog.setKey("promo.applied")
        dialog.setValue("en", "Applied")
        dialog.confirm()

        val group = TranslationDialog(project, KeysSynchronizer().buildFullKey("cart:", config), Mode.CREATE)
        try {
            group.setKey("promo")
            group.setValue("en", "Promo")
            group.confirm()
        } finally {
            Disposer.dispose(group.disposable)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        Assertions.assertEquals("""{"promo":{"applied":"Applied"}}""", compact("locales/en/cart.json"))
        Assertions.assertTrue(warnings.any { "en/cart.json" in it }, warnings.toString())
    }

    @Test
    fun `a locale left empty is not written otherwise`() = create { dialog ->
        dialog.setKey("title")
        dialog.setValue("en", "Cart")
        dialog.confirm()

        Assertions.assertEquals("""{"title":"Cart"}""", compact("locales/en/cart.json"))
        Assertions.assertEquals("{}", compact("locales/fr/cart.json"))
    }
}
