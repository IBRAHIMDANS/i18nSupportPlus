package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationRow
import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.mcp.KeyMaintenanceTools
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.TestActionEvent
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** What each format declares it can write, and the deletion of a key where the file is the author's: comments, order, layout. */
class FormatWritesTest : PlatformBaseTest() {

    private val dir = "src/main/resources"

    private fun textOf(path: String): String = FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text

    private fun delete(vararg keys: String) = TranslationKeyDeletion.deleteKeys(project, keys.toList())

    private fun laravel(messages: String, path: String = "lang/en/messages.php") {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        addFileToProject(path, messages)
    }

    @Test
    fun `each format declares what it writes`() {
        val writes = Extensions.LOCALIZATION.extensionList.associate { it.config().id() to it.writes() }

        Assertions.assertEquals(setOf("json", "yaml", "properties", "php"), writes.filterValues { it.deletion }.keys)
        Assertions.assertEquals(setOf("json", "yaml", "properties", "php"), writes.filterValues { it.emptyFile != null }.keys)
        Assertions.assertEquals(setOf("ts"), writes.filterValues { !it.renaming }.keys)
    }

    // ── Resource bundles ──────────────────────────────────────────────────────

    @Test
    fun `a key leaves a resource bundle with its comments and sections as they were`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "# Greetings\nuser.name=Name\nuser.greeting = Hello \\\n    you\n\n# Menu\nmenu=Menu\nempty=\n")
        addFileToProject("$dir/messages_fr.properties", "menu=Menu\n")

        delete("user.greeting", "empty")

        Assertions.assertEquals("# Greetings\nuser.name=Name\n\n# Menu\nmenu=Menu", textOf("$dir/messages.properties").trimEnd())
    }

    @Test
    fun `a level of a resource bundle is no key to delete`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "user.name=\nuser.age=Age\n")
        addFileToProject("$dir/messages_fr.properties", "user.name=Nom\n")

        Assertions.assertEquals(0, delete("user"))

        Assertions.assertEquals("user.name=\nuser.age=Age\n", textOf("$dir/messages.properties"))
    }

    /** The first line only was deleted, and the application then read the second. */
    @Test
    fun `a key written twice in a resource bundle leaves it whole`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "home=Home\nmenu=Menu\nho\\u006de : Again\n")
        addFileToProject("$dir/messages_fr.properties", "home=Accueil\nmenu=Menu\nhome=Maison\n")

        delete("home")

        for (file in listOf("messages", "messages_fr")) Assertions.assertEquals("menu=Menu\n", textOf("$dir/$file.properties"))
    }

    @Test
    fun `a deleted key the default file of its bundle still holds is told`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "home=Home\nmenu=Menu\n")
        addFileToProject("$dir/messages_en.properties", "home=Home\nmenu=Menu\nonly=Only\n")
        addFileToProject("$dir/messages_fr.properties", "home=Accueil\nmenu=Menu\n")

        val deletion = TranslationKeyDeletion.delete(project, listOf("home", "only"))

        Assertions.assertEquals(mapOf("resources/messages.properties" to listOf("home")), deletion.fallbacks)
        Assertions.assertEquals("home=Home\nmenu=Menu\n", textOf("$dir/messages.properties"))
        Assertions.assertEquals("menu=Menu\n", textOf("$dir/messages_en.properties"))
    }

    /** There, `messages.properties` holds the reference locale: its key goes with the others. */
    @Test
    fun `a default file that is a locale's own is not told apart`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "home=Home\nmenu=Menu\n")
        addFileToProject("$dir/messages_fr.properties", "home=Accueil\nmenu=Menu\n")

        Assertions.assertEquals(emptyMap<String, List<String>>(), TranslationKeyDeletion.delete(project, listOf("home")).fallbacks)
        Assertions.assertEquals("menu=Menu\n", textOf("$dir/messages.properties"))
    }

    // ── PHP arrays ────────────────────────────────────────────────────────────

    @Test
    fun `a key leaves a PHP array with its comments and layout as they were`() = myFixture.runWithConfig(Config()) {
        laravel(
            "<?php\n\nreturn [\n    // Home\n    'welcome' => \"Welcome\",\n    'bye' => 'Bye', // shown once\n" +
                "    'auth' => [\n        'failed' => 'Failed',\n    ],\n    'last' => 'Last'\n];\n"
        )

        delete("messages:welcome", "messages:auth.failed", "messages:last")

        Assertions.assertEquals("<?php\n\nreturn [\n    // Home\n    'bye' => 'Bye', // shown once\n];\n", textOf("lang/en/messages.php"))
    }

    /** Without its line break, `b` would have joined the comment. */
    @Test
    fun `the key after a deleted one never joins a comment`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\nreturn [\n    // Letters\n    'a' => 'A', 'b' => 'B',\n];\n")

        delete("messages:a")

        Assertions.assertEquals("<?php\nreturn [\n    // Letters\n    'b' => 'B',\n];\n", textOf("lang/en/messages.php"))
    }

    @Test
    fun `the last key of a one-line array takes the comma before it`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\nreturn array('a' => 'A', 'b' => 'B');\n")

        delete("messages:b")

        Assertions.assertEquals("<?php\nreturn array('a' => 'A');\n", textOf("lang/en/messages.php"))
    }

    @Test
    fun `a Laravel key moves to another file in every locale, its calls with it`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\n\nreturn [\n    'title' => 'It\\'s us',\n    'ok' => 'OK',\n];\n")
        addFileToProject("lang/fr/messages.php", "<?php\n\nreturn [\n    'title' => 'Nous',\n    'ok' => 'OK',\n];\n")
        addFileToProject("lang/en/pages.php", "<?php\n\nreturn [\n];\n")

        Assertions.assertEquals(emptyList<String>(), moveTitle())

        Assertions.assertTrue("'title' => 'It\\'s us'" in textOf("lang/en/pages.php"), textOf("lang/en/pages.php"))
        Assertions.assertTrue("'title' => 'Nous'" in textOf("lang/fr/pages.php"), textOf("lang/fr/pages.php"))
        Assertions.assertFalse("title" in textOf("lang/en/messages.php") || "title" in textOf("lang/fr/messages.php"))
        Assertions.assertEquals("<?php echo __('pages.title');", myFixture.editor.document.text)
    }

    /** Written in single quotes, `$name` and `\n` would be shown as they are. */
    @Test
    fun `a PHP text holding a variable or an escape is not moved`() = myFixture.runWithConfig(Config()) {
        val messages = "<?php\n\nreturn [\n    'title' => \"One\\nTwo\",\n];\n"
        laravel(messages)
        addFileToProject("lang/en/pages.php", "<?php\n\nreturn [\n];\n")

        val shown = moveTitle()

        Assertions.assertTrue("messages.php" in shown.single(), "$shown")
        Assertions.assertEquals(messages, textOf("lang/en/messages.php"))
    }

    private fun moveTitle(): List<String> {
        myFixture.configureFromExistingVirtualFile(addFileToProject("app/Home.php", "<?php echo __('messages.ti<caret>tle');").virtualFile)
        val handler = MoveI18nKeyHandler()
        val resolved = ReadAction.compute<MoveI18nKeyHandler.ResolvedKey?, RuntimeException> { handler.resolveKey(myFixture.editor, myFixture.file) }!!
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { shown += it; Messages.YES }
        try {
            handler.move(project, resolved) { _, _, _ -> "pages" }
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        return shown
    }

    /** `validation.required` is read by Laravel itself: *Clean Up* must not offer it once PHP keys can be deleted. */
    @Test
    fun `the keys Laravel reads itself are not told unused`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\nreturn ['required' => 'Required', 'home' => 'Home'];\n", "lang/en/validation.php")
        addFileToProject("lang/en/messages.php", "<?php\nreturn ['home' => 'Home'];\n")

        val rows = listOf("validation:required", "messages:home").map { TranslationRow(it, mapOf("en" to "x")) }
        val counts = KeyUsageCounts.count(project, rows).associate { it.key to it.usageCount }

        Assertions.assertEquals(mapOf("validation:required" to KeyUsageCounts.NOT_SCANNED, "messages:home" to 0), counts)
    }

    /** `__('messages.home')` was not counted for `messages:home`: *Clean Up* would delete a key in use. */
    @Test
    fun `a Laravel key is used by the calls naming its file`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\nreturn ['home' => 'Home', 'auth' => ['failed' => 'Failed'], 'errors' => ['e404' => 'Lost'], 'dead' => 'dead'];\n")
        addFileToProject("lang/vendor/courier/en/messages.php", "<?php\nreturn ['sent' => 'Sent', 'dead' => 'Dead'];\n")
        addFileToProject("app/Home.php", "<?php echo __('messages.home') . __('messages.auth.failed') . __('messages.errors.' . \$code) . __('courier::messages.sent');")

        val keys = listOf("messages:home", "messages:auth.failed", "messages:errors.e404", "messages:dead", "courier::messages:sent", "courier::messages:dead")
        val counts = KeyUsageCounts.count(project, keys.map { TranslationRow(it, mapOf("en" to "x")) }).map { it.usageCount }

        Assertions.assertEquals(listOf(1, 1, KeyUsageCounts.DYNAMIC_USAGE, 0, 1, 0), counts)
    }

    /** `__('messages.auth')` returns the array of the group: its keys were told unused, and *Clean Up* deleted them. */
    @Test
    fun `the keys of a Laravel group read whole are used`() = myFixture.runWithConfig(Config()) {
        laravel("<?php\nreturn ['auth' => ['failed' => 'Failed', 'deep' => ['one' => 'One']], 'author' => ['dead' => 'Dead']];\n")
        addFileToProject("lang/en/pages.php", "<?php\nreturn ['title' => 'Title', 'menu' => ['home' => 'Home']];\n")
        addFileToProject("lang/vendor/courier/en/mail.php", "<?php\nreturn ['sent' => 'Sent'];\n")
        addFileToProject("app/Home.php", "<?php \$a = [__('messages.auth'), trans('pages'), __('courier::mail')];")

        val used = listOf("messages:auth.failed", "messages:auth.deep.one", "pages:title", "pages:menu.home", "courier::mail:sent")
        val counts = KeyUsageCounts.count(project, (used + "messages:author.dead").map { TranslationRow(it, mapOf("en" to "x")) })

        Assertions.assertEquals(used.map { it to KeyUsageCounts.DYNAMIC_USAGE } + ("messages:author.dead" to 0), counts.map { it.key to it.usageCount })
        Assertions.assertEquals(listOf("messages:author.dead"), CleanupUnusedKeysAction().orphans(project).map { it.second.key })
        Assertions.assertEquals(listOf("messages:author.dead"), KeyMaintenanceTools(project).planDelete(null, used + "messages:author.dead").keys)
    }

    // ── Actions ───────────────────────────────────────────────────────────────

    @Test
    fun `deleting and moving are disabled with a reason in a format without deletion`() = myFixture.runWithConfig(Config()) {
        addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        myFixture.configureByText("App.ts", "const a = t('ho<caret>me');")

        for (action in listOf(DeleteI18nKeyAction(), MoveI18nKeyHandler())) {
            val presentation = updated(action)
            Assertions.assertTrue(presentation.isVisible && !presentation.isEnabled, "$action")
            Assertions.assertTrue("translations.ts" in presentation.description, presentation.description)
        }
    }

    @Test
    fun `deleting and moving are offered in a resource bundle`() = myFixture.runWithConfig(Config()) {
        addFileToProject("$dir/messages.properties", "home=Home\n")
        addFileToProject("$dir/messages_fr.properties", "home=Accueil\n")
        myFixture.configureByText("App.ts", "const a = t('ho<caret>me');")

        for (action in listOf(DeleteI18nKeyAction(), MoveI18nKeyHandler())) Assertions.assertTrue(updated(action).isEnabledAndVisible, "$action")
    }

    /** Its calls were renamed, and the catalogue was not: they named a key that did not exist. */
    @Test
    fun `a key of a TypeScript catalogue is not renamed in the code only`() = myFixture.runWithConfig(Config()) {
        addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        myFixture.configureByText("App.ts", "const a = t('ho<caret>me');")
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { shown += it; Messages.OK }
        try {
            RenameI18nKeyHandler().invoke(project, myFixture.editor, myFixture.file, SimpleDataContext.getProjectContext(project))
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }

        Assertions.assertTrue("translations.ts" in shown.single() && PluginBundle.message("action.key.format.unsupported", "").trim() in shown.single(), "$shown")
        Assertions.assertEquals("const a = t('home');", myFixture.editor.document.text)
    }

    private fun updated(action: AnAction): Presentation {
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.EDITOR, myFixture.editor)
            .add(CommonDataKeys.PSI_FILE, myFixture.file)
            .build()
        val event = TestActionEvent.createTestEvent(action, context)
        ReadAction.run<RuntimeException> { action.update(event) }
        return event.presentation
    }
}
