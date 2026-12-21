package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.check.BundleNewLocale
import com.ibrahimdans.i18n.plugin.check.BundleRename
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.PlatformTestUtil
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** An export's import applied to the project's files and code: a rename, a new key, an update and a new language. */
class BundleImportApplyTest : PlatformBaseTest() {

    @Test
    fun theChosenChangesReachTheFilesAndTheCode() {
        addFileToProject("locales/en/common.json", """{"login": {"title": "Log in"}, "save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"login": {"title": "Se connecter"}, "save": "Garder"}""")
        addFileToProject("src/App.js", "export const a = (t) => t('common:login.title');")
        val choice = BundleImport.Choice(
            values = listOf(
                ImportEntry("common:archive", "en", "Archive", null),
                ImportEntry("common:archive", "fr", "Archiver", null),
                ImportEntry("common:save", "fr", "Enregistrer", "Garder"),
            ),
            renames = listOf(
                BundleRename("common:login.title", "common:login.heading", listOf(ImportEntry("common:login.heading", "fr", "Connexion", "Se connecter"))),
            ),
            newLocales = listOf(BundleNewLocale("de_DE", "de", listOf(ImportEntry("common:save", "de", "Speichern", null)))),
        )
        // Rename values travel with the rename in a real choice: [BundleImport.choiceOf] puts them in [values].
        val applied = choice.copy(values = choice.values + choice.renames.flatMap { it.values })

        TestDialogManager.setTestDialog(TestDialog.OK)
        try {
            val done = ApplicationManager.getApplication().executeOnPooledThread<Unit> {
                runBlocking { BundleImport.apply(project, applied, ModuleScope(null)) }
            }
            PlatformTestUtil.waitWithEventsDispatching("the import never ended", { done.isDone }, 60)
            done.get()
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }

        val translations = TranslationDataLoader.loadAllTranslations(project)
        Assertions.assertEquals(mapOf("en" to "Log in", "fr" to "Connexion"), translations["common:login.heading"])
        Assertions.assertNull(translations["common:login.title"], "renamed, not copied")
        Assertions.assertEquals(mapOf("en" to "Archive", "fr" to "Archiver"), translations["common:archive"])
        Assertions.assertEquals(mapOf("en" to "Save", "fr" to "Enregistrer", "de" to "Speichern"), translations["common:save"])
        Assertions.assertNotNull(myFixture.findFileInTempDir("locales/de/common.json"), "the new language's file, laid out as the reference's")
        Assertions.assertEquals("export const a = (t) => t('common:login.heading');", FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir("src/App.js"))!!.text)
    }
}
