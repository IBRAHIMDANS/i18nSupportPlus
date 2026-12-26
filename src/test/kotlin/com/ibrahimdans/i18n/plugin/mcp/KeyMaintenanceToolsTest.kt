package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.check.ValueProblem
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * An agent checks a project's translations, finds where a key is used, and renames, creates or deletes
 * keys through the plugin's own steps: what a user would be refused in the IDE is refused, and each
 * write is one undoable command.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class KeyMaintenanceToolsTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun tools() = KeyMaintenanceTools(project)

    /** A key created as `i18n_create_key` creates it: planned under a read action off the EDT, written on the EDT, then read back. */
    private fun KeyMaintenanceTools.create(module: String?, key: String, values: Map<String, String>, allowDuplicate: Boolean = false) =
        readOffEdt { planCreate(module, key, values, allowDuplicate) }.let { plan ->
            applyCreate(plan)
            ReadAction.compute<KeyMaintenanceTools.CreateResult, RuntimeException> { created(plan) }
        }

    private fun seed(): Pair<PsiFile, PsiFile> {
        val en = myFixture.addFileToProject(
            "locales/en/common.json",
            """{"title": "Title", "save": "Save {{what}}", "unused": "Unused", "kept": "Kept", "button": {"ok": "OK"},
               "item_one": "{{count}} item", "item_other": "{{count}} items"}"""
        )
        val fr = myFixture.addFileToProject(
            "locales/fr/common.json",
            """{"title": "Titre", "save": "", "extra": "En trop", "button": {"ok": "D'accord"}, "item_one": "{{count}} élément"}"""
        )
        myFixture.addFileToProject(
            "src/App.js",
            "export const a = (t) => [\n  t('common:title'),\n  t('common:save'),\n  t('common:button.ok'),\n  t('common:item', { count: 2 }),\n];"
        )
        return en to fr
    }

    private fun text(file: PsiFile): String = FileDocumentManager.getInstance().getDocument(file.virtualFile)!!.text

    private fun undo(file: PsiFile) {
        myFixture.openFileInEditor(file.virtualFile)
        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)
    }

    @Test
    fun `the check lists what each locale lacks, holds in excess or leaves blank, as i18n-check does`() = myFixture.runWithConfig(config) {
        seed()

        val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()

        Assertions.assertEquals("en", check.reference)
        val fr = check.locales.single { it.locale == "fr" }
        Assertions.assertEquals(listOf("common:item_other", "common:kept", "common:unused"), fr.missing)
        Assertions.assertEquals(listOf("common:extra"), fr.orphans)
        Assertions.assertEquals(listOf("common:save"), fr.empty)
        Assertions.assertNull(check.unused, "the code is searched on demand only")
    }

    @Test
    fun `the check also gives what is wrong with the values, as i18n-check does`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.json", """{"greet": "Hello {{name}}, {{count}} new", "ok": "OK"}""")
        myFixture.addFileToProject("locales/fr/common.json", """{"greet": "Salut {{count}} nouveaux", "ok": "D'accord"}""")

        val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()

        Assertions.assertEquals(
            listOf(ValueProblem("common:greet", "Placeholder '{name}' of the reference locale is missing")),
            check.values["fr"],
        )
        Assertions.assertNull(check.values["en"], "a locale without a problem is left out")
        Assertions.assertEquals(1, check.problems)
    }

    @Test
    fun `the check tells an agent it lost a variable written without braces`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.json", """{"bye": "Bye :name", "greet": "Hello :name"}""")
        myFixture.addFileToProject("locales/fr/common.json", """{"bye": "Au revoir :name", "greet": "Bonjour"}""")

        val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()

        Assertions.assertEquals(
            listOf(ValueProblem("common:greet", "Placeholder ':name' of the reference locale is missing")),
            check.values["fr"],
        )
    }

    @Test
    fun `the unused keys are those of the reference no code uses, the keep list left out`() =
        myFixture.runWithConfig(config.copy(keptKeys = "common:kept")) {
            seed()

            val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()
            val withUnused = tools().withUnused(check)

            Assertions.assertEquals(listOf("common:unused"), withUnused.unused)
            Assertions.assertEquals(check.problems + 1, withUnused.problems)
        }

    @Test
    fun `the locales the project does not check are left out of the check`() = myFixture.runWithConfig(config.copy(ignoredLocales = "fr")) {
        seed()

        val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()

        Assertions.assertEquals(listOf("en"), check.locales.map { it.locale })
    }

    @Test
    fun `the usages of a key come with their file, line and code`() = myFixture.runWithConfig(config) {
        seed()

        val page = tools().usages(null, "common:save", 10)

        Assertions.assertTrue(page.defined)
        Assertions.assertEquals(1, page.total)
        val usage = page.usages.single()
        Assertions.assertTrue(usage.file.endsWith("src/App.js"), usage.file)
        Assertions.assertEquals(3, usage.line)
        Assertions.assertEquals("t('common:save'),", usage.code)
        Assertions.assertEquals(0, tools().usages(null, "common:unused", 10).total)
    }

    private fun find(query: String, locale: String? = null, limit: Int = 20) =
        ReadAction.compute<KeyMaintenanceTools.FoundKeys, RuntimeException> { tools().find(null, query, locale, limit) }

    @Test
    fun `a key prefix finds the keys under it, with their value in every locale`() = myFixture.runWithConfig(config) {
        seed()

        val found = find("common:button")

        Assertions.assertEquals(KeyMaintenanceTools.BY_KEY, found.match)
        Assertions.assertEquals(listOf("common:button.ok"), found.keys.map { it.key })
        Assertions.assertEquals(mapOf("en" to "OK", "fr" to "D'accord"), found.keys.single().values)
    }

    @Test
    fun `a key pattern finds the keys it matches, at most the limit asked`() = myFixture.runWithConfig(config) {
        seed()

        val found = find("common:item_*", limit = 1)

        Assertions.assertEquals(KeyMaintenanceTools.BY_KEY, found.match)
        Assertions.assertEquals(2, found.total)
        Assertions.assertEquals(listOf("common:item_one"), found.keys.map { it.key })
    }

    @Test
    fun `a text no key name matches is searched in the values, equal values first, then whole words`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.json", """{"a": "Save changes", "b": "save", "c": "Unsaved", "d": "Cancel"}""")
        myFixture.addFileToProject("locales/fr/common.json", """{"a": "Enregistrer les modifications", "b": "Enregistrer"}""")

        val found = find("Save")

        Assertions.assertEquals(KeyMaintenanceTools.BY_VALUE, found.match)
        Assertions.assertEquals("en", found.locale)
        Assertions.assertEquals(listOf("common:b", "common:a", "common:c"), found.keys.map { it.key })
        Assertions.assertEquals(listOf("common:b"), find("enregistrer", locale = "fr").keys.map { it.key }.take(1))
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { find("Save", locale = "ja") }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { find("  ") }
    }

    @Test
    fun `a text read on screen finds the value whose variables stand for a part of it`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.json", """{"greeting": "Hello {{name}}", "literal": "Say Hello Mary", "any": "{{name}}"}""")

        val found = find("Hello Mary")

        Assertions.assertEquals(KeyMaintenanceTools.BY_VALUE, found.match)
        Assertions.assertEquals(listOf("common:literal", "common:greeting"), found.keys.map { it.key })
    }

    @Test
    fun `a key found comes with how often the code uses it`() = myFixture.runWithConfig(config) {
        seed()

        val found = tools().withUsages(find("common:t"))

        Assertions.assertEquals(listOf("common:title" to 1), found.keys.map { it.key to it.usages })
        Assertions.assertEquals(0, tools().withUsages(find("common:unused")).keys.single().usages)
    }

    @Test
    fun `a key whose reference text another key holds is created only when the agent insists`() = myFixture.runWithConfig(config) {
        val (en, _) = seed()

        val refused = tools().create(null, "common:heading", mapOf("en" to "Title"))

        Assertions.assertEquals(emptyList<String>(), refused.written)
        Assertions.assertEquals(listOf("common:title"), refused.existing)
        Assertions.assertTrue(refused.refused!!.startsWith(KeyMaintenanceTools.DUPLICATE), refused.refused)
        Assertions.assertTrue("heading" !in text(en), text(en))

        val created = tools().create(null, "common:heading", mapOf("en" to "Title"), allowDuplicate = true)

        Assertions.assertEquals(listOf("en"), created.written)
        Assertions.assertEquals(listOf("common:title"), created.existing)
        Assertions.assertNull(created.refused)
        Assertions.assertTrue("\"heading\": \"Title\"" in text(en), text(en))
    }

    @Test
    fun `a rename moves the key in every locale and call site, in one undoable command`() = myFixture.runWithConfig(config) {
        val (en, fr) = seed()
        val app = myFixture.findFileInTempDir("src/App.js")

        val plan = ReadAction.compute<KeyMaintenanceTools.RenamePlan, RuntimeException> { tools().planRename(null, "common:title", "common:heading") }
        val result = tools().applyRename(plan)

        Assertions.assertEquals(2, result.files)
        Assertions.assertEquals(1, result.callSites)
        Assertions.assertTrue("\"heading\": \"Title\"" in text(en), text(en))
        Assertions.assertTrue("\"heading\": \"Titre\"" in text(fr), text(fr))
        Assertions.assertTrue("t('common:heading')" in FileDocumentManager.getInstance().getDocument(app)!!.text)

        undo(en)
        Assertions.assertTrue("\"title\": \"Title\"" in text(en) && "\"title\": \"Titre\"" in text(fr), "one Ctrl+Z: ${text(en)} ${text(fr)}")
    }

    @Test
    fun `a plural group is renamed whole, its suffixes kept`() = myFixture.runWithConfig(config) {
        val (en, _) = seed()

        val plan = ReadAction.compute<KeyMaintenanceTools.RenamePlan, RuntimeException> { tools().planRename(null, "common:item", "common:entry") }
        tools().applyRename(plan)

        Assertions.assertTrue("\"entry_one\"" in text(en) && "\"entry_other\"" in text(en), text(en))
    }

    @Test
    fun `a rename onto an existing key, to another level, or of a plural form alone is refused`() = myFixture.runWithConfig(config) {
        seed()

        fun plan(key: String, newKey: String) = ReadAction.compute<KeyMaintenanceTools.RenamePlan, RuntimeException> { tools().planRename(null, key, newKey) }

        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:title", "common:save") }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:title", "common:button.title") }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:title", "other:title") }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:item_one", "common:entry_one") }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:missing", "common:found") }
    }

    @Test
    fun `a rename to a name that would break a call site or a file is refused, nothing written`() = myFixture.runWithConfig(config) {
        val (en, fr) = seed()
        val app = myFixture.findFileInTempDir("src/App.js")
        val before = listOf(text(en), text(fr), FileDocumentManager.getInstance().getDocument(app)!!.text)

        fun plan(newKey: String) = ReadAction.compute<KeyMaintenanceTools.RenamePlan, RuntimeException> { tools().planRename(null, "common:title", newKey) }

        val quote = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:don't") }
        Assertions.assertTrue("'" in quote.message!!, quote.message)
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { plan("common:back\\slash") }
        Assertions.assertEquals(before, listOf(text(en), text(fr), FileDocumentManager.getInstance().getDocument(app)!!.text))
    }

    @Test
    fun `a quote another quote encloses is written as is`() = myFixture.runWithConfig(config) {
        val en = myFixture.addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        val app = myFixture.addFileToProject("src/App.js", "export const a = (t) => t(\"common:title\");")

        val plan = ReadAction.compute<KeyMaintenanceTools.RenamePlan, RuntimeException> { tools().planRename(null, "common:title", "common:don't") }
        tools().applyRename(plan)

        Assertions.assertTrue("\"don't\": \"Title\"" in text(en), text(en))
        Assertions.assertTrue("t(\"common:don't\")" in text(app), text(app))
    }

    @Test
    fun `a key is created in each locale with the placeholders of its reference value`() = myFixture.runWithConfig(config) {
        val (en, fr) = seed()

        val result = tools().create(null, "common:archive", mapOf("en" to "Archive {{name}}", "fr" to "Archiver"))

        Assertions.assertEquals(listOf("en"), result.written)
        Assertions.assertTrue(result.rejected.getValue("fr").startsWith(KeyMaintenanceTools.PLACEHOLDERS), result.rejected.toString())
        Assertions.assertTrue("\"archive\": \"Archive {{name}}\"" in text(en), text(en))
        Assertions.assertTrue("archive" !in text(fr), text(fr))

        undo(en)
        Assertions.assertTrue("archive" !in text(en), "one Ctrl+Z: ${text(en)}")
    }

    @Test
    fun `a key held already, a level, a key under a value or one without a reference value is refused`() = myFixture.runWithConfig(config) {
        seed()

        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().create(null, "common:title", mapOf("en" to "T")) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().create(null, "common:button", mapOf("en" to "B")) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().create(null, "common:title.sub", mapOf("en" to "S")) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().create(null, "common:fresh", mapOf("fr" to "Neuf")) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().create(null, "common:fresh", mapOf("en" to "New", "ja" to "新")) }
    }

    @Test
    fun `a key whose files change between the plan and the write is refused, nothing created`() = myFixture.runWithConfig(config) {
        val (en, _) = seed()
        val plan = readOffEdt { tools().planCreate(null, "common:archive", mapOf("en" to "Archive")) }

        edit(en, "\"title\": \"Title\"" to "\"title\": \"Title\", \"archive\": \"Stored\"")
        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().applyCreate(plan) }

        Assertions.assertEquals(KeyMaintenanceTools.CREATE_CHANGED, refused.message)
        Assertions.assertTrue("\"archive\": \"Stored\"" in text(en) && "\"Archive\"" !in text(en), text(en))
    }

    /** It answered as if the key had been renamed. */
    @Test
    fun `a rename in a read-only file is refused, nothing renamed`() = myFixture.runWithConfig(config) {
        val (en, fr) = seed()
        val before = text(en) to text(fr)
        val plan = readOffEdt { tools().planRename(null, "common:title", "common:heading") }

        WriteAction.run<RuntimeException> { fr.virtualFile.isWritable = false }
        val refused = try {
            Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().applyRename(plan) }
        } finally {
            WriteAction.run<RuntimeException> { fr.virtualFile.isWritable = true }
        }

        Assertions.assertEquals(KeyMaintenanceTools.READ_ONLY, refused.message)
        Assertions.assertEquals(before, text(en) to text(fr))
    }

    @Test
    fun `keys whose files change between the search and the delete are refused, nothing deleted`() = myFixture.runWithConfig(config) {
        val (en, _) = seed()
        val plan = offEdt { tools().planDelete(null, listOf("common:unused")) }
        Assertions.assertEquals(listOf("common:unused"), plan.keys)

        edit(en, "\"Unused\"" to "\"Unused still\"")
        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().applyDelete(plan) }

        Assertions.assertEquals(KeyMaintenanceTools.DELETE_CHANGED, refused.message)
        Assertions.assertTrue("\"unused\": \"Unused still\"" in text(en), text(en))
    }

    @Test
    fun `a key of a resource bundle is renamed in its files and calls`() = myFixture.runWithConfig(Config()) {
        val default = myFixture.addFileToProject("src/main/resources/messages.properties", "home=Home\nmenu=Menu\n")
        val fr = myFixture.addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\n")
        val app = myFixture.addFileToProject("src/App.js", "export const a = (t) => t('home');")

        val result = tools().applyRename(readOffEdt { tools().planRename(null, "home", "start") })

        Assertions.assertEquals(listOf(2, 1), listOf(result.files, result.callSites))
        Assertions.assertEquals("start=Home\nmenu=Menu\n", text(default))
        Assertions.assertEquals("start=Accueil\n", text(fr))
        Assertions.assertEquals("export const a = (t) => t('start');", text(app))
    }

    @Test
    fun `a rename tells the default file of the bundle still holding the old key`() = myFixture.runWithConfig(Config()) {
        val default = myFixture.addFileToProject("src/main/resources/messages.properties", "home=Home\n")
        val en = myFixture.addFileToProject("src/main/resources/messages_en.properties", "home=Home\n")
        myFixture.addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\n")

        val result = tools().applyRename(readOffEdt { tools().planRename(null, "home", "start") })

        Assertions.assertEquals(listOf("resources/messages.properties: home"), result.leftInFallback)
        Assertions.assertEquals("home=Home\n", text(default))
        Assertions.assertEquals("start=Home\n", text(en))
    }

    @Test
    fun `a rename is refused in a format whose keys are not renamed`() = myFixture.runWithConfig(Config()) {
        myFixture.addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        val key = readOffEdt { TranslationDataLoader.loadAllTranslations(project, null) }.keys.single()

        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) {
            readOffEdt { tools().planRename(null, key, key.replace("home", "start")) }
        }

        Assertions.assertTrue("translations.ts" in refused.message.orEmpty(), refused.message)
    }

    private fun edit(file: PsiFile, replacement: Pair<String, String>) = WriteCommandAction.runWriteCommandAction(project) {
        val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
        document.setText(document.text.replace(replacement.first, replacement.second))
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    @Test
    fun `only a key no code uses is deleted, in one undoable command`() = myFixture.runWithConfig(config.copy(keptKeys = "common:kept")) {
        val (en, _) = seed()

        val plan = offEdt { tools().planDelete(null, listOf("common:unused", "common:title", "common:kept", "common:nowhere")) }
        val result = tools().applyDelete(plan)

        Assertions.assertEquals(listOf("common:unused"), result.deleted)
        Assertions.assertEquals(1, result.entries)
        Assertions.assertTrue(result.rejected.getValue("common:title").startsWith("Still used"), result.rejected.toString())
        Assertions.assertEquals(KeyMaintenanceTools.KEPT, result.rejected["common:kept"])
        Assertions.assertEquals(KeyMaintenanceTools.UNKNOWN_KEY, result.rejected["common:nowhere"])
        Assertions.assertTrue("\"unused\"" !in text(en) && "\"title\"" in text(en), text(en))

        undo(en)
        Assertions.assertTrue("\"unused\": \"Unused\"" in text(en), "one Ctrl+Z: ${text(en)}")
    }

    /** The key left in a file no key is deleted from was reported as deleted. */
    @Test
    fun `a key of a format without deletion is rejected, not told as deleted`() = myFixture.runWithConfig(Config()) {
        val file = myFixture.addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        val before = text(file)

        val result = tools().applyDelete(offEdt { tools().planDelete(null, listOf("translations:home")) })

        Assertions.assertEquals(emptyList<String>(), result.deleted)
        Assertions.assertEquals(0, result.entries)
        Assertions.assertTrue("translations.ts" in result.rejected.getValue("translations:home"), result.rejected.toString())
        Assertions.assertEquals(before, text(file))
    }

    @Test
    fun `a key of a resource bundle is deleted from every locale`() = myFixture.runWithConfig(Config()) {
        val file = myFixture.addFileToProject("src/main/resources/messages.properties", "home=Home\nmenu=Menu\n")
        myFixture.addFileToProject("src/main/resources/messages_fr.properties", "home=Accueil\nmenu=Menu\n")

        val result = tools().applyDelete(offEdt { tools().planDelete(null, listOf("home")) })

        Assertions.assertEquals(listOf("home"), result.deleted)
        Assertions.assertEquals(2, result.entries)
        Assertions.assertEquals("menu=Menu\n", text(file))
    }

    @Test
    fun `a deleted key the default file of its bundle still holds is told`() = myFixture.runWithConfig(Config()) {
        for (suffix in listOf("", "_en", "_fr")) myFixture.addFileToProject("src/main/resources/messages$suffix.properties", "home=Home\nmenu=Menu\n")

        val result = tools().applyDelete(offEdt { tools().planDelete(null, listOf("home")) })

        Assertions.assertEquals(listOf("home"), result.deleted)
        Assertions.assertEquals(listOf("resources/messages.properties: home"), result.leftInFallback)
    }

    @Test
    fun `a key other keys share through a YAML anchor is neither unused nor deleted`() = myFixture.runWithConfig(config) {
        val yaml = "defaults: &defaults\n  save: Save\nmenu:\n  <<: *defaults\nplain: Plain\n"
        val file = myFixture.addFileToProject("locales/en/common.yml", yaml)

        val check = ReadAction.compute<List<KeyMaintenanceTools.ModuleCheck>, RuntimeException> { tools().check(null) }.single()
        val result = tools().applyDelete(offEdt { tools().planDelete(null, listOf("common:defaults.save", "common:menu.save")) })

        Assertions.assertEquals(listOf("common:plain"), tools().withUnused(check).unused)
        Assertions.assertEquals(emptyList<String>(), result.deleted)
        Assertions.assertEquals(KeyMaintenanceTools.SHARED, result.rejected["common:defaults.save"])
        Assertions.assertEquals(yaml, text(file))
    }

    @Test
    fun `a rename of an inherited key is refused with the file inheriting it`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.yml", "defaults: &defaults\n  save: Save\nmenu:\n  <<: *defaults\n")

        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) {
            readOffEdt { tools().planRename(null, "common:menu.save", "common:menu.store") }
        }

        Assertions.assertTrue("inherited in en/common.yml" in refused.message.orEmpty(), refused.message)
    }
}
