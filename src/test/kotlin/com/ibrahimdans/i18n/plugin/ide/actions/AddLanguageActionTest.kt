package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class AddLanguageActionTest : PlatformBaseTest() {

    @AfterEach
    fun reset() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
    }

    private fun create(locale: String) = AddLanguageAction.create(project, null, locale)

    private fun textAt(path: String): String = String(myFixture.findFileInTempDir(path)!!.contentsToByteArray())

    @Test
    fun `a file named after its language gets a sibling`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("i18n/en.json", """{"save": "Save"}""")

        Assertions.assertTrue(create("de").single().endsWith("i18n/de.json"))

        Assertions.assertEquals("{}\n", textAt("i18n/de.json"))
        Assertions.assertTrue("de" in TranslationDataLoader.discoverLocales(project, null))
    }

    @Test
    fun `a language folder is laid out as the reference's, JSON and YAML`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/en/menu.yaml", "home: Home\n")
        myFixture.addFileToProject("locales/fr/common.json", "{}")

        val written = create("pt-BR").map { it.substringAfter("locales/") }

        Assertions.assertEquals(setOf("pt-BR/common.json", "pt-BR/menu.yaml"), written.toSet())
    }

    @Test
    fun `a file already there is left as it is`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/en/menu.json", """{"home": "Home"}""")
        myFixture.addFileToProject("locales/de/common.json", """{"save": "Speichern"}""")

        Assertions.assertEquals(listOf("de/menu.json"), create("de").map { it.substringAfter("locales/") })
        Assertions.assertEquals("""{"save": "Speichern"}""", textAt("locales/de/common.json"))
    }

    @Test
    fun `a language already there is refused however it is spelled, and so is what names none`() {
        val locales = listOf("en", "zh_CN")

        Assertions.assertNotNull(AddLanguageAction.refusalOf("en", locales))
        Assertions.assertNotNull(AddLanguageAction.refusalOf("zh-cn", locales))
        Assertions.assertNotNull(AddLanguageAction.refusalOf("web", locales))
        Assertions.assertNull(AddLanguageAction.refusalOf(" zh-TW ", locales))
        Assertions.assertNull(AddLanguageAction.refusalOf("de", locales))
    }

    @Test
    fun `nothing is written without a translation file, or for a format that cannot be created`() = myFixture.runWithConfig(Config()) {
        Assertions.assertNull(AddLanguageAction.languagesOf(project, null).reference)
        Assertions.assertEquals(emptyList<String>(), create("de"))

        myFixture.addFileToProject("locales/en/messages.po", "msgid \"save\"\nmsgstr \"Save\"\n")
        Assertions.assertEquals(emptyList<String>(), create("de"))
        Assertions.assertNull(myFixture.findFileInTempDir("locales/de"))
    }

    @Test
    fun `a resource bundle gets a file ending with the language, as Java spells it`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("src/main/resources/messages.properties", "home=Home\n")
        myFixture.addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\n")

        Assertions.assertTrue(create("pt-BR").single().endsWith("resources/messages_pt_BR.properties"))

        Assertions.assertEquals("", textAt("src/main/resources/messages_pt_BR.properties"))
        Assertions.assertTrue("pt_BR" in TranslationDataLoader.discoverLocales(project, null))
    }

    @Test
    fun `a Laravel folder is laid out with files returning no key yet`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        myFixture.addFileToProject("lang/en/messages.php", "<?php\n\nreturn [\n    'home' => 'Home',\n];\n")

        Assertions.assertTrue(create("de").single().endsWith("lang/de/messages.php"))

        Assertions.assertEquals("<?php\n\nreturn [\n];\n", textAt("lang/de/messages.php"))
    }

    /** Asked for a language, then told that nothing could be written. */
    @Test
    fun `whether a language can be added is known before it is asked for`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        Assertions.assertFalse(AddLanguageAction.languagesOf(project, null).creatable)

        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        Assertions.assertTrue(AddLanguageAction.languagesOf(project, null).creatable)
    }

    @Test
    fun `one undo removes the language`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        myFixture.addFileToProject("locales/en/menu.json", """{"home": "Home"}""")
        TestDialogManager.setTestDialog(TestDialog.OK)
        create("de")

        UndoManager.getInstance(project).undo(null)

        Assertions.assertNull(myFixture.findFileInTempDir("locales/de/common.json"))
        Assertions.assertNull(myFixture.findFileInTempDir("locales/de/menu.json"))
    }
}
