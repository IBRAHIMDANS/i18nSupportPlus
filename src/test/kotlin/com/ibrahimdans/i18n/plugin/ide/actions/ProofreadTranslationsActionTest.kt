package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.dialog.ProofreadPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.review.Review
import com.ibrahimdans.i18n.plugin.review.ReviewKey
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
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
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

    /** Runs the pass on `fr`, answering its two questions; returns what the user was asked. */
    private fun pass(
        root: VirtualFile, proofreader: Proofreader, agree: Boolean = true,
        keep: (Proofreading.Result) -> List<Proofreading.Found>? = { it.found },
    ): List<String> {
        val asked = mutableListOf<String>()
        val confirm = Proofreading.confirm
        val preview = Proofreading.preview
        Proofreading.confirm = { _, message -> asked += message; agree }
        Proofreading.preview = { _, _, result, _ -> keep(result) }
        try {
            val job = Proofreading.run(project, null, root, "en", "fr", proofreader)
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
            Proofreading.Found(ProofreadRemark(ProofreadEntry("common:save", "Save {{what}}", "Sauver {{what}}"), "Odd", "Enregistrer"), claude),
            Proofreading.Found(ProofreadRemark(ProofreadEntry("common:cancel", "Cancel", "Anuler"), "Typo", "Annuler"), claude),
        )

        Assertions.assertEquals(1, Proofreading.write(project, null, root, "en", "fr", found))

        Assertions.assertEquals(setOf(save), reviews(root).keys)
        Assertions.assertNull(reviews(root).getValue(save).thread.single().suggestion)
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
            Proofreading.Found(ProofreadRemark(ProofreadEntry(key, "Save", "Sauver"), "<html><img src='http://x'>", "Enregistrer"), claude)
        }
        val dialog = ProofreadPreviewDialog(project, "fr", Proofreading.Result(found, 2, mapOf("down" to 3), 0), setOf("a"))
        try {
            Assertions.assertEquals(listOf(found[1]), dialog.kept())
            Assertions.assertFalse(dialog.rows.model.getValueAt(0, 4).toString().startsWith("<html"))
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }
}
