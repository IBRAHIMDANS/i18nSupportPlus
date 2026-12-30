package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.DamagedTextInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.InconsistentTranslationInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.NumberConsistencyInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.WrongAlphabetInspection
import com.ibrahimdans.i18n.plugin.ide.launchActionAndWait
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.lang.annotation.HighlightSeverity
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** The checks of the characters of a value: its numbers, its alphabet, its damaged characters, its other translations. */
class ValueTextInspectionsTest : PlatformBaseTest() {

    private fun warnings(
        inspection: LocalInspectionTool, reference: String, translated: String, locale: String = "fr", ext: String = "json",
    ): List<String> {
        myFixture.enableInspections(inspection)
        addFileToProject("locales/en/common.$ext", reference)
        myFixture.configureFromExistingVirtualFile(addFileToProject("locales/$locale/common.$ext", translated).virtualFile)
        return myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).mapNotNull { it.description }
    }

    private fun applyFix(name: String): String {
        myFixture.launchActionAndWait(myFixture.getAllQuickFixes().first { it.text == name })
        return myFixture.editor.document.text
    }

    @Test
    fun aChangedNumberIsReported() {
        val found = warnings(
            NumberConsistencyInspection(), """{"trial": "30 days", "price": "1,000.50", "mail": "Ask help@acme.io"}""",
            """{"trial": "3 jours", "price": "1 000,50", "mail": "Écrivez-nous"}""",
        )
        Assertions.assertEquals(
            listOf("Number 3 here, 30 in the reference locale", "Address help@acme.io of the reference locale is missing here"), found,
        )
    }

    @Test
    fun damagedTextIsRepairedInJson() {
        Assertions.assertEquals(
            listOf("Damaged characters: the text should read 'Réglages'"),
            warnings(DamagedTextInspection(), """{"a": "Settings"}""", """{"a": "RÃ©glages"}"""),
        )
        Assertions.assertEquals("""{"a": "Réglages"}""", applyFix("Repair the text"))
    }

    @Test
    fun damagedTextIsRepairedInYaml() {
        warnings(DamagedTextInspection(), "a: Settings\n", "a: RÃ©glages\n", ext = "yml")
        Assertions.assertEquals("a: Réglages\n", applyFix("Repair the text"))
    }

    @Test
    fun aSentenceLeftInEnglishIsReported() {
        val found = warnings(
            WrongAlphabetInspection(), """{"a": "Save all your changes", "b": "Same as the source", "c": "GitHub"}""",
            """{"a": "Save your changes", "b": "Same as the source", "c": "GitHub"}""", locale = "ja",
        )
        Assertions.assertEquals(listOf("No letter of the alphabet of 'ja': the text looks left in another language"), found)
    }

    @Test
    fun aTextTranslatedInTwoWaysTakesTheUsualOne() {
        val found = warnings(
            InconsistentTranslationInspection(), """{"a": "Save", "b": "Save", "c": "Save", "d": "Save", "n_one": "Sheep", "n_other": "Sheep"}""",
            """{"a": "Sauvegarder", "b": "Enregistrer", "c": "Enregistrer", "d": "Save", "n_one": "Mouton", "n_other": "Moutons"}""",
        )
        Assertions.assertEquals(listOf("'Save' is translated 'Enregistrer' under 'b'"), found)
        Assertions.assertTrue(""""a": "Enregistrer"""" in applyFix("Use 'Enregistrer'"))
    }
}
