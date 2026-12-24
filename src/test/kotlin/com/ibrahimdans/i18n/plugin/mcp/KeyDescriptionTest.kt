package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.intellij.openapi.fileEditor.FileDocumentManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * An agent writes what a key is for and how long it may be, where the IDE keeps it.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class KeyDescriptionTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun describe(key: String, description: String? = null, maxLength: Int? = null): KeyDescription.Result =
        KeyDescription(project).run { apply(readOffEdt { plan(null, key, description, maxLength) }) }

    private fun refusal(key: String, description: String? = null, maxLength: Int? = null): String =
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { describe(key, description, maxLength) }.message.orEmpty()

    private fun notes(): Map<ReviewKey, KeyNote> = KeyNotes.of(ReviewLocation.rootOf(project, null)!!)

    private fun seed() {
        addFileToProject("locales/en/common.json", """{"save": "Save", "item_one": "Item", "item_other": "Items"}""")
    }

    @Test
    fun `what is given is written, what is omitted stays, an empty value removes`() = myFixture.runWithConfig(config) {
        seed()
        val key = ReviewKey("common", "save")

        Assertions.assertEquals(KeyDescription.Result("common:save", "Closes the form", 12), describe("common:save", " Closes the form ", 12))
        Assertions.assertEquals(mapOf(key to KeyNote("Closes the form", 12)), notes())

        Assertions.assertEquals(KeyDescription.Result("common:save", "Closes the form", 20), describe("common:save", maxLength = 20))
        Assertions.assertEquals(KeyDescription.Result("common:save", null, 20), describe("common:save", description = ""))
        Assertions.assertEquals(mapOf(key to KeyNote("", 20)), notes())
        describe("common:save", maxLength = 0)
        Assertions.assertEquals(emptyMap<ReviewKey, KeyNote>(), notes())
    }

    @Test
    fun `the forms of a plural share one description`() = myFixture.runWithConfig(config) {
        seed()

        describe("common:item", "Products in the cart")
        describe("common:item_other", maxLength = 30)

        Assertions.assertEquals(mapOf(ReviewKey("common", "item_one") to KeyNote("Products in the cart", 30)), notes())
    }

    @Test
    fun `an unknown key, nothing to write or a negative length is refused`() = myFixture.runWithConfig(config) {
        seed()

        Assertions.assertTrue(refusal("common:nowhere", "Something").startsWith(KeyMaintenanceTools.UNKNOWN_KEY))
        Assertions.assertTrue(refusal("common:save").startsWith("Nothing to write"))
        Assertions.assertTrue("maxLength" in refusal("common:save", maxLength = -1))
        Assertions.assertEquals(emptyMap<ReviewKey, KeyNote>(), notes())
    }

    @Test
    fun `a file that cannot be read is not written over`() = myFixture.runWithConfig(config) {
        seed()
        val broken = "{\n<<<<<<< HEAD\n"
        val file = addFileToProject(KeyNotes.FILE_NAME, broken).virtualFile

        Assertions.assertEquals(KeyDescription.UNREADABLE, refusal("common:save", "Closes the form"))
        Assertions.assertEquals(broken, FileDocumentManager.getInstance().getDocument(file)!!.text)
    }
}
