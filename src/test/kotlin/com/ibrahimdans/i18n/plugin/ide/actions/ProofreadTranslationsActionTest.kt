package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.dialog.ProofreadPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.review.Review
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewSource
import com.ibrahimdans.i18n.plugin.review.ReviewState
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.translate.Cancellation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.translate.ProofreadEntry
import com.ibrahimdans.i18n.plugin.translate.ProofreadOutcome
import com.ibrahimdans.i18n.plugin.translate.ProofreadRemark
import com.ibrahimdans.i18n.plugin.translate.ProofreadRequest
import com.ibrahimdans.i18n.plugin.translate.Proofreader
import com.ibrahimdans.i18n.plugin.translate.TranslatedBy
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.datatransfer.DataFlavor
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * *Proofread Translations*: nothing leaves before the user agrees, a remark kept becomes an entry of the
 * review thread and no translation is written, and what was not read is never taken as right.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class ProofreadTranslationsActionTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private val claude = TranslatedBy("Claude", false)

    private val requests = ConcurrentLinkedQueue<ProofreadRequest>()

    private fun proofreader(answer: (ProofreadRequest) -> ProofreadOutcome) = object : Proofreader {
        override val engines = listOf(claude)
        override fun proofread(request: ProofreadRequest, cancellation: Cancellation?): ProofreadOutcome {
            requests += request
            return answer(request)
        }
    }

    /** Remarks on each entry, proposing "Enregistrer". */
    private val remarking = proofreader { request ->
        ProofreadOutcome.Read(request.entries.map { ProofreadRemark(it, "Odd", "Enregistrer") }, claude)
    }

    private val save = ReviewKey("common", "save")

    private fun reviewRoot(): VirtualFile {
        val root = myFixture.tempDirFixture.findOrCreateDir("app")
        val store = ReviewStore.getInstance(project).apply {
            now = { Instant.parse("2026-12-24T09:00:00Z") }
            reviewer = { "Alice" }
        }
        WriteCommandAction.runWriteCommandAction(project) { store.enable(root) }
        return root
    }

    private fun reviews(root: VirtualFile): Map<ReviewKey, Review> = ReviewStore.getInstance(project).reviews(root, "fr")

    /** Whether the remarks of the last pass were recorded; null when none was handed over. */
    private var saved: Boolean? = null

    /** Runs the pass, on `fr` by default, answering its two questions; returns what the user was asked. */
    private fun pass(
        root: VirtualFile, proofreader: Proofreader, agree: Boolean = true, wanted: Map<String, Collection<String>?> = mapOf("fr" to null),
        onConfirm: () -> Unit = {}, keep: (Proofreading.Result) -> List<Proofreading.Found>? = { it.found },
    ): List<String> {
        saved = null
        val asked = mutableListOf<String>()
        val confirm = Proofreading.confirm
        val preview = Proofreading.preview
        Proofreading.confirm = { _, message -> asked += message; onConfirm(); agree }
        Proofreading.preview = { _, _, result, _, save -> keep(result)?.let { saved = save(it) } }
        try {
            val job = Proofreading.run(project, null, root, "en", wanted, proofreader)
            PlatformTestUtil.waitWithEventsDispatching("the proofreading never ended", { job.isCompleted }, 30)
        } finally {
            Proofreading.confirm = confirm
            Proofreading.preview = preview
        }
        return asked
    }

    @Test
    fun `a remark kept becomes a review entry, no translation is written, and a second run sends nothing`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Sauver"}""")
        val root = reviewRoot()

        val asked = pass(root, remarking)

        Assertions.assertTrue("Claude" in asked.single(), asked.single())
        val review = reviews(root).getValue(save)
        Assertions.assertEquals(ReviewState.TO_REVIEW, review.state)
        Assertions.assertEquals(ReviewSource.of("en", "Save"), review.source)
        val event = review.thread.single()
        Assertions.assertEquals(listOf("machine:Claude", "Odd", "Enregistrer"), listOf(event.by, event.text, event.suggestion))
        Assertions.assertEquals("""{"save": "Sauver"}""", FileDocumentManager.getInstance().getDocument(fr.virtualFile)!!.text)

        Assertions.assertTrue(pass(root, remarking).isEmpty(), "nothing left to ask about")
        Assertions.assertEquals(1, requests.size)
        Assertions.assertEquals(1, reviews(root).getValue(save).thread.size)
    }

    @Test
    fun `refused, nothing is sent, and a cancelled preview records nothing`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Sauver"}""")
        val root = reviewRoot()

        pass(root, remarking, agree = false)
        Assertions.assertTrue(requests.isEmpty())

        pass(root, remarking, keep = { null })
        Assertions.assertEquals(1, requests.size)
        Assertions.assertTrue(reviews(root).isEmpty())
    }

    @Test
    fun `a proposal losing a variable is not recorded as a suggestion, and a changed value gets no remark`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save {{what}}", "cancel": "Cancel"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Sauver {{what}}", "cancel": "Annuler"}""")
        val root = reviewRoot()
        val found = listOf(
            Proofreading.Found(ProofreadRemark(ProofreadEntry("common:save", "Save {{what}}", "Sauver {{what}}"), "Odd", "Enregistrer"), claude, "fr"),
            Proofreading.Found(ProofreadRemark(ProofreadEntry("common:cancel", "Cancel", "Anuler"), "Typo", "Annuler"), claude, "fr"),
        )

        Assertions.assertEquals(1, Proofreading.write(project, null, root, "en", found))

        Assertions.assertEquals(setOf(save), reviews(root).keys)
        Assertions.assertNull(reviews(root).getValue(save).thread.single().suggestion)
    }

    /** A review file left in a merge conflict, or put back in order, by a hand edit. */
    private fun rewriteReviews(root: VirtualFile, text: String) {
        WriteCommandAction.runWriteCommandAction(project) {
            val directory = ReviewLocation.directoryOf(root)!!
            val file = ReviewLocation.fileOf(directory, "fr") ?: directory.createChildData(this, "fr.json")
            FileDocumentManager.getInstance().getDocument(file)!!.setText(text)
        }
    }

    private fun withErrors(block: () -> Unit): List<String> {
        val errors = mutableListOf<String>()
        TestDialogManager.setTestDialog { message -> errors += message; Messages.OK }
        try {
            block()
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        return errors
    }

    @Test
    fun `an unreadable review file is told before the question, or right after it, and nothing is sent`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Sauver"}""")
        val root = reviewRoot()
        val expected = listOf(PluginBundle.message("review.write.failed", "fr"))

        val before = withErrors { Assertions.assertEquals(1, pass(root, remarking, onConfirm = { rewriteReviews(root, CONFLICT) }).size) }
        Assertions.assertEquals(expected, before, "broken while the question was open")

        val broken = withErrors { Assertions.assertTrue(pass(root, remarking).isEmpty(), "not even asked") }
        Assertions.assertEquals(expected, broken)
        Assertions.assertTrue(requests.isEmpty(), "nothing sent")
        Assertions.assertFalse(ReviewStore.getInstance(project).canUpdate(root, "fr"))
        Assertions.assertTrue(ReviewStore.getInstance(project).canUpdate(root, "de"), "no file yet")
    }

    @Test
    fun `remarks that cannot be recorded are said not to be, and are recorded once the file is corrected`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Sauver"}""")
        val root = reviewRoot()
        var found = emptyList<Proofreading.Found>()

        pass(root, remarking, keep = { result -> rewriteReviews(root, CONFLICT); result.found.also { found = it } })

        Assertions.assertEquals(false, saved)
        rewriteReviews(root, "")
        Assertions.assertEquals(1, Proofreading.write(project, null, root, "en", found))
        Assertions.assertEquals(setOf(save), reviews(root).keys)
    }

    @Test
    fun `the preview stays open while its remarks are not recorded, and copies them`() {
        val found = listOf(Proofreading.Found(ProofreadRemark(ProofreadEntry("common:save", "Save", "Sauver"), "Odd", "Enregistrer"), claude, "fr"))
        var recorded = false
        val dialog = ProofreadPreviewDialog(project, "fr", Proofreading.Result(found, 1, emptyMap(), 0)) { recorded }
        try {
            dialog.confirm()
            Assertions.assertFalse(dialog.isOK, "still open")
            Assertions.assertEquals(found, dialog.kept())

            dialog.copy()
            Assertions.assertEquals(
                "common:save (fr), Claude\nSave → Sauver\nOdd\n→ Enregistrer", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
            )

            recorded = true
            dialog.confirm()
            Assertions.assertTrue(dialog.isOK)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun `chosen keys of several locales are proofread, the others left alone`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save", "cancel": "Cancel"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Sauver", "cancel": "Annuler"}""")
        addFileToProject("locales/de/common.json", """{"save": "Sichern", "cancel": "Abbrechen"}""")
        val root = reviewRoot()

        val asked = pass(root, remarking, wanted = mapOf("fr" to listOf("common:save"), "de" to listOf("common:cancel")))

        Assertions.assertTrue("fr, de" in asked.single(), asked.single())
        Assertions.assertEquals(
            mapOf("fr" to listOf("common:save"), "de" to listOf("common:cancel")),
            requests.associate { request -> request.target to request.entries.map { it.key } }
        )
        Assertions.assertEquals(setOf(save), reviews(root).keys)
        Assertions.assertEquals(setOf(ReviewKey("common", "cancel")), ReviewStore.getInstance(project).reviews(root, "de").keys)
    }

    @Test
    fun `without an engine the entry point starts nothing`() {
        val previous = ProofreadTranslationsAction.proofreader
        ProofreadTranslationsAction.proofreader = { null }
        try {
            Assertions.assertNull(ProofreadTranslationsAction.proofread(project, null, mapOf("fr" to null)))
        } finally {
            ProofreadTranslationsAction.proofreader = previous
        }
    }

    @Test
    fun `the plan takes the translations with a source, a plural form from its other, with their notes`() {
        val translations = mapOf(
            "common:title" to mapOf("en" to "Title", "ru" to "Заголовок"),
            "common:empty" to mapOf("en" to "Empty", "ru" to ""),
            "common:orphan" to mapOf("ru" to "Один"),
            "common:item_other" to mapOf("en" to "{{count}} items"),
            "common:item_few" to mapOf("ru" to "{{count}} элемента"),
        )

        val plan = Proofreading.planOf(translations, emptyMap(), mapOf("common:title" to KeyNote("Page heading")), "en", "ru", config)

        Assertions.assertEquals(
            listOf(
                ProofreadEntry("common:item_few", "{{count}} items", "{{count}} элемента"),
                ProofreadEntry("common:title", "Title", "Заголовок", "Page heading"),
            ),
            plan.entries
        )
        Assertions.assertEquals(0, plan.left)
    }

    @Test
    fun `failures are counted apart from the translations read, and two in a row stop the pass`() {
        val entries = (1..100).map { ProofreadEntry("k$it", "a", "b") }

        val result = Proofreading.proofread(entries, proofreader { ProofreadOutcome.Failed("down") }, "en", "fr", EmptyProgressIndicator())!!

        Assertions.assertEquals(0, result.read)
        Assertions.assertTrue(result.found.isEmpty())
        Assertions.assertEquals(100, result.failures.values.sum())
        Assertions.assertTrue(requests.size < 10, "${requests.size} requests sent to an engine that is down")
        Assertions.assertTrue(Proofreading.notesOf(result).any { "down" in it })
    }

    @Test
    fun `a cancelled pass gives nothing`() {
        val entries = listOf(ProofreadEntry("k", "a", "b"))

        Assertions.assertNull(Proofreading.proofread(entries, proofreader { throw ProcessCanceledException() }, "en", "fr", EmptyProgressIndicator()))
    }

    @Test
    fun `the preview leaves approved translations unchecked and shows an engine's markup as text`() {
        val found = listOf("a", "b").map { key ->
            Proofreading.Found(ProofreadRemark(ProofreadEntry(key, "Save", "Sauver"), "<html><img src='http://x'>", "Enregistrer"), claude, "fr")
        }
        val dialog = ProofreadPreviewDialog(project, "fr", Proofreading.Result(found, 2, mapOf("down" to 3), 0), mapOf("fr" to setOf("a"))) { true }
        try {
            Assertions.assertEquals(listOf(found[1]), dialog.kept())
            Assertions.assertFalse(dialog.rows.model.getValueAt(0, 4).toString().startsWith("<html"))
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    private companion object {
        const val CONFLICT = "<<<<<<< HEAD\n{"
    }
}
