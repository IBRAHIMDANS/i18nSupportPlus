package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.edit.ValueReplacement
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** *Replace in Translation Values*: the locale asked, the rows checked, one undo; a value edited since is left alone. */
class ReplaceInValuesActionTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun changes(locale: String?) =
        ReplaceInValuesAction.changesOf(TranslationDataLoader.loadAllTranslations(project, null), locale, ValueReplacement("chariot", "panier"))

    @Test
    fun `the checked values of the locale are replaced, in one undo`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"cart": "chariot", "empty": "Empty"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"cart": "Mon chariot", "empty": "Votre chariot est vide", "chariot": "Voir"}""")
        myFixture.openFileInEditor(fr.virtualFile)

        Assertions.assertEquals(3, changes(null).size)
        val found = changes("fr")
        Assertions.assertEquals(listOf("common:cart" to "Mon panier", "common:empty" to "Votre panier est vide"), found.map { it.key to it.after })
        val preview = ReplaceInValuesPreview(project, found)
        try {
            Assertions.assertEquals(found, preview.selected())
            Assertions.assertTrue(preview.isOKActionEnabled)
            preview.check(false)
            Assertions.assertFalse(preview.isOKActionEnabled, "nothing to write")
        } finally {
            Disposer.dispose(preview.disposable)
        }

        ReplaceInValuesAction.write(project, null, found.take(1))

        val written = """{"cart": "Mon panier", "empty": "Votre chariot est vide", "chariot": "Voir"}"""
        Assertions.assertEquals(written, myFixture.editor.document.text)
        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)
        Assertions.assertTrue("Mon chariot" in myFixture.editor.document.text)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    @Test
    fun `a value edited since the preview is left as it is`() = myFixture.runWithConfig(config) {
        val fr = addFileToProject("locales/fr/common.json", """{"cart": "Mon chariot"}""")
        val stale = changes("fr").map { it.copy(before = "Le chariot") }

        ReplaceInValuesAction.write(project, null, stale)

        Assertions.assertEquals("""{"cart": "Mon chariot"}""", fr.text)
    }
}
