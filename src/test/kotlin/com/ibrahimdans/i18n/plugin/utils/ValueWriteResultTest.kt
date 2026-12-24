package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiElement
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** What [TranslationPsi.replaceValue] tells in each format: written, or left with the reason. */
class ValueWriteResultTest : PlatformBaseTest() {

    private fun assertResult(expected: WriteResult, path: String, content: String, vararg key: String) {
        addFileToProject(path, content)
        val tree = TranslationDataLoader.findSources(project).single { it.localeLabel() == "en" }.tree!!
        val value = ReadAction.compute<PsiElement, RuntimeException> { key.fold(tree) { level, name -> level.findChild(name)!! }.value() }
        var result: WriteResult? = null

        WriteCommandAction.runWriteCommandAction(project) { result = TranslationPsi.replaceValue(value, "New", project) }

        Assertions.assertEquals(expected, result)
        if (expected.refused) Assertions.assertEquals(content, textOf(path), "a refused value is left as it is")
        else Assertions.assertTrue("New" in textOf(path), textOf(path))
    }

    private fun textOf(path: String): String = FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text

    @Test
    fun `a JSON text is written`() {
        assertResult(WriteResult.WRITTEN, "locales/en/common.json", """{"title": "Title"}""", "title")
    }

    @Test
    fun `a JSON null is written over`() = assertResult(WriteResult.WRITTEN, "locales/en/common.json", """{"title": null}""", "title")

    @Test
    fun `a JSON number is not a text`() = assertResult(WriteResult.NOT_A_TEXT, "locales/en/common.json", """{"max": 5}""", "max")

    @Test
    fun `a JSON list is kept`() = assertResult(WriteResult.CONFLICT, "locales/en/common.json", """{"days": ["Mon"]}""", "days")

    @Test
    fun `a YAML list is kept`() = assertResult(WriteResult.CONFLICT, "locales/en/common.yml", "days:\n  - Mon\n", "days")

    @Test
    fun `a properties value is written`() = myFixture.runWithConfig(Config()) {
        addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\n")
        assertResult(WriteResult.WRITTEN, "src/main/resources/messages.properties", "home=Home\n", "home")
    }

    @Test
    fun `an expression of a PHP array is not a text`() {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        assertResult(WriteResult.NOT_A_TEXT, "lang/en/messages.php", "<?php\n\nreturn [\n    'year' => date('Y'),\n];\n", "year")
    }

    @Test
    fun `a PHP text is written`() {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        assertResult(WriteResult.WRITTEN, "lang/en/messages.php", "<?php\n\nreturn [\n    'title' => 'Title',\n];\n", "title")
    }

    /** One text cannot fill the forms: it was dropped, and the write reported as done. */
    @Test
    fun `a gettext plural entry is refused`() {
        val getText = PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.plugins.localization"))
        assumeTrue(getText != null && getText.isEnabled, "the GNU GetText plugin is not loaded in this sandbox")
        myFixture.runWithConfig(Config(gettext = true, defaultNs = "messages")) {
            assertResult(
                WriteResult.PLURAL, "src/locales/en/messages.po",
                "msgid \"\"\nmsgstr \"\"\n\"Language: en\\n\"\n\nmsgid \"item\"\nmsgid_plural \"items\"\nmsgstr[0] \"item\"\nmsgstr[1] \"items\"\n",
                "item"
            )
        }
    }

    /** Nothing writes over a value of a TypeScript catalogue yet: the edit was dropped, and reported as done. */
    @Test
    fun `a value of a TypeScript catalogue is refused`() = myFixture.runWithConfig(Config()) {
        assertResult(
            WriteResult.UNSUPPORTED, "src/i18n/translations.ts",
            "export const translations = {\n  en: {\n    title: 'Title',\n  },\n  fr: {\n    title: 'Titre',\n  },\n};\n", "title"
        )
    }

    @Test
    fun `a saved translation tells what became of it`() {
        val content = """{"menu": {"home": "Home"}, "title": "Title"}"""
        addFileToProject("locales/en/common.json", content)
        val source = TranslationDataLoader.findSources(project).single()
        fun save(key: String, overwrite: Boolean = true) =
            DialogViewModel(project).saveTranslation(source, KeysSynchronizer().buildFullKey(key), "New", overwrite)

        Assertions.assertEquals(WriteResult.CONFLICT, save("common:menu"), "the group would be erased")
        Assertions.assertEquals(WriteResult.CONFLICT, save("common:title.short"), "a text holds no key")
        Assertions.assertEquals(WriteResult.KEPT, save("common:title", overwrite = false))
        Assertions.assertEquals(content, textOf("locales/en/common.json"))
        Assertions.assertEquals(WriteResult.WRITTEN, save("common:other"))
    }

    @Test
    fun `a message names the places refused for the same reason together`() {
        val lines = WriteResult.describe(
            listOf("en.json" to WriteResult.CONFLICT, "en.po" to WriteResult.PLURAL, "fr.json" to WriteResult.CONFLICT)
        )

        Assertions.assertEquals(2, lines.size, "$lines")
        Assertions.assertTrue("en.json, fr.json" in lines.first() && WriteResult.CONFLICT.reason() in lines.first(), lines.first())
    }

    @Test
    fun `every refusal tells its reason, and only a refusal`() {
        WriteResult.entries.forEach { Assertions.assertEquals(it.refused, it.reason().isNotEmpty(), it.name) }
        Assertions.assertFalse(WriteResult.KEPT.refused)
    }
}
