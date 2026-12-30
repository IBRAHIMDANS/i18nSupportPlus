package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.awt.RelativePoint
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import javax.swing.JPanel

/** The editor's actions on a key, from a row of the table. */
class TableKeyActionsTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")
    private var refreshed = 0
    private fun actions() = TableKeyActions(project, null) { refreshed++ }

    @AfterEach
    fun resetDialogs() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
    }

    private fun textOf(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    private fun answer(name: String) {
        TestDialogManager.setTestInputDialog(object : TestInputDialog {
            override fun show(message: String): String = name
            override fun show(message: String, validator: InputValidator?): String = name
        })
        TestDialogManager.setTestDialog { Messages.YES }
    }

    @Test
    fun `keys are copied as the code writes them, one per line`() = myFixture.runWithConfig(config) {
        actions().copy(listOf("common:menu.home", "title"))
        Assertions.assertEquals("common:menu.home\ntitle", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
    }

    @Test
    fun `keys are copied with their translations as a sheet`() = myFixture.runWithConfig(config) {
        val rows = listOf(
            TranslationRow("a", mapOf("en" to "Save", "fr" to "Enregistrer")),
            TranslationRow("b", mapOf("en" to "Say \"hi\"\nnow")),
        )
        actions().copyWithTranslations(rows, listOf("en", "fr"))
        Assertions.assertEquals(
            "key\ten\tfr\na\tSave\tEnregistrer\nb\t\"Say \"\"hi\"\"\nnow\"\t",
            CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor),
        )
    }

    @Test
    fun `a duplicated key takes its text in every locale, a plural all its forms`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save", "item_one": "Item", "item_other": "Items"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val other = addFileToProject("locales/en/admin.json", """{"save": "Keep"}""")

        answer("store")
        actions().duplicate("common:save")
        answer("product")
        actions().duplicate("common:item_other")

        val spaces = Regex("\\s+")
        Assertions.assertEquals(
            """{"save":"Save","item_one":"Item","item_other":"Items","store":"Save","product_one":"Item","product_other":"Items"}""",
            textOf(en).replace(spaces, ""),
        )
        Assertions.assertEquals("""{"save":"Enregistrer","store":"Enregistrer"}""", textOf(fr).replace(spaces, ""))
        Assertions.assertEquals("""{"save": "Keep"}""", textOf(other))
        Assertions.assertEquals(2, refreshed)
    }

    @Test
    fun `a key is not duplicated over another one`() = myFixture.runWithConfig(config) {
        val text = """{"save": "Save", "menu": {"home": "Home"}, "item_one": "Item"}"""
        val en = addFileToProject("locales/en/common.json", text)
        listOf("menu", "menu.home", "save.all", "item", "a..b", "").forEach {
            answer(it)
            actions().duplicate("common:save")
        }
        Assertions.assertEquals(text, textOf(en))
        Assertions.assertEquals(0, refreshed)
    }

    @Test
    fun `a rename follows every locale and call, a plural form taking its group`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save", "item_one": "Item", "item_other": "Items"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:save'); const b = t('common:item', { count: 1 });")

        answer("store")
        actions().rename("common:save")
        answer("product")
        actions().rename("common:item_one")

        Assertions.assertEquals("""{"store": "Save", "product_one": "Item", "product_other": "Items"}""", textOf(en))
        Assertions.assertEquals("""{"store": "Enregistrer"}""", textOf(fr))
        Assertions.assertEquals("const a = t('common:store'); const b = t('common:product', { count: 1 });", textOf(app))
        Assertions.assertEquals(2, refreshed)
    }

    /** Both lines of a key written twice follow, however they spell it, and its neighbour does not. */
    @Test
    fun `a key of a resource bundle is renamed in every locale and call`() = myFixture.runWithConfig(Config()) {
        val default = addFileToProject("src/main/resources/messages.properties", "user.name=Name\nuser.na\\u006de : Again\nuser.names=Names\n")
        val fr = addFileToProject("src/main/resources/messages_fr.properties", "user.name=Nom\n")
        val app = addFileToProject("src/App.ts", "const a = t('user.name');")

        answer("label")
        actions().rename("user.name")

        Assertions.assertEquals("user.label=Name\nuser.label : Again\nuser.names=Names\n", textOf(default))
        Assertions.assertEquals("user.label=Nom\n", textOf(fr))
        Assertions.assertEquals("const a = t('user.label');", textOf(app))
    }

    @Test
    fun `a rename tells the default file of the bundle still holding the old key`() = myFixture.runWithConfig(Config()) {
        addFileToProject("src/main/resources/messages.properties", "home=Home\n")
        addFileToProject("src/main/resources/messages_en.properties", "home=Home\n")
        addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\n")
        val shown = mutableListOf<String>()

        answer("start")
        TestDialogManager.setTestDialog { shown += it; Messages.YES }
        actions().rename("home")

        Assertions.assertTrue("resources/messages.properties: home" in shown.last(), "$shown")
    }

    @Test
    fun `a group of a resource bundle is renamed in each of its keys`() = myFixture.runWithConfig(Config()) {
        val default = addFileToProject("src/main/resources/messages.properties", "user.name=Name\nusername=Login\nuser.city=City\n")
        val fr = addFileToProject("src/main/resources/messages_fr.properties", "user.city=Ville\n")
        val app = addFileToProject("src/App.ts", "const a = t('user.name');")

        answer("my account")
        actions().renameGroup("user")

        Assertions.assertEquals("my\\ account.name=Name\nusername=Login\nmy\\ account.city=City\n", textOf(default))
        Assertions.assertEquals("my\\ account.city=Ville\n", textOf(fr))
        Assertions.assertEquals("const a = t('my account.name');", textOf(app))
    }

    @Test
    fun `a Laravel key and its group are renamed in every locale and call`() = myFixture.runWithConfig(Config()) {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        val en = addFileToProject("lang/en/messages.php", "<?php\nreturn ['title' => 'Title', 'auth' => ['failed' => 'Failed']];\n")
        val fr = addFileToProject("lang/fr/messages.php", "<?php\nreturn ['title' => 'Titre', 'auth' => ['failed' => 'Raté']];\n")
        val app = addFileToProject("app/Home.php", "<?php echo __('messages.title') . __('messages.auth.failed');")

        answer("heading")
        actions().rename("messages:title")
        answer("login")
        actions().renameGroup("messages:auth")

        Assertions.assertEquals("<?php\nreturn ['heading' => 'Title', 'login' => ['failed' => 'Failed']];\n", textOf(en))
        Assertions.assertEquals("<?php\nreturn ['heading' => 'Titre', 'login' => ['failed' => 'Raté']];\n", textOf(fr))
        Assertions.assertEquals("<?php echo __('messages.heading') . __('messages.login.failed');", textOf(app))
    }

    @Test
    fun `a used key is deleted once its uses are confirmed, and kept otherwise`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save", "ok": "OK"}""")
        addFileToProject("src/App.tsx", "const a = t('common:save');")
        var asked = ""

        TestDialogManager.setTestDialog { asked = it; Messages.NO }
        actions().delete("common:save")
        Assertions.assertTrue("App.tsx:1" in asked, asked)
        Assertions.assertTrue("save" in textOf(en))

        TestDialogManager.setTestDialog { Messages.YES }
        actions().delete("common:save")
        PlatformTestUtil.waitWithEventsDispatching("not deleted", { refreshed == 1 }, 10)
        Assertions.assertEquals("""{"ok":"OK"}""", textOf(en).filterNot { it.isWhitespace() })
    }

    @Test
    fun `a move rewrites the calls of every file and tells those it cannot`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "ok": "OK"}}""")
        val ui = addFileToProject("locales/en/ui.json", """{}""")
        val a = addFileToProject("src/A.tsx", "const a = t('common:button.save');")
        val b = addFileToProject("src/B.tsx", "const b = t('common:button.save');")
        addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('common', { keyPrefix: 'button' }); return t('save'); };"
        )
        val handler = MoveI18nKeyHandler()
        val resolved = ReadAction.compute<_, RuntimeException> { handler.resolveKey(project, "common:button.save", null) }!!
        val leaves = resolved.leavesByNamespace.getValue("common")

        val (usages, left) = handler.usagesOf(project, leaves, resolved, "ui")
        WriteCommandAction.runWriteCommandAction(project) { handler.execute(project, leaves, usages, resolved.compositeKey, "ui") }

        Assertions.assertEquals(listOf("Prefix.tsx:2"), left)
        Assertions.assertEquals("const a = t('ui:button.save');", textOf(a))
        Assertions.assertEquals("const b = t('ui:button.save');", textOf(b))
        Assertions.assertEquals("""{"button":{"ok":"OK"}}""", textOf(en).filterNot { it.isWhitespace() })
        Assertions.assertTrue("Save" in textOf(ui), textOf(ui))
    }

    @Test
    fun `a plural form moves with its group, the calls naming it`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"item_one": "Item", "item_other": "Items", "ok": "OK"}""")
        val ui = addFileToProject("locales/en/ui.json", """{}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:item', { count: 1 });")
        val handler = MoveI18nKeyHandler()
        val resolved = ReadAction.compute<_, RuntimeException> { handler.resolveKey(project, "common:item_one", null) }!!
        val leaves = resolved.leavesByNamespace.getValue("common")

        val (usages, left) = handler.usagesOf(project, leaves, resolved, "ui")
        WriteCommandAction.runWriteCommandAction(project) { handler.execute(project, leaves, usages, resolved.compositeKey, "ui") }

        Assertions.assertEquals(emptyList<String>(), left)
        Assertions.assertEquals("const a = t('ui:item', { count: 1 });", textOf(app))
        Assertions.assertTrue("item_one" in textOf(ui) && "item_other" in textOf(ui), textOf(ui))
    }

    /** A hook's `keyPrefix: 'stats'`, whose `t('files.count')` reads `stats.files.count`. */
    private fun addPrefixedCall(): PsiFile = addFileToProject(
        "src/Prefix.tsx",
        "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('common', { keyPrefix: 'stats' }); return t('files.count', { count: 1 }); };"
    )

    @Test
    fun `a rename follows the calls under a key prefix`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"stats": {"files": {"count_one": "File", "count_other": "Files"}}}""")
        val prefixed = addPrefixedCall()

        answer("total")
        actions().rename("common:stats.files.count_one")

        Assertions.assertTrue("t('files.total', { count: 1 })" in textOf(prefixed), textOf(prefixed))
    }

    @Test
    fun `a deletion lists the calls under a key prefix`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"stats": {"files": {"count_one": "File", "count_other": "Files"}}}""")
        addPrefixedCall()
        var asked = ""
        TestDialogManager.setTestDialog { asked = it; Messages.NO }

        actions().delete("common:stats.files.count_one")

        Assertions.assertTrue("Prefix.tsx:2" in asked, asked)
    }

    /** The calls' references were read while the key was gone: they must not keep what they resolved to then. */
    private fun removeAndRestore(file: PsiFile, calls: PsiFile) {
        val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
        val text = document.text
        for (state in listOf("{}", text)) {
            myFixture.configureFromExistingVirtualFile(calls.virtualFile)
            myFixture.doHighlighting()
            WriteCommandAction.runWriteCommandAction(project) {
                document.setText(state)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
        }
    }

    @Test
    fun `a deletion lists every call once the key was removed and restored`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "title": "Title"}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:menu.home'); const b = t('common:title');")
        removeAndRestore(en, app)
        var asked = ""
        TestDialogManager.setTestDialog { asked = it; Messages.NO }

        actions().delete("common:menu.home")
        Assertions.assertTrue("App.tsx:1" in asked, asked)
        actions().delete("common:title")
        Assertions.assertTrue("App.tsx:1" in asked, asked)
    }

    @Test
    fun `a rename rewrites every call once the key was removed and restored`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "title": "Title"}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:menu.home'); const b = t('common:title');")
        removeAndRestore(en, app)

        answer("start")
        actions().rename("common:menu.home")
        answer("heading")
        actions().rename("common:title")

        Assertions.assertEquals("const a = t('common:menu.start'); const b = t('common:heading');", textOf(app))
    }

    @Test
    fun `a key held by a constant is still found once it was removed and restored`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "title": "Title"}""")
        val app = addFileToProject("src/App.tsx", "const TITLE = 'common:title';\nconst b = t(TITLE);")
        removeAndRestore(en, app)

        answer("heading")
        actions().rename("common:title")

        Assertions.assertEquals("const TITLE = 'common:heading';\nconst b = t(TITLE);", textOf(app))
    }

    @Test
    fun `an unknown key is said to be so, and nothing changes`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        var said = ""
        TestDialogManager.setTestDialog { said = it; Messages.OK }

        actions().move("common:gone")

        Assertions.assertTrue("common:gone" in said, said)
        Assertions.assertEquals("""{"save": "Save"}""", textOf(en))
    }

    /** *Show Usages* of [key] run to its end, the calls it listed being returned as their texts. */
    private fun showUsages(key: String): List<String> {
        val listed = mutableListOf<String>()
        val actions = actions()
        actions.listCalls = { calls, _, _ -> listed += calls.map { it.element!!.containingFile.name + ": " + it.element!!.text } }
        val job = actions.showUsages(key, RelativePoint(JPanel(), Point()))
        PlatformTestUtil.waitWithEventsDispatching("usages of $key not shown", { job.isCompleted }, 15)
        return listed
    }

    @Test
    fun `the calls of a key are listed`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("src/App.tsx", "const a = t('common:save');")
        addFileToProject("src/Other.tsx", "const b = t('common:save');")

        Assertions.assertEquals(listOf("App.tsx: 'common:save'", "Other.tsx: 'common:save'"), showUsages("common:save").sorted())
    }

    @Test
    fun `the only call of a key is opened without a list`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:save');")

        Assertions.assertEquals(emptyList<String>(), showUsages("common:save"))
        Assertions.assertTrue(FileEditorManager.getInstance(project).isFileOpen(app.virtualFile))
    }

    @Test
    fun `a key without a call says so`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"dead": "Dead"}""")
        var said = ""
        TestDialogManager.setTestDialog { said = it; Messages.OK }

        Assertions.assertEquals(emptyList<String>(), showUsages("common:dead"))
        Assertions.assertEquals(PluginBundle.message("toolwindow.table.show.usages.none"), said)
    }
}
