package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.actions.FillMissingTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.inspection.KeyMaxLengthInspection
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.Cancellation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.translate.Translation
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.translate.TranslationRequest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.WriteCommandAction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** A value longer than the maximum length of its key is reported, with the fix translating it again where an engine is on. */
class KeyMaxLengthInspectionTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")
    private val translator = FillMissingTranslationsAction.machineTranslator

    @AfterEach
    fun cleanUp() {
        FillMissingTranslationsAction.machineTranslator = translator
        WriteCommandAction.runWriteCommandAction(project) {
            ReviewLocation.rootOf(project, null)?.findChild(KeyNotes.FILE_NAME)?.delete(this)
        }
    }

    private fun limit(path: String, length: Int) = WriteCommandAction.runWriteCommandAction(project) {
        Assertions.assertTrue(KeyNotes.set(ReviewLocation.rootOf(project, null)!!, ReviewKey("common", path), KeyNote(maxLength = length)))
    }

    private fun warnings(path: String, content: String): List<String> {
        myFixture.enableInspections(KeyMaxLengthInspection())
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject(path, content).virtualFile)
        return myFixture.doHighlighting().mapNotNull { it.description }.filter { "this key allows" in it }
    }

    @Test
    fun aValueOverTheLimitIsReported() = myFixture.runWithConfig(config) {
        limit("save", 10)
        Assertions.assertEquals(
            listOf("Translation is 11 characters long, and this key allows 10"),
            warnings("locales/fr/common.json", """{"save": "Enregistrer", "cancel": "Annuler tout de suite"}""")
        )
    }

    @Test
    fun aValueWithinTheLimitIsNot_variablesAsideAndIcuUnread() = myFixture.runWithConfig(config) {
        limit("save", 11)
        limit("hello", 7)
        limit("count", 5)
        Assertions.assertEquals(
            emptyList<String>(),
            warnings(
                "locales/fr/common.json",
                """{"save": "Enregistrer", "hello": "Bonjour {{firstName}}", "count": "{n, plural, one {# fichier} other {# fichiers}}"}"""
            )
        )
    }

    @Test
    fun aPluralFormFollowsTheLimitOfItsGroup() = myFixture.runWithConfig(config) {
        limit("item_other", 5)
        Assertions.assertEquals(1, warnings("locales/fr/common.json", """{"item_one": "élément", "item_other": "élt"}""").size)
    }

    @Test
    fun theValueIsTranslatedAgainOnlyWithAnEngineAndOutsideTheReference() = myFixture.runWithConfig(config) {
        limit("save", 3)
        val fix = PluginBundle.message("inspection.retranslate.fix")
        myFixture.addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        FillMissingTranslationsAction.machineTranslator = { null }
        Assertions.assertEquals(1, warnings("locales/fr/common.json", """{"save": "Enreg<caret>istrer"}""").size)
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("Enreg"))
        Assertions.assertTrue(myFixture.filterAvailableIntentions(fix).isEmpty(), "no engine")

        FillMissingTranslationsAction.machineTranslator = {
            object : TranslationProvider {
                override fun translate(request: TranslationRequest, cancellation: Cancellation?): List<Translation> = error("not asked before the fix runs")
            }
        }
        Assertions.assertEquals(1, warnings("locales/de/common.json", """{"save": "Speichern"}""").size)
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("Speich"))
        Assertions.assertEquals(1, myFixture.filterAvailableIntentions(fix).size)

        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir("locales/en/common.json"))
        Assertions.assertEquals(1, myFixture.doHighlighting().count { "this key allows" in it.description.orEmpty() }, "the reference is checked too")
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("Save"))
        Assertions.assertTrue(myFixture.filterAvailableIntentions(fix).isEmpty(), "nothing to translate the reference from")
    }
}
