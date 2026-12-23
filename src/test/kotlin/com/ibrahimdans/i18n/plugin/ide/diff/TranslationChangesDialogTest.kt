package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.dialog.MachineTranslationPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.translate.Cancellation
import com.ibrahimdans.i18n.plugin.translate.TranslatedBy
import com.ibrahimdans.i18n.plugin.translate.Translation
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.translate.TranslationRequest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * *Retranslate Lagging…* on the lagging view of the translation changes: the keys the reference
 * changed and a locale did not follow are translated again and written — without reviews too —
 * a value edited since the preview being left as it is.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class TranslationChangesDialogTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private val engine = object : TranslationProvider {
        override fun translate(request: TranslationRequest, cancellation: Cancellation?): List<Translation> =
            request.texts.map { Translation.Done("[${request.target}] $it", TranslatedBy("DeepL", false)) }
    }

    /** The working copy's changes, given each changed file's text before the change. */
    private fun changes(vararg before: Pair<PsiFile, String?>): TranslationChanges = ReadAction.compute<TranslationChanges, RuntimeException> {
        val files = before.map { (file, text) ->
            LocalTranslationChanges.versionsOf(PsiManager.getInstance(project).findFile(file.virtualFile)!!, text)!!
        }
        LocalTranslationChanges.compare(project, files)
    }

    private fun preview(found: TranslationChanges): List<LaggingRetranslation.Preview> =
        LaggingRetranslation.translate(LaggingRetranslation.batchesOf(project, found), engine, "en", EmptyProgressIndicator())!!

    private fun text(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    private fun edit(file: PsiFile, from: String, to: String) = WriteCommandAction.runWriteCommandAction(project) {
        val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
        document.setText(document.text.replace(from, to))
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    /** What the preview of [preview] writes, every proposal checked and the review box as it comes. */
    private fun write(preview: LaggingRetranslation.Preview, check: (MachineTranslationPreviewDialog) -> Unit = {}) {
        val root = ReviewLocation.rootOf(project, preview.module)
        val dialog = MachineTranslationPreviewDialog(project, "fr", preview.proposals, listOfNotNull(root))
        try {
            check(dialog)
            LaggingRetranslation.writeChecked(project, preview, "en", dialog)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun `a key the reference changed and a locale did not follow is proposed, then written without reviews`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all", "cancel": "Cancel", "new": "New"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer", "cancel": "Annuler"}""")
        val found = changes(en to """{"save": "Save", "cancel": "Cancel"}""")

        val previews = preview(found)

        val proposals = previews.single().proposals
        Assertions.assertNull(previews.single().module, "a single scope without modules")
        Assertions.assertEquals(
            listOf(MachineFill.Item("common:new", "New"), MachineFill.Item("common:save", "Save all", current = "Enregistrer")),
            proposals.map { it.item },
            "the unchanged key is not proposed; the added one is filled, the changed one replaced"
        )
        write(previews.single()) { dialog ->
            Assertions.assertFalse(dialog.markForReview.isVisible, "reviews off: nothing to mark")
        }

        val written = text(fr)
        Assertions.assertTrue("\"[fr] Save all\"" in written && "\"[fr] New\"" in written && "\"Annuler\"" in written, written)
        val root = ReviewLocation.rootOf(project, null)
        if (root != null) Assertions.assertFalse(ReviewStore.getInstance(project).isEnabled(root), "no reviews folder created")
    }

    @Test
    fun `a text the project already translates under another key is not sent to the engine`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save", "store": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")

        val proposal = preview(changes(en to """{"save": "Save"}""")).single().proposals.single()

        Assertions.assertEquals("common:store", proposal.item.key)
        Assertions.assertEquals("Enregistrer", (proposal.result as Translation.Done).text)
        Assertions.assertEquals(MachineFill.MEMORY_ENGINE, (proposal.result as Translation.Done).engine)
    }

    @Test
    fun `a locale that followed the change is not proposed`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Tout enregistrer"}""")

        val found = changes(en to """{"save": "Save"}""", fr to """{"save": "Enregistrer"}""")

        Assertions.assertEquals(emptyList<LaggingLocale>(), found.lagging)
        Assertions.assertEquals(emptyList<LaggingRetranslation.Batch>(), LaggingRetranslation.batchesOf(project, found))
    }

    @Test
    fun `a plural group followed through another form is not proposed, one left behind brings its forms`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"item_one": "{{count}} item!", "item_other": "{{count}} items", "file_one": "{{count}} file!", "file_other": "{{count}} files"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"item_one": "{{count}} élément", "item_other": "{{count}} éléments!", "file_one": "{{count}} fichier", "file_other": "{{count}} fichiers"}""")

        val found = changes(
            en to """{"item_one": "{{count}} item", "item_other": "{{count}} items", "file_one": "{{count}} file", "file_other": "{{count}} files"}""",
            fr to """{"item_one": "{{count}} élément", "item_other": "{{count}} éléments", "file_one": "{{count}} fichier", "file_other": "{{count}} fichiers"}""",
        )

        val keys = preview(found).single().proposals.map { it.item }
        Assertions.assertTrue(keys.none { it.key.startsWith("common:item_") }, "item followed through item_other: $keys")
        Assertions.assertTrue(MachineFill.Item("common:file_one", "{{count}} file!", current = "{{count}} fichier") in keys, keys.toString())
        Assertions.assertTrue(MachineFill.Item("common:file_other", "{{count}} files", current = "{{count}} fichiers") in keys, keys.toString())
    }

    @Test
    fun `a value edited between the preview and the write is not replaced`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all", "cancel": "Cancel all"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer", "cancel": "Annuler"}""")
        val previews = preview(changes(en to """{"save": "Save", "cancel": "Cancel"}"""))

        edit(fr, "\"Annuler\"", "\"Tout annuler\"")
        write(previews.single())

        val written = text(fr)
        Assertions.assertTrue("\"Tout annuler\"" in written && "[fr] Cancel all" !in written, written)
        Assertions.assertTrue("\"[fr] Save all\"" in written, written)
    }

    @Test
    fun `a reference edited since the comparison is not proposed`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val found = changes(en to """{"save": "Save"}""")

        edit(en, "\"Save all\"", "\"Save everything\"")

        Assertions.assertEquals(emptyList<LaggingRetranslation.Batch>(), LaggingRetranslation.batchesOf(project, found))
    }

    /**
     * The roots name `src/`: the fixture's files live under an in-memory `/src`, which the loader's
     * project-relative path keeps, disjoint from the project's base path.
     */
    @Test
    fun `keys go by module, a namesake in another module is left alone`() = myFixture.runWithConfig(
        config.copy(modules = listOf(ModuleConfig(name = "web", rootDirectory = "src/apps/web"), ModuleConfig(name = "admin", rootDirectory = "src/apps/admin")))
    ) {
        val en = addFileToProject("apps/web/locales/en/common.json", """{"title": "Web app"}""")
        addFileToProject("apps/web/locales/fr/common.json", """{"title": "Web"}""")
        addFileToProject("apps/admin/locales/en/common.json", """{"title": "Admin"}""")
        val adminFr = addFileToProject("apps/admin/locales/fr/common.json", """{"title": "Administration"}""")

        val previews = preview(changes(en to """{"title": "Web"}"""))

        Assertions.assertEquals(listOf("web"), previews.map { it.module?.name })
        Assertions.assertEquals(listOf(MachineFill.Item("common:title", "Web app", current = "Web")), previews.single().proposals.map { it.item })
        write(previews.single())
        Assertions.assertTrue("\"Administration\"" in text(adminFr), text(adminFr))
    }

    /**
     * `admin` translates from `fr`: the lagging keys were found against the project's `en`, so its
     * `fr` — its source — would be overwritten from a translation. It is left out and named instead.
     */
    @Test
    fun `a module translating from another reference is left out and named`() = myFixture.runWithConfig(
        config.copy(
            modules = listOf(
                ModuleConfig(name = "web", rootDirectory = "src/apps/web"),
                ModuleConfig(name = "admin", rootDirectory = "src/apps/admin", referenceLocale = "fr"),
            )
        )
    ) {
        val webEn = addFileToProject("apps/web/locales/en/common.json", """{"title": "Web app"}""")
        addFileToProject("apps/web/locales/fr/common.json", """{"title": "Web"}""")
        val adminEn = addFileToProject("apps/admin/locales/en/common.json", """{"heading": "Admin panel"}""")
        addFileToProject("apps/admin/locales/fr/common.json", """{"heading": "Administration"}""")
        val found = changes(webEn to """{"title": "Web"}""", adminEn to """{"heading": "Admin"}""")
        Assertions.assertEquals("en", found.referenceLocale)

        val plan = LaggingRetranslation.planOf(project, found)

        Assertions.assertEquals(listOf("web"), plan.batches.map { it.module?.name }, "web translates from en: compared to its own")
        Assertions.assertEquals(listOf("admin"), plan.otherReference.map { it.name }, "admin translates from fr: reported")
        val previews = LaggingRetranslation.translate(plan.batches, engine, "en", EmptyProgressIndicator())!!
        Assertions.assertEquals(listOf(MachineFill.Item("common:title", "Web app", current = "Web")), previews.single().proposals.map { it.item })
    }

    /** `admin` holds no `en` file, so no lagging key leads to it: it is named all the same. */
    @Test
    fun `a module translating from another reference is named even without a file in the project reference`() = myFixture.runWithConfig(
        config.copy(
            modules = listOf(
                ModuleConfig(name = "web", rootDirectory = "src/apps/web"),
                ModuleConfig(name = "admin", rootDirectory = "src/apps/admin", referenceLocale = "fr"),
            )
        )
    ) {
        val webEn = addFileToProject("apps/web/locales/en/common.json", """{"title": "Web app"}""")
        addFileToProject("apps/web/locales/fr/common.json", """{"title": "Web"}""")
        addFileToProject("apps/admin/locales/fr/common.json", """{"title": "Administration"}""")
        addFileToProject("apps/admin/locales/de/common.json", """{"title": "Verwaltung"}""")
        val found = changes(webEn to """{"title": "Web"}""")

        val plan = LaggingRetranslation.planOf(project, found)

        Assertions.assertEquals(listOf("admin"), plan.otherReference.map { it.name })
        Assertions.assertEquals(listOf("web"), plan.batches.map { it.module?.name }, "no batch for admin")
    }

    private val twoReferences = config.copy(
        modules = listOf(
            ModuleConfig(name = "web", rootDirectory = "src/apps/web"),
            ModuleConfig(name = "admin", rootDirectory = "src/apps/admin", referenceLocale = "fr"),
        )
    )

    /** `web` translates from `en` and `admin` from `fr`; each changes its own reference. */
    private fun twoReferenceChanges(): TranslationChanges {
        val webEn = addFileToProject("apps/web/locales/en/common.json", """{"title": "Web app"}""")
        addFileToProject("apps/web/locales/fr/common.json", """{"title": "Web"}""")
        addFileToProject("apps/admin/locales/en/common.json", """{"heading": "Admin"}""")
        val adminFr = addFileToProject("apps/admin/locales/fr/common.json", """{"heading": "Tableau d'administration"}""")
        return changes(webEn to """{"title": "Web"}""", adminFr to """{"heading": "Administration"}""")
    }

    /**
     * With `fr` chosen, the lagging locales are compared with `fr`: `admin`'s `en` is proposed from
     * its `fr` text, and `web`, which translates from `en`, is left out and named.
     */
    @Test
    fun `another reference chosen proposes the lagging locales of the modules translating from it`() = myFixture.runWithConfig(twoReferences) {
        val found = twoReferenceChanges()
        Assertions.assertEquals("en", found.referenceLocale, "the project's reference by default")
        Assertions.assertEquals(listOf("en", "fr"), found.references)

        val fr = ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.against(project, found.changes, "fr") }

        Assertions.assertEquals("fr", fr.referenceLocale)
        Assertions.assertEquals(listOf(LaggingLocale("common", listOf("heading"), "en")), fr.lagging)
        val plan = LaggingRetranslation.planOf(project, fr)
        Assertions.assertEquals(listOf("admin"), plan.batches.map { it.module?.name })
        Assertions.assertEquals(listOf("web"), plan.otherReference.map { it.name })
        val previews = LaggingRetranslation.translate(plan.batches, engine, "fr", EmptyProgressIndicator())!!
        Assertions.assertEquals(
            listOf(MachineFill.Item("common:heading", "Tableau d'administration", current = "Admin")),
            previews.single().proposals.map { it.item },
            "translated from admin's fr"
        )
    }

    @Test
    fun `the project reference keeps the comparison of a single reference`() = myFixture.runWithConfig(twoReferences) {
        val found = twoReferenceChanges()

        val plan = LaggingRetranslation.planOf(project, found)

        Assertions.assertEquals(listOf("web"), plan.batches.map { it.module?.name })
        Assertions.assertEquals(listOf("admin"), plan.otherReference.map { it.name })
        Assertions.assertEquals(found, ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.against(project, found.changes, "en") })
    }

    @Test
    fun `the dialog offers the references of the modules and compares with the one picked`() = myFixture.runWithConfig(twoReferences) {
        val dialog = TranslationChangesDialog(project, twoReferenceChanges())
        try {
            Assertions.assertTrue(dialog.reference.isVisible)
            Assertions.assertEquals("en", dialog.reference.selectedItem)
            dialog.reference.selectedItem = "fr"
            Assertions.assertEquals("fr", dialog.shown.referenceLocale)
            Assertions.assertEquals(listOf(LaggingLocale("common", listOf("heading"), "en")), dialog.shown.lagging)
            dialog.reference.selectedItem = "en"
            Assertions.assertEquals(listOf(LaggingLocale("common", listOf("title"), "fr")), dialog.shown.lagging)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun `the button shows on the lagging view only`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val dialog = TranslationChangesDialog(project, changes(en to """{"save": "Save"}"""))
        try {
            Assertions.assertFalse(dialog.reference.isVisible, "a single reference: nothing to pick")
            Assertions.assertFalse(dialog.retranslate.isVisible, "all the changes: nothing to retranslate from there")
            dialog.showLaggingOnly(true)
            Assertions.assertTrue(dialog.retranslate.isVisible)
            Assertions.assertEquals(PluginBundle.message("diff.translation.retranslate"), dialog.retranslate.text)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    @Test
    fun `a retranslation cancelled from its progress previews nothing and writes nothing`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save all"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val found = changes(en to """{"save": "Save"}""")
        val before = text(fr)
        val started = CountDownLatch(1)
        val progress = AtomicReference<ProgressIndicator>()
        // A translation that ends only once its progress is cancelled, as a real engine does between its waits.
        val endless: (List<LaggingRetranslation.Batch>, TranslationProvider, String, ProgressIndicator) -> List<LaggingRetranslation.Preview>? =
            { _, _, _, indicator ->
                progress.set(indicator)
                started.countDown()
                while (!indicator.isCanceled) Thread.onSpinWait()
                indicator.checkCanceled()
                null
            }
        // The Cancel button of the modal progress, pressed from outside: the EDT is busy in the modal loop meanwhile.
        val cancel = AppExecutorUtil.getAppExecutorService().submit {
            if (started.await(30, TimeUnit.SECONDS)) progress.get().cancel()
        }
        TestDialogManager.setTestDialog { message -> throw AssertionError("Unexpected modal: $message") }
        val job = try {
            LaggingRetranslation.run(project, found, engine, endless)!!.also { job ->
                PlatformTestUtil.waitWithEventsDispatching("the cancelled retranslation never ended", { job.isCompleted }, 30)
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            }
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
            cancel.cancel(true)
        }

        Assertions.assertEquals(0L, started.count, "the translation started")
        Assertions.assertTrue(job.isCancelled, "the job ends cancelled")
        Assertions.assertEquals(before, text(fr), "no translation written")
    }
}
