package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.hint.HintProvider
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec
import com.intellij.openapi.application.ReadAction
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * The value the tool window shows for a JSON string is its text, not the way the file spells it:
 * `"Say \"hi\""` reads `Say "hi"`, a `\n` a line break, `\u00e9` an `é`.
 *
 * The table writes an edited cell through the JSON writer, which escapes the text again. Shown as
 * spelled, `"Say \"hi\""` came back from an edit as `"Say \\\"hi\\\""`: each edit escaped the
 * value once more. The YAML counterpart is [YamlScalarValuesTest].
 */
class JsonStringValuesTest : PlatformBaseTest() {

    private fun shown(key: String): String? =
        TranslationDataLoader.loadAllTranslations(project)["common:$key"]?.get("en")

    @Test
    fun escapedQuotesShowAsQuotes() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": "Say \"hi\"" }""")

        Assertions.assertEquals("Say \"hi\"", shown("title"))
    }

    @Test
    fun escapedLineBreakAndBackslashShowDecoded() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": "Line\nPath C:\\temp" }""")

        Assertions.assertEquals("Line\nPath C:\\temp", shown("title"))
    }

    @Test
    fun unicodeEscapeShowsItsCharacter() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": "Caf\u00e9" }""")

        Assertions.assertEquals("Café", shown("title"))
    }

    @Test
    fun json5SingleQuotedValueShowsItsText() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json5", "{ title: 'It\\'s' }")

        Assertions.assertEquals("It's", shown("title"))
    }

    @Test
    fun plainValueIsUnchanged() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "menu": { "home": "Home page" } }""")

        Assertions.assertEquals("Home page", shown("menu.home"))
    }

    @Test
    fun editedEscapedValueReadsBackAsTyped() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": "Say \"hi\"" }""")
        val edited = shown("title") + " here"

        val saved = TableViewModel().saveValue(project, "common:title", "en", edited)

        Assertions.assertEquals(true, saved)
        Assertions.assertEquals("Say \"hi\" here", shown("title"), "an edit must not escape the value a second time")
    }

    @Test
    fun aTextTypedOverNullReplacesIt() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": null }""")

        val saved = TableViewModel().saveValue(project, "common:title", "en", "Home")

        Assertions.assertEquals(true, saved)
        Assertions.assertEquals("Home", shown("title"))
    }

    @Test
    fun aNumberOrABooleanKeepsItsType() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "count": 3, "on": true }""")

        Assertions.assertEquals(false, TableViewModel().saveValue(project, "common:count", "en", "three"))
        Assertions.assertEquals(false, TableViewModel().saveValue(project, "common:on", "en", "yes"))
        Assertions.assertEquals("3", shown("count"))
        Assertions.assertEquals("true", shown("on"))
    }

    @Test
    fun aNullShowsAsEmptyAndCountsAsMissing() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": null, "word": "null" }""")

        Assertions.assertEquals("", shown("title"))
        Assertions.assertEquals("null", shown("word"), "a text written \"null\" stays a text")
        Assertions.assertEquals("", TranslationDataLoader.translatedValues(TranslationLoad(project))["common:title"]?.get("en"))
    }

    @Test
    fun aNullIsExportedEmptyAndAnEmptyCellLeavesIt() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": null }""")
        val translations = TranslationDataLoader.loadAllTranslations(project)

        val csv = CsvTranslationCodec.encode(listOf("en"), translations)
        val plan = CsvTranslationCodec.computeImportPlan(translations, listOf("en"), CsvTranslationCodec.parse(csv))

        Assertions.assertFalse(csv.contains("null"), csv)
        Assertions.assertTrue(plan.entries.isEmpty(), "${plan.entries}")
    }

    @Test
    fun theHoverOfANullShowsNoText() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{ "title": null }""")
        myFixture.configureByText("home.ts", "t('common:ti<caret>tle')")

        val hint = ReadAction.compute<String?, RuntimeException> {
            HintProvider().generateDoc(null, myFixture.file.findElementAt(myFixture.caretOffset))
        }

        Assertions.assertNotNull(hint)
        Assertions.assertFalse(hint!!.contains(">null<"), hint)
    }
}
