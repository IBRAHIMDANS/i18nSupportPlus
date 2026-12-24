package com.ibrahimdans.i18n.plugin.ide.folding

import com.ibrahimdans.i18n.extensions.lang.js.JsFoldingBuilder
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ReadAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A `<Trans i18nKey>` folds its value alone, never the call enclosing the element. */
internal class FoldingTransAttributeTest : PlatformBaseTest() {

    private val config = Config(foldingPreferredLanguage = "en", foldingMaxLength = 20, foldingEnabled = true)

    private fun assertOnlyTheValueFolds(code: String) = myFixture.runWithConfig(config) {
        addFileToProject("assets/en/test.json", """{"a": "Alpha"}""")
        myFixture.configureByText("Trans.tsx", code)

        val regions = ReadAction.compute<List<Pair<String, String>>, RuntimeException> {
            val text = myFixture.editor.document.text
            JsFoldingBuilder()
                .buildFoldRegions(myFixture.file, myFixture.editor.document, false)
                .map { it.range.substring(text) to it.placeholderText.orEmpty() }
        }

        assertEquals(listOf("\"test:a\"" to "Alpha"), regions)
    }

    @Test
    fun transInAMap() = assertOnlyTheValueFolds("""const list = items.map(i => <li><Trans i18nKey="test:a"/></li>);""")

    @Test
    fun transInARenderCall() = assertOnlyTheValueFolds("""render(<Trans i18nKey="test:a"/>);""")

    @Test
    fun transInAUseMemo() = assertOnlyTheValueFolds("""const title = useMemo(() => <Trans i18nKey="test:a"/>, []);""")
}
