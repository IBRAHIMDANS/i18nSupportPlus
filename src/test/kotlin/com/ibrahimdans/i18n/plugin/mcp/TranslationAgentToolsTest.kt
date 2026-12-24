package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.history.Freshness
import com.ibrahimdans.i18n.plugin.history.KeyFreshness
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewSource
import com.ibrahimdans.i18n.plugin.review.ReviewState
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.translate.GlossaryTerm
import com.ibrahimdans.i18n.plugin.translate.MachineTranslationSettings
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * An agent reads what a locale lacks, or what went stale in it, and writes it with the plugin's
 * guards: nothing already there is replaced unless it is stale when written, a value losing a
 * placeholder or meant for an ICU plural is refused, and what is written is one undoable command,
 * marked to review only where the module keeps reviews.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class TranslationAgentToolsTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun seed(): PsiFile {
        myFixture.addFileToProject(
            "locales/en/common.json",
            """{"title": "Title", "save": "Save {{what}}", "cancel": "Cancel", "item_one": "{{count}} item",
               "item_other": "{{count}} items", "count": "{n, plural, one {# file} other {# files}}"}"""
        )
        return myFixture.addFileToProject("locales/de/common.json", """{"title": "Titel", "save": ""}""")
    }

    private fun tools(root: VirtualFile? = null) = TranslationAgentTools(project).apply { reviewRootOf = { root } }

    /** A write as `i18n_write_translations` runs it: planned under a read action off the EDT, applied on the EDT. */
    private fun TranslationAgentTools.write(module: String?, locale: String, values: Map<String, String>, client: String) =
        applyWrite(readOffEdt { planWrite(module, locale, values, client) })

    private fun store(): ReviewStore = ReviewStore.getInstance(project).apply {
        now = { Instant.parse("2026-10-15T14:02:11Z") }
        reviewer = { "Alice <alice@example.com>" }
    }

    @Test
    fun `the project is one module, translated from its reference locale`() = myFixture.runWithConfig(config) {
        seed()

        val module = tools().modules().single()

        Assertions.assertEquals(TranslationAgentTools.PROJECT, module.name)
        Assertions.assertEquals("en", module.referenceLocale)
        Assertions.assertEquals(setOf("en", "de"), module.locales.toSet())
        Assertions.assertFalse(module.reviews)
        Assertions.assertEquals(emptyList<String>(), module.notChecked)
    }

    /** #620: an agent filling every locale would fill those the project leaves out of its checks. */
    @Test
    fun `the locales not checked for missing keys are named`() = myFixture.runWithConfig(config.copy(ignoredLocales = "de")) {
        seed()

        Assertions.assertEquals(listOf("de"), tools().modules().single().notChecked)
    }

    @Test
    fun `what a locale lacks comes with its source text, plural forms and ICU plurals included`() = myFixture.runWithConfig(config) {
        seed()

        val page = tools().missing(null, "de", 100)

        Assertions.assertEquals("en", page.sourceLocale)
        Assertions.assertEquals(
            listOf("common:cancel", "common:count", "common:item_one", "common:item_other", "common:save"),
            page.items.map { it.key }
        )
        Assertions.assertEquals("Save {{what}}", page.items.single { it.key == "common:save" }.source)
        val count = page.items.single { it.key == "common:count" }
        Assertions.assertNull(count.skipped, "an ICU plural is to fill")
        Assertions.assertEquals("{n, plural, one {# file} other {# files}}", count.source, "German has English's branches")
        Assertions.assertNull(page.items.single { it.key == "common:item_one" }.skipped)

        val first = tools().missing(null, "de", 2)
        Assertions.assertEquals(2, first.items.size)
        Assertions.assertEquals(5, first.total, "the total counts what the limit leaves out")
    }

    /** As *Fill Missing Translations*: `en-GB` defers to `en` for the keys it has no entry for. */
    @Test
    fun `a regional locale is not offered the keys it inherits from its language`() = myFixture.runWithConfig(config) {
        seed()
        myFixture.addFileToProject("locales/en-GB/common.json", """{"title": "Title", "save": ""}""")

        val page = tools().missing(null, "en-GB", 100)

        Assertions.assertEquals(listOf("common:save"), page.items.map { it.key }, "a blank value is still filled")
        val inherited = tools().write(null, "en-GB", mapOf("common:cancel" to "Cancel"), "codex")
        Assertions.assertEquals(emptyList<String>(), inherited.written)
        Assertions.assertEquals(TranslationAgentTools.NOT_MISSING, inherited.rejected["common:cancel"])
    }

    @Test
    fun `with regional fallback off a regional locale is offered every key it lacks`() =
        myFixture.runWithConfig(config.copy(regionalFallback = false)) {
            seed()
            myFixture.addFileToProject("locales/en-GB/common.json", """{"title": "Title"}""")

            val page = tools().missing(null, "en-GB", 100)

            Assertions.assertEquals(
                listOf("common:cancel", "common:count", "common:item_one", "common:item_other", "common:save"),
                page.items.map { it.key }
            )
        }

    @Test
    fun `an ICU plural is listed with the locale's branches and written only with them`() = myFixture.runWithConfig(config) {
        seed()
        myFixture.addFileToProject("locales/ru/common.json", "{}")

        val listed = tools().missing(null, "ru", 100).items.single { it.key == "common:count" }
        Assertions.assertEquals("{n, plural, one {# file} few {# files} many {# files} other {# files}}", listed.source)
        Assertions.assertTrue(listed.pluralFromOther, "few and many come from other")

        val english = tools().write(null, "ru", mapOf("common:count" to "{n, plural, one {# файл} other {# файлов}}"), "codex")
        Assertions.assertEquals(emptyList<String>(), english.written)
        Assertions.assertTrue(
            english.rejected.getValue("common:count").startsWith(TranslationAgentTools.ICU_BRANCHES),
            english.rejected.getValue("common:count")
        )

        val russian = tools().write(
            null, "ru", mapOf("common:count" to "{n, plural, one {# файл} few {# файла} many {# файлов} other {# файла}}"), "codex"
        )
        Assertions.assertEquals(listOf("common:count"), russian.written, russian.rejected.toString())
    }

    @Test
    fun `only the values filling a missing one with its placeholders are written, in one undoable command`() = myFixture.runWithConfig(config) {
        val de = seed()
        myFixture.openFileInEditor(de.virtualFile)

        val result = tools().write(
            null, "de",
            mapOf(
                "common:save" to "{{what}} speichern",
                "common:cancel" to "Abbrechen",
                "common:title" to "Überschrift",
                "common:item_one" to " ",
                "common:item_other" to "Elemente",
                "common:count" to "{n, plural, one {# Datei} other {# Dateien}}",
                "common:unknown" to "Unbekannt",
            ),
            "codex"
        )

        Assertions.assertEquals(listOf("common:cancel", "common:count", "common:save"), result.written)
        Assertions.assertEquals(TranslationAgentTools.ALREADY_FILLED, result.rejected["common:title"])
        Assertions.assertEquals(TranslationAgentTools.EMPTY, result.rejected["common:item_one"])
        Assertions.assertTrue(result.rejected.getValue("common:item_other").startsWith(TranslationAgentTools.PLACEHOLDERS))
        Assertions.assertEquals(TranslationAgentTools.NOT_MISSING, result.rejected["common:unknown"])

        val document = FileDocumentManager.getInstance().getDocument(de.virtualFile)!!
        Assertions.assertTrue("{{what}} speichern" in document.text, document.text)
        Assertions.assertTrue("Abbrechen" in document.text, document.text)
        Assertions.assertTrue("# Dateien" in document.text, "an ICU plural with German's branches: ${document.text}")
        Assertions.assertTrue("Titel" in document.text && "Überschrift" !in document.text, "never replaced: ${document.text}")

        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)
        Assertions.assertTrue("Abbrechen" !in document.text && "speichern" !in document.text, "one Ctrl+Z: ${document.text}")
    }

    /** The keys come back sorted, but an empty file is written in the reference's order. */
    @Test
    fun `an empty locale file is written in the reference locale's key order`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/auth.json", """{"login": {"title": "Sign in", "button": "Go"}, "errors": {"required": "Required"}}""")
        val italian = myFixture.addFileToProject("locales/it/auth.json", "{}")
        val keys = tools().missing(null, "it", 100).items.map { it.key }
        Assertions.assertEquals(listOf("auth:errors.required", "auth:login.button", "auth:login.title"), keys, "listed by key")

        tools().write(null, "it", mapOf("auth:errors.required" to "Obbligatorio", "auth:login.button" to "Vai", "auth:login.title" to "Accedi"), "codex")

        val text = text(italian)
        val order = listOf("errors", "login", "button", "title", "required").sortedBy { text.indexOf("\"$it\"") }
        Assertions.assertEquals(listOf("login", "title", "button", "errors", "required"), order, text)
    }

    @Test
    fun `the reference locale and an unknown locale or module are refused`() = myFixture.runWithConfig(config) {
        seed()

        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().missing(null, "en", 10) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().missing(null, "ja", 10) }
        Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools().write("web", "de", mapOf("common:cancel" to "Abbrechen"), "codex") }
    }

    @Test
    fun `values written are marked to review as the agent's where the module keeps reviews`() = myFixture.runWithConfig(config) {
        seed()
        val root = myFixture.tempDirFixture.findOrCreateDir("app")
        val store = store()
        WriteCommandAction.runWriteCommandAction(project) { store.enable(root) }

        tools(root).write(null, "de", mapOf("common:cancel" to "Abbrechen"), "codex")

        val review = store.reviews(root, "de").getValue(ReviewKey("common", "cancel"))
        Assertions.assertEquals(ReviewState.TO_REVIEW, review.state)
        Assertions.assertEquals("machine:codex", review.origin)
        Assertions.assertEquals(ReviewSource.of("en", "Cancel"), review.source, "the source the agent was given")
    }

    @Test
    fun `a plural form the agent translated from other is marked with the source of other`() = myFixture.runWithConfig(config) {
        seed()
        myFixture.addFileToProject("locales/ru/common.json", "{}")
        val root = myFixture.tempDirFixture.findOrCreateDir("app")
        val store = store()
        WriteCommandAction.runWriteCommandAction(project) { store.enable(root) }

        val result = tools(root).write(null, "ru", mapOf("common:item_one" to "{{count}} элемент", "common:item_few" to "{{count}} элемента"), "codex")

        Assertions.assertEquals(listOf("common:item_few", "common:item_one"), result.written)
        val reviews = store.reviews(root, "ru")
        Assertions.assertEquals(ReviewSource.of("en", "{{count}} item"), reviews.getValue(ReviewKey("common", "item_one")).source)
        Assertions.assertEquals(
            ReviewSource.of("en", "{{count}} items"), reviews.getValue(ReviewKey("common", "item_few")).source,
            "read from `other`, the source the table compares the form with"
        )
    }

    @Test
    fun `an agent never turns reviews on`() = myFixture.runWithConfig(config) {
        seed()
        val root = myFixture.tempDirFixture.findOrCreateDir("app")

        Assertions.assertFalse(tools(root).modules().single().reviews)
        tools(root).write(null, "de", mapOf("common:cancel" to "Abbrechen"), "codex")

        Assertions.assertFalse(store().isEnabled(root))
    }

    /** `de` approved on the English of the day, then `save` and `cancel` changed in English: both stale, `title` not. */
    private fun staleProject(): Pair<VirtualFile, PsiFile> {
        val en = myFixture.addFileToProject("locales/en/common.json", """{"title": "Title", "save": "Save {{what}}", "cancel": "Cancel"}""")
        val de = myFixture.addFileToProject("locales/de/common.json", """{"title": "Titel", "save": "{{what}} speichern", "cancel": "Abbrechen"}""")
        val root = myFixture.tempDirFixture.findOrCreateDir("app")
        val store = store()
        WriteCommandAction.runWriteCommandAction(project) {
            store.enable(root)
            store.decide(root, "de", ReviewKey("common", "title"), ReviewState.APPROVED, "Titel", source = ReviewSource.of("en", "Title"))
            store.decide(root, "de", ReviewKey("common", "save"), ReviewState.APPROVED, "{{what}} speichern", source = ReviewSource.of("en", "Save {{what}}"))
            store.decide(root, "de", ReviewKey("common", "cancel"), ReviewState.APPROVED, "Abbrechen", source = ReviewSource.of("en", "Cancel"))
        }
        edit(en, "\"Save {{what}}\"" to "\"Save all {{what}}\"", "\"Cancel\"" to "\"Cancel all\"")
        return root to de
    }

    private fun edit(file: PsiFile, vararg replacements: Pair<String, String>) = WriteCommandAction.runWriteCommandAction(project) {
        val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
        document.setText(replacements.fold(document.text) { text, (from, to) -> text.replace(from, to) })
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    private fun text(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    @Test
    fun `the stale translations of a locale come with the source of now and the value they replace`() = myFixture.runWithConfig(config) {
        val (root, _) = staleProject()

        val page = tools(root).stale(null, "de", 100)

        Assertions.assertEquals("en", page.sourceLocale)
        Assertions.assertEquals(
            listOf(
                TranslationAgentTools.Stale("common:cancel", "Cancel all", "Abbrechen", null),
                TranslationAgentTools.Stale("common:save", "Save all {{what}}", "{{what}} speichern", null),
            ),
            page.items
        )
        val first = tools(root).stale(null, "de", 1)
        Assertions.assertEquals(listOf("common:cancel"), first.items.map { it.key })
        Assertions.assertEquals(2, first.total, "the total counts what the limit leaves out")
    }

    @Test
    fun `a module without reviews has no stale list, refused with the reason`() = myFixture.runWithConfig(config) {
        seed()

        val refused = Assertions.assertThrows(TranslationAgentTools.Refused::class.java) { tools(myFixture.tempDirFixture.findOrCreateDir("app")).stale(null, "de", 10) }

        Assertions.assertEquals(TranslationAgentTools.REVIEWS_OFF, refused.message)
    }

    /** `title` of `de` stale per git: its source read `Title` when it was written, and `Title!` now. */
    private val gitTitle = mapOf(
        "de" to mapOf("common:title" to KeyFreshness(Freshness.STALE, "abc1234", "Title", "Title!", "Titel"))
    )

    @Test
    fun `git history alone lists a stale translation, with the source it was written from and the commit`() = myFixture.runWithConfig(config) {
        val de = seed()
        edit(myFixture.findFileInTempDir("locales/en/common.json").let { myFixture.psiManager.findFile(it)!! }, "\"Title\"" to "\"Title!\"")
        val noReviews = myFixture.tempDirFixture.findOrCreateDir("app")

        val page = tools(noReviews).stale(null, "de", 100, gitTitle)

        Assertions.assertEquals(listOf(TranslationAgentTools.Stale("common:title", "Title!", "Titel", null, "Title", "abc1234")), page.items)

        val result = applyWrite(readOffEdt { tools(noReviews).planWrite(null, "de", mapOf("common:title" to "Titel!"), "codex", gitTitle) })
        Assertions.assertEquals(listOf("common:title"), result.written, result.rejected.toString())
        Assertions.assertTrue("\"Titel!\"" in text(de), text(de))
    }

    private fun applyWrite(plan: TranslationAgentTools.WritePlan) = tools().applyWrite(plan)

    @Test
    fun `a value stale when written is replaced and marked to review on the new source, a filled one is not`() = myFixture.runWithConfig(config) {
        val (root, de) = staleProject()

        val result = tools(root).write(
            null, "de",
            mapOf("common:save" to "Alle {{what}} speichern", "common:title" to "Überschrift", "common:cancel" to "Alles abbrechen {{x}}"),
            "codex"
        )

        Assertions.assertEquals(listOf("common:save"), result.written)
        Assertions.assertEquals(TranslationAgentTools.ALREADY_FILLED, result.rejected["common:title"], "reviewed on the source of now: not stale")
        Assertions.assertTrue(result.rejected.getValue("common:cancel").startsWith(TranslationAgentTools.PLACEHOLDERS), "checked against the new source")
        val text = text(de)
        Assertions.assertTrue("\"Alle {{what}} speichern\"" in text && "\"Titel\"" in text && "\"Abbrechen\"" in text, text)
        val save = store().reviews(root, "de").getValue(ReviewKey("common", "save"))
        Assertions.assertEquals(ReviewState.TO_REVIEW, save.state)
        Assertions.assertEquals("machine:codex", save.origin)
        Assertions.assertEquals(ReviewSource.of("en", "Save all {{what}}"), save.source, "the new source: no longer stale")
        Assertions.assertEquals(listOf("common:cancel"), tools(root).stale(null, "de", 10).items.map { it.key })
    }

    @Test
    fun `a stale value fixed between the listing and the write is refused, never replaced`() = myFixture.runWithConfig(config) {
        val (root, de) = staleProject()
        Assertions.assertEquals(listOf("common:cancel", "common:save"), tools(root).stale(null, "de", 10).items.map { it.key })

        edit(de, "\"Abbrechen\"" to "\"Alles abbrechen\"")
        val result = tools(root).write(null, "de", mapOf("common:cancel" to "Alle abbrechen"), "codex")

        Assertions.assertEquals(emptyList<String>(), result.written)
        Assertions.assertEquals(TranslationAgentTools.ALREADY_FILLED, result.rejected["common:cancel"], "no longer stale when written")
        Assertions.assertTrue("\"Alles abbrechen\"" in text(de), text(de))
    }

    @Test
    fun `a stale value changed while being written is refused with its own reason, the others written`() = myFixture.runWithConfig(config) {
        val (root, de) = staleProject()
        val tools = tools(root).apply { beforeWrite = { edit(de, "\"Abbrechen\"" to "\"Alles abbrechen\"") } }

        val result = tools.write(null, "de", mapOf("common:cancel" to "Alle abbrechen", "common:save" to "Alle {{what}} speichern"), "codex")

        Assertions.assertEquals(listOf("common:save"), result.written)
        Assertions.assertEquals(TranslationAgentTools.CHANGED, result.rejected["common:cancel"])
        val text = text(de)
        Assertions.assertTrue("\"Alles abbrechen\"" in text && "\"Alle {{what}} speichern\"" in text, text)
        Assertions.assertEquals(ReviewState.APPROVED, store().reviews(root, "de").getValue(ReviewKey("common", "cancel")).state, "not marked")
    }

    /** `user` is a text there, below which no key can be written: it was listed as written. */
    @Test
    fun `a value its file refuses is told with the reason, never listed as written`() = myFixture.runWithConfig(config) {
        myFixture.addFileToProject("locales/en/common.json", """{"title": "Title", "user": {"name": "Name"}}""")
        val de = myFixture.addFileToProject("locales/de/common.json", """{"user": "Benutzer"}""")

        val result = tools().write(null, "de", mapOf("common:title" to "Titel", "common:user.name" to "Name"), "codex")

        Assertions.assertEquals(listOf("common:title"), result.written)
        Assertions.assertEquals("Not written: " + WriteResult.CONFLICT.reason(), result.rejected["common:user.name"])
        Assertions.assertTrue("Benutzer" in FileDocumentManager.getInstance().getDocument(de.virtualFile)!!.text)
    }

    @Test
    fun `a missing value the user fills between the plan and the write is refused, nothing written over it`() = myFixture.runWithConfig(config) {
        val de = seed()
        val plan = readOffEdt { tools().planWrite(null, "de", mapOf("common:cancel" to "Abbrechen"), "codex") }

        edit(de, "\"save\": \"\"" to "\"save\": \"\", \"cancel\": \"Stornieren\"")
        val result = tools().applyWrite(plan)

        Assertions.assertEquals(emptyList<String>(), result.written)
        Assertions.assertEquals(TranslationAgentTools.CHANGED, result.rejected["common:cancel"])
        Assertions.assertTrue("\"Stornieren\"" in text(de) && "Abbrechen" !in text(de), text(de))
    }

    @Test
    fun `a file edited elsewhere between the plan and the write still takes the values still missing`() = myFixture.runWithConfig(config) {
        val de = seed()
        val plan = readOffEdt { tools().planWrite(null, "de", mapOf("common:cancel" to "Abbrechen"), "codex") }

        edit(de, "\"Titel\"" to "\"Überschrift\"")
        val result = tools().applyWrite(plan)

        Assertions.assertEquals(listOf("common:cancel"), result.written, result.rejected.toString())
        Assertions.assertTrue("\"Abbrechen\"" in text(de) && "\"Überschrift\"" in text(de), text(de))
    }

    private fun terms() {
        myFixture.addFileToProject(
            "locales/en/common.json",
            """{"invite": "Invite a trustee", "dashboard": "Dashboard", "remove": "Remove the trustee", "home": "Back to the dashboard",
               "close": "Close"}"""
        )
        myFixture.addFileToProject("locales/fr/common.json", """{"invite": "Inviter un trustee", "dashboard": "Panel", "close": "Fermer"}""")
    }

    /** The benchmark of the DEV article: an agent reading only the source text wrote « fiduciaires » for a term French keeps in English. */
    @Test
    fun `a page of missing values comes with the translations in place that share its words`() = myFixture.runWithConfig(config) {
        terms()

        val page = tools().missing(null, "fr", 100)

        Assertions.assertEquals(listOf("common:home", "common:remove"), page.items.map { it.key })
        Assertions.assertEquals(mapOf("Invite a trustee" to "Inviter un trustee", "Dashboard" to "Panel"), page.examples)
        Assertions.assertNull(page.glossary, "no glossary in the project")
    }

    @Test
    fun `a page whose words no translation in place shares comes without examples`() = myFixture.runWithConfig(config) {
        seed()

        Assertions.assertNull(tools().missing(null, "de", 100).examples, "« Titel » shares no word with the page")
    }

    @Test
    fun `a page of missing values comes with the project's glossary for its locale`() = myFixture.runWithConfig(config) {
        terms()
        val settings = MachineTranslationSettings.getInstance(project)
        settings.loadState(
            MachineTranslationSettings.Settings(
                glossary = mutableListOf(
                    GlossaryTerm("Acme"), GlossaryTerm("cart", linkedMapOf("fr" to "panier")), GlossaryTerm("bag", linkedMapOf("de" to "Tasche"))
                )
            )
        )
        try {
            Assertions.assertEquals(mapOf("Acme" to "Acme", "cart" to "panier"), tools().missing(null, "fr", 100).glossary)
        } finally {
            settings.loadState(MachineTranslationSettings.Settings())
        }
    }
}
