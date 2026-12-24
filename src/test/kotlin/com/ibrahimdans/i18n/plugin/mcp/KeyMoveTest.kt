package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * An agent moves a key to another namespace as the IDE's action does, without a dialog: refused where a
 * person would be refused or asked, the calls it cannot rewrite told.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class KeyMoveTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun plan(key: String, namespace: String): KeyMove.Plan = offEdt { KeyMove(project).plan(null, key, namespace) }

    private fun refusal(key: String, namespace: String): String =
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan(key, namespace) }.message.orEmpty()

    private fun text(file: PsiFile): String = FileDocumentManager.getInstance().getDocument(file.virtualFile)!!.text

    private fun compact(file: PsiFile): String = text(file).filterNot { it.isWhitespace() }

    @Test
    fun `a move follows every locale and call, in one undoable command`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "ok": "OK"}}""")
        val fr = addFileToProject("locales/fr/common.json", """{"button": {"save": "Enregistrer", "ok": "OK"}}""")
        val ui = addFileToProject("locales/en/ui.json", "{}")
        addFileToProject("locales/fr/ui.json", "{}")
        val app = addFileToProject("src/App.tsx", "const a = t('common:button.save');")

        val result = KeyMove(project).apply(plan("common:button.save", "ui"))

        Assertions.assertEquals("ui:button.save", result.newKey)
        Assertions.assertEquals(listOf("en/common.json", "en/ui.json", "fr/common.json", "fr/ui.json"), result.files)
        Assertions.assertEquals(listOf("src/App.tsx"), result.codeFiles)
        Assertions.assertEquals(emptyList<String>(), result.notRewritten)
        Assertions.assertEquals("""{"button":{"ok":"OK"}}""", compact(en))
        Assertions.assertEquals("""{"button":{"ok":"OK"}}""", compact(fr))
        Assertions.assertTrue("Save" in text(ui), text(ui))
        Assertions.assertEquals("const a = t('ui:button.save');", text(app))

        myFixture.openFileInEditor(en.virtualFile)
        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)
        Assertions.assertTrue("Save" in text(en), "one Ctrl+Z: ${text(en)}")
        Assertions.assertEquals("const a = t('common:button.save');", text(app))
    }

    @Test
    fun `a call that cannot name the new namespace is told`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "ok": "OK"}}""")
        addFileToProject("locales/en/ui.json", "{}")
        val prefix = addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('common', { keyPrefix: 'button' }); return t('save'); };",
        )
        val before = text(prefix)

        val result = KeyMove(project).apply(plan("common:button.save", "ui"))

        Assertions.assertEquals(listOf("Prefix.tsx:2"), result.notRewritten)
        Assertions.assertEquals(emptyList<String>(), result.codeFiles)
        Assertions.assertEquals(before, text(prefix))
    }

    @Test
    fun `a plural group moves whole, named by its group`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"item_one": "Item", "item_other": "Items", "ok": "OK"}""")
        val ui = addFileToProject("locales/en/ui.json", "{}")

        val result = KeyMove(project).apply(plan("common:item", "ui"))

        Assertions.assertEquals("ui:item", result.newKey)
        Assertions.assertEquals("""{"ok":"OK"}""", compact(en))
        Assertions.assertTrue("item_one" in text(ui) && "item_other" in text(ui), text(ui))
    }

    @Test
    fun `an unknown key or namespace, or the key's own one, is refused`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        addFileToProject("locales/en/ui.json", "{}")

        Assertions.assertTrue(refusal("common:nowhere", "ui").startsWith(KeyMaintenanceTools.UNKNOWN_KEY))
        Assertions.assertTrue("common, ui" in refusal("common:title", "../ui"))
        Assertions.assertTrue("already in 'common'" in refusal("common:title", "common"))
    }

    @Test
    fun `a key the target holds, or that a text or group there blocks, is refused and nothing written`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"title": "Title", "user": {"name": "Name"}, "menu": "Menu"}""")
        val ui = addFileToProject("locales/en/ui.json", """{"title": "Other", "user": "User", "menu": {"open": "Open"}}""")
        val before = text(en) to text(ui)

        Assertions.assertTrue("'ui:title' already exists" in refusal("common:title", "ui"))
        Assertions.assertTrue("en/ui.json" in refusal("common:user.name", "ui"))
        Assertions.assertTrue("en/ui.json" in refusal("common:menu", "ui"))
        Assertions.assertEquals(before, text(en) to text(ui))
    }

    @Test
    fun `a key inherited through a YAML merge is refused with the file inheriting it`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.yml", "defaults: &defaults\n  save: Save\nmenu:\n  <<: *defaults\n")
        addFileToProject("locales/en/ui.yml", "ok: OK\n")

        Assertions.assertTrue("en/common.yml" in refusal("common:menu.save", "ui"))
    }

    /** It answered "moved" while the key was still in its files, and left a copy in those that took it. */
    @Test
    fun `a move one file refuses is refused with its reason, and no copy is left`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"user": {"name": "Name"}, "ok": "OK"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"user": {"name": "Nom"}, "ok": "OK"}""")
        for (locale in listOf("en", "fr")) addFileToProject("locales/$locale/ui.json", "{}")
        val taking = addFileToProject("locales/en/blocked.json", """{"title": "Title"}""")
        val refusing = addFileToProject("locales/fr/blocked.json", """{"user": "Utilisateur"}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:user.name');")
        val seeded = listOf(en, fr, taking, refusing, app)
        val before = seeded.map(::compact)
        // The plan itself refuses such a target: its files are swapped, for the write to meet the refusal.
        val plan = plan("common:user.name", "ui").run {
            val targets = ReadAction.compute<Map<PsiElement, MoveI18nKeyHandler.MoveTarget>, RuntimeException> {
                MoveI18nKeyHandler().planTargets(project, leaves, "blocked")
            }
            KeyMove.Plan(key, newKey, "blocked", resolved, leaves, targets, usages, notRewritten, files, code, stamps)
        }

        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { KeyMove(project).apply(plan) }.message.orEmpty()

        Assertions.assertTrue("fr/blocked.json" in refused && WriteResult.CONFLICT.reason() in refused, refused)
        Assertions.assertEquals(before, seeded.map(::compact))
    }

    @Test
    fun `a file changed between the plan and the move is not written over`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"title": "Title", "ok": "OK"}""")
        val ui = addFileToProject("locales/en/ui.json", "{}")
        val app = addFileToProject("src/App.tsx", "const a = t('common:title');")

        for (edited in listOf(en, app)) {
            val plan = plan("common:title", "ui")
            WriteCommandAction.runWriteCommandAction(project) {
                val document = FileDocumentManager.getInstance().getDocument(edited.virtualFile)!!
                document.insertString(document.textLength, "\n")
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { KeyMove(project).apply(plan) }
            Assertions.assertEquals(KeyMove.CHANGED, refused.message)
        }
        Assertions.assertTrue("Title" in text(en), text(en))
        Assertions.assertEquals("{}", text(ui))
    }
}
