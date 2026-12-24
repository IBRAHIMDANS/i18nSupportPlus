package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.icons.AllIcons
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.components.JBLabel
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** What *Extract i18n Key* and *Create Translation* share, without a dialog around it. */
class KeyDialogLayoutTest : PlatformBaseTest() {

    @Test
    fun `files named the same way in each locale share a path`() {
        Assertions.assertEquals(
            "public/locales/<language>/cart.json",
            LocalePaths.common(listOf("/public/locales/en/cart.json" to "en", "/public/locales/pt_BR/cart.json" to "pt-BR"))
        )
        Assertions.assertEquals("content/app_<language>.arb", LocalePaths.common(listOf("content/app_en.arb" to "en", "content/app_fr.arb" to "fr")))
        Assertions.assertEquals("locales/en.json", LocalePaths.common(listOf("locales/en.json" to "en")), "a single file is itself")
    }

    @Test
    fun `files that follow no pattern share nothing`() {
        Assertions.assertNull(LocalePaths.common(listOf("a/en/cart.json" to "en", "b/fr/cart.json" to "fr")))
        Assertions.assertNull(LocalePaths.common(listOf("a/cart.json" to "en", "b/cart.json" to "fr")))
        Assertions.assertNull(LocalePaths.common(emptyList()))
    }

    @Test
    fun `labels of separate panels start one column`() {
        val labels = LabelColumn()
        val short = labels.label("Key")
        val wide = labels.rebuiltLabel("A locale with a long name")
        Assertions.assertEquals(JBLabel(wide.text).preferredSize.width, short.preferredSize.width)
        labels.startOver()
        Assertions.assertEquals(JBLabel(short.text).preferredSize.width, short.preferredSize.width)
    }

    @Test
    fun `a value grows with its text, up to a limit`() {
        val field = growingValueField("Short", "en")
        field.setSize(200, 20)
        fun rowsFor(text: String): Int {
            field.text = text
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            return field.rows
        }
        Assertions.assertEquals(1, rowsFor("Pay"))
        Assertions.assertEquals(3, rowsFor("One\ntwo\nthree"))
        Assertions.assertEquals(8, rowsFor("line\n".repeat(30)))
        Assertions.assertEquals(1, rowsFor("Pay"))
    }

    @Test
    fun `the status sets the key apart and is read whole`() {
        val label = JBLabel()
        label.showKeyStatus(null, "cart:a<b is available", "cart:a<b")
        Assertions.assertEquals("<html><code>cart:a&lt;b</code> is available</html>", label.text)
        Assertions.assertEquals("cart:a<b is available", label.accessibleContext.accessibleName)
    }

    /** The warning of a namespace without a file was cut at the edge of the dialog. */
    @Test
    fun `a status longer than the line goes on under it`() {
        val label = keyStatusLabel()
        label.showKeyStatus(AllIcons.General.Warning, "Short")
        val oneLine = label.preferredSize
        val long = "Noch keine Datei für den Namespace checkout vorhanden: Klicken Sie auf +, um sie zu erstellen, oder wählen Sie einen anderen aus"
        label.showKeyStatus(AllIcons.General.Warning, long)
        Assertions.assertTrue(label.preferredSize.width < JBLabel(long).preferredSize.width, "no wider than the fields")

        label.setSize(300, oneLine.height)
        val narrow = label.preferredSize.height
        Assertions.assertTrue(narrow >= 2 * JBLabel("Short").preferredSize.height, "$narrow")
        label.setSize(3000, oneLine.height)
        Assertions.assertEquals(oneLine.height, label.preferredSize.height, "one line when there is room")
        Assertions.assertEquals(long, label.accessibleContext.accessibleName)
    }

    @Test
    fun `groups are every level above a key`() {
        Assertions.assertEquals(
            listOf(listOf("cart"), listOf("cart", "promo"), listOf("form")),
            DialogViewModel.groupsOf(listOf("cart.promo.label", "cart.title", "form.save", "root"), ".")
        )
    }

    /** In a fully translated project, `de` won over the reference by its name alone. */
    @Test
    fun `a tie goes to the reference locale`() {
        val translations = mapOf("a" to mapOf("de" to "A", "en" to "A"))
        Assertions.assertEquals("en", DialogViewModel.donorLocale(emptyList(), translations, setOf("de", "en"), preferred = "en"))
        Assertions.assertEquals("de", DialogViewModel.donorLocale(emptyList(), translations, setOf("de", "en")))
    }
}
