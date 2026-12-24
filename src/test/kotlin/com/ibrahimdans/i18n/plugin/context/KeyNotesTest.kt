package com.ibrahimdans.i18n.plugin.context

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.RenameI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.TranslationKeyDeletion
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewMove
import com.ibrahimdans.i18n.plugin.review.ReviewSpot
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * What the team writes about a key: kept in one file, told to the engines and the agents, following the
 * key when it is renamed, moved or deleted.
 */
class KeyNotesTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")
    private val save = ReviewKey("common", "button.save")
    private val note = KeyNote("Button at the end of the form", 12)

    @AfterEach
    fun reset() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
    }

    private fun root(): VirtualFile = ReviewLocation.rootOf(project, null)!!

    private fun write(vararg notes: Pair<ReviewKey, KeyNote>) = WriteCommandAction.runWriteCommandAction(project) {
        notes.forEach { (key, note) -> Assertions.assertTrue(KeyNotes.set(root(), key, note)) }
    }

    private fun fileText(): String? =
        root().findChild(KeyNotes.FILE_NAME)?.let { FileDocumentManager.getInstance().getDocument(it)!!.text }

    private fun seed() {
        addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "cancel": "Cancel"}}""")
        addFileToProject("locales/fr/common.json", """{"button": {"save": "Enregistrer", "cancel": ""}}""")
    }

    private fun dialog(key: String, act: (TranslationDialog) -> Unit) {
        val dialog = TranslationDialog(project, KeysSynchronizer().buildFullKey(key, config), Mode.EDIT)
        try {
            act(dialog)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun `the file is sorted, one property a line, and forgets an emptied note`() {
        write(save to note, ReviewKey("common", "button.cancel") to KeyNote("Closes the form"))

        Assertions.assertEquals(
            """
            {
              "version": 1,
              "keys": {
                "common:button.cancel": {
                  "description": "Closes the form"
                },
                "common:button.save": {
                  "description": "Button at the end of the form",
                  "maxLength": 12
                }
              }
            }

            """.trimIndent(),
            fileText()
        )
        write(save to KeyNote())
        Assertions.assertEquals(setOf(ReviewKey("common", "button.cancel")), KeyNotes.of(root()).keys)
    }

    @Test
    fun `what an entry holds besides is kept, and a file that cannot be read is not written over`() {
        val file = addFileToProject(KeyNotes.FILE_NAME, """{"keys": {"common:button.save": {"screenshot": "a.png"}}}""").virtualFile
        write(save to note)
        Assertions.assertTrue("\"screenshot\": \"a.png\"" in fileText()!!, fileText())

        val broken = "{\n<<<<<<< HEAD\n"
        WriteCommandAction.runWriteCommandAction(project) {
            FileDocumentManager.getInstance().getDocument(file)!!.setText(broken)
            Assertions.assertFalse(KeyNotes.set(root(), save, note))
        }
        Assertions.assertEquals(broken, fileText())
        Assertions.assertEquals(emptyMap<ReviewKey, KeyNote>(), KeyNotes.of(root()))
    }

    @Test
    fun `an entry that cannot be read is written back, and a new note on its key replaces it`() {
        addFileToProject(KeyNotes.FILE_NAME, """{"keys": {"common:a": "free text", "no namespace": {"description": "x"}}}""")

        write(save to note)
        Assertions.assertTrue("\"common:a\": \"free text\"" in fileText()!!, fileText())
        Assertions.assertTrue("\"no namespace\"" in fileText()!!, fileText())

        write(ReviewKey("common", "a") to note)
        Assertions.assertFalse("free text" in fileText()!!, fileText())
    }

    @Test
    fun `an entry that cannot be read follows its key when it is renamed or deleted`() {
        addFileToProject(KeyNotes.FILE_NAME, """{"keys": {"common:a": "free text"}}""")
        val from = ReviewSpot(root(), "en", ReviewKey("common", "a"))
        val to = ReviewKey("common", "b")

        WriteCommandAction.runWriteCommandAction(project) {
            Assertions.assertTrue(ReviewMigration.move(project, listOf(ReviewMove(from, to))))
        }

        Assertions.assertTrue("\"common:b\": \"free text\"" in fileText()!!, fileText())
        Assertions.assertFalse("common:a" in fileText()!!, fileText())

        WriteCommandAction.runWriteCommandAction(project) {
            Assertions.assertTrue(ReviewMigration.remove(project, listOf(ReviewSpot(root(), "en", to))))
        }

        Assertions.assertFalse("free text" in fileText()!!, fileText())
    }

    @Test
    fun `the properties of a later version at the root of the file are written back where they were`() {
        addFileToProject(KeyNotes.FILE_NAME, """{"owner": "later", "keys": {}, "note": null}""")

        write(save to note)

        val written = fileText()!!
        Assertions.assertTrue(written.indexOf("\"owner\": \"later\"") in 0 until written.indexOf("\"keys\""), written)
        Assertions.assertTrue(written.indexOf("\"note\": null") > written.indexOf("\"keys\""), written)
    }

    @Test
    fun `the file is no translation file`() = myFixture.runWithConfig(Config(translationsRoot = "/")) {
        write(save to note)
        val sources = project.service<LocalizationSourceService>().findAllSources(project)
        Assertions.assertTrue(sources.none { KeyNotes.FILE_NAME in it.displayPath }, "${sources.map { it.displayPath }}")
    }

    @Test
    fun `a renamed key keeps its note, one level up too`() {
        seed()
        write(save to note)
        myFixture.configureByText("First.js", "export const a = (t) => t('common:button.sa<caret>ve');")
        TestDialogManager.setTestInputDialog(object : TestInputDialog {
            override fun show(message: String): String = "store"
            override fun show(message: String, validator: InputValidator?): String = "store"
        })
        TestDialogManager.setTestDialog { Messages.YES }

        RenameI18nKeyHandler().invoke(project, myFixture.editor, myFixture.file, DataContext.EMPTY_CONTEXT)

        Assertions.assertEquals(mapOf(ReviewKey("common", "button.store") to note), KeyNotes.of(root()))
        Assertions.assertNull(ReviewLocation.directoryOf(root()), "no reviews turned on")
    }

    @Test
    fun `a moved key keeps its note`() {
        seed()
        addFileToProject("locales/en/profile.json", "{}")
        addFileToProject("locales/fr/profile.json", "{}")
        write(save to note)
        val leaves = listOf("en", "fr").map { locale ->
            val file = PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir("locales/$locale/common.json")) as JsonFile
            ((file.topLevelValue as JsonObject).findProperty("button")!!.value as JsonObject).findProperty("save")!!.value!!
        }

        WriteCommandAction.runWriteCommandAction(project) {
            MoveI18nKeyHandler().execute(project, leaves, emptyList(), listOf(Literal("button"), Literal("save")), "profile")
        }

        Assertions.assertEquals(mapOf(ReviewKey("profile", "button.save") to note), KeyNotes.of(root()))
    }

    @Test
    fun `a deleted key loses its note`() = myFixture.runWithConfig(config) {
        seed()
        val cancel = ReviewKey("common", "button.cancel")
        write(save to note, cancel to KeyNote("Closes the form"))

        TranslationKeyDeletion.deleteKeys(project, listOf("common:button.save"))

        Assertions.assertEquals(setOf(cancel), KeyNotes.of(root()).keys)
    }

    @Test
    fun `the dialog shows the note, keeps the one typed, and writes no file without one`() = myFixture.runWithConfig(config) {
        seed()
        dialog("common:button.save") { it.confirm() }
        Assertions.assertNull(fileText(), "a project without notes stays without the file")

        dialog("common:button.save") {
            it.setNote("Button at the end of the form", "12")
            it.confirm()
        }
        Assertions.assertEquals(mapOf(save to note), KeyNotes.of(root()))

        dialog("common:button.save") {
            Assertions.assertEquals(note, it.noteShown)
            it.setNote("")
            it.confirm()
        }
        Assertions.assertEquals(emptyMap<ReviewKey, KeyNote>(), KeyNotes.of(root()))
    }

    @Test
    fun `a plural form reads the note of another one`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"item_one": "{{count}} item", "item_other": "{{count}} items", "item": "Item"}""")
        write(ReviewKey("common", "item_other") to note)

        dialog("common:item_one") { Assertions.assertEquals(note, it.noteShown) }
        dialog("common:item") { Assertions.assertEquals(KeyNote(), it.noteShown) }
        Assertions.assertEquals(note, KeyNotes.noteFor(KeyNotes.spelled(project, null), "common:item_few", config.pluralSeparator))
    }

    @Test
    fun `the engine and the agents are told the note`() = myFixture.runWithConfig(config) {
        seed()
        write(ReviewKey("common", "button.cancel") to KeyNote("Closes the form.\nNever saves.", 10))
        val notes = KeyNotes.spelled(project, null)
        fun context(vararg keys: String) = MachineFill.contextOf(keys.map { MachineFill.Item(it, "x") }, config = config, notes = notes)

        Assertions.assertTrue(
            context("common:button.cancel").endsWith("Notes from the team: Closes the form. Never saves. At most 10 characters"), context("common:button.cancel")
        )
        Assertions.assertTrue(
            "common:button.cancel (Closes the form. Never saves. At most 10 characters)" in context("common:button.cancel", "common:button.save"),
            context("common:button.cancel", "common:button.save")
        )
        Assertions.assertFalse("Notes" in context("common:button.save"))

        val item = TranslationAgentTools(project).missing(null, "fr", 10).items.single()
        Assertions.assertEquals("common:button.cancel", item.key)
        Assertions.assertEquals(10, item.maxLength)
        Assertions.assertEquals("Closes the form.\nNever saves.", item.description)
    }
}
