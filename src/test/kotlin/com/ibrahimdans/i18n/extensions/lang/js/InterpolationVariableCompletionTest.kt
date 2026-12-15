package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.codeInsight.lookup.LookupElementPresentation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** In `t('greeting', { | })`, the variables of the key's value are offered. */
class InterpolationVariableCompletionTest : PlatformBaseTest() {

    private fun variablesAt(call: String): List<String> {
        var names = emptyList<String>()
        myFixture.runWithConfig(Config(defaultNs = "translation")) {
            myFixture.addFileToProject("en/translation.json", """{"greeting": "Hello {{name}} from {{place}}", "plain": "Hello"}""")
            myFixture.configureByText("App.tsx", "import { useTranslation } from 'react-i18next';\nconst { t } = useTranslation();\nexport const x = $call;")
            myFixture.completeBasic()
            names = myFixture.lookupElements.orEmpty()
                .filter { LookupElementPresentation.renderElement(it).typeText == "translation variable" }
                .map { it.lookupString }
        }
        return names
    }

    @Test
    fun theValueVariablesAreOffered() {
        assertEquals(listOf("name", "place"), variablesAt("t('greeting', { <caret> })"))
    }

    @Test
    fun aVariableAlreadyPassedIsNotOfferedAgain() {
        assertEquals(listOf("place"), variablesAt("t('greeting', { name: 'Ada', <caret> })"))
    }

    @Test
    fun theVariablesAreOfferedUnderReplace() {
        assertEquals(listOf("name", "place"), variablesAt("t('greeting', { replace: { <caret> } })"))
    }

    @Test
    fun nothingIsOfferedInAPropertyValue() {
        assertTrue(variablesAt("t('greeting', { name: <caret> })").isEmpty())
    }

    @Test
    fun choosingAVariableWritesItsName() {
        myFixture.runWithConfig(Config(defaultNs = "translation")) {
            myFixture.addFileToProject("en/translation.json", """{"greeting": "Hello {{name}}"}""")
            myFixture.configureByText("App.tsx", "import { useTranslation } from 'react-i18next';\nconst { t } = useTranslation();\nexport const x = t('greeting', { na<caret> });")
            myFixture.completeBasic()
            assertTrue(myFixture.editor.document.text.contains("t('greeting', { name: "), myFixture.editor.document.text)
        }
    }
}
