package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationRow
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** The preview of [CleanupUnusedKeysAction]: what it shows, and that no stray key press deletes. */
class CleanupPreviewDialogTest : PlatformBaseTest() {

    private val action = CleanupUnusedKeysAction()

    private fun orphan(key: String, vararg values: Pair<String, String>): Orphan = null to TranslationRow(key, mapOf(*values))

    private fun withDialog(vararg orphans: Orphan, test: (CleanupPreviewDialog) -> Unit) {
        val dialog = CleanupPreviewDialog(project, action.candidates(project, orphans.toList()))
        try {
            test(dialog)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun cancelIsTheDefaultButtonAndHasTheFocus() = withDialog(orphan("a", "en" to "A")) { dialog ->
        Assertions.assertEquals(dialog.cancelButton, dialog.preferredFocusedComponent)
        // The mark the platform reads when it creates the buttons: headless, none becomes the default.
        Assertions.assertEquals(true, dialog.cancelButton!!.action.getValue(DialogWrapper.DEFAULT_ACTION))
        Assertions.assertNull(dialog.deleteButton!!.action.getValue(DialogWrapper.DEFAULT_ACTION))
    }

    @Test
    fun theDeleteButtonSaysHowManyAndIsDisabledWithNoSelection() =
        withDialog(orphan("a", "en" to "A"), orphan("b", "en" to "B")) { dialog ->
            Assertions.assertEquals(PluginBundle.message("action.cleanup.preview.delete", 2), dialog.deleteButton!!.text)
            Assertions.assertTrue(dialog.isOKActionEnabled)

            dialog.check(false)
            Assertions.assertEquals(emptyList<Any>(), dialog.selected())
            Assertions.assertFalse(dialog.isOKActionEnabled)
        }

    @Test
    fun aRowShowsTheReferenceValueAndNamesTheReferenceLocaleFirst() {
        val candidate = action.candidates(project, listOf(orphan("menu.home", "de" to "Start", "en" to "Home"))).single()
        Assertions.assertEquals("Home", candidate.reference)
        Assertions.assertEquals(listOf("en", "de"), candidate.locales)
    }

    /** In a monorepo each module is deleted on its own; the preview promises one undo for all. */
    @Test
    fun aSingleUndoRestoresTheKeysOfEveryModule() {
        val modules = listOf("web", "admin").map { ModuleConfig(name = it, rootDirectory = "apps/$it") }
        myFixture.runWithConfig(Config(modules = modules)) {
            val content = """{"dead":"Dead","kept":"Kept"}"""
            val files = modules.map { myFixture.addFileToProject("${it.rootDirectory}/locales/en/common.json", content) }

            action.delete(project, modules.map { it to TranslationRow("common:dead", mapOf("en" to "Dead")) })
            files.forEach { Assertions.assertFalse(it.text.contains("dead"), it.text) }

            TestDialogManager.setTestDialog(TestDialog.OK)
            try {
                UndoManager.getInstance(project).undo(null)
            } finally {
                TestDialogManager.setTestDialog(TestDialog.DEFAULT)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            Assertions.assertEquals(listOf(content, content), files.map { it.text })
        }
    }

    /** The notification may be clicked long after the count. */
    @Test
    fun aKeyUsedOrRemovedSinceTheCountIsNoLongerOffered() {
        addFileToProject("locales/en/common.json", """{"dead":"Dead","used":"Used"}""")
        addFileToProject("src/app.js", "i18n.t('common:used')")
        val counted = listOf("common:dead", "common:used", "common:removed").map { orphan(it, "en" to "x") }

        Assertions.assertEquals(listOf("common:dead"), action.stillOrphans(project, counted).map { it.second.key })
    }
}
