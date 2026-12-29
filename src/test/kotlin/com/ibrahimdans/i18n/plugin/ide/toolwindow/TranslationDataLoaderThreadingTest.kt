package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * How the tool window actually calls this loader: from a pooled thread, holding no read action.
 * `TreeViewPanel`, `TableViewPanel` and `TranslationStatsPanel` (twice) all do, and they call
 * [TranslationDataLoader.discoverLocales] and [TranslationDataLoader.loadAllTranslations] one
 * after the other. Every other case in this package calls them from the test thread instead, so
 * nothing covered the path the IDE takes — which is how the read-action defect reached a release.
 *
 * Under the test logger the platform's "Read access is allowed from inside read-action only"
 * becomes a test failure, so this pins the contract: whatever these two touch, they open their
 * own read actions. Verified against a loader with that read action removed, where it fails on
 * exactly that message.
 */
class TranslationDataLoaderThreadingTest : PlatformBaseTest() {

    @Test
    fun theToolWindowPathReadsFromAPooledThreadWithoutAReadAction() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}}""")

        val loaded = ApplicationManager.getApplication()
            .executeOnPooledThread<Pair<List<String>, Map<String, Map<String, String>>>> {
                TranslationDataLoader.discoverLocales(project) to
                        TranslationDataLoader.loadAllTranslations(project)
            }
            .get(30, TimeUnit.SECONDS)

        assertEquals(listOf("en", "fr"), loaded.first, "both locales must be discovered")
        assertEquals(
            mapOf("en" to "Home", "fr" to "Accueil"),
            loaded.second["common:menu.home"],
            "the whole batch must be loaded, not the first source only"
        )
    }

    /** A click in a popup of *Stats* reaches the EDT with no read access: the edit dialog failed to open (#1175). */
    @Test
    fun theTranslationsAreReadOnTheEdtWithoutReadAccess() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        val sources = TranslationDataLoader.findSources(project)
        val application = ApplicationManager.getApplication() as ApplicationImpl

        val loaded = application.rwLock.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
            assertTrue(application.isDispatchThread)
            assertFalse(application.isReadAccessAllowed, "the EDT still reads: the test proves nothing")
            TranslationDataLoader.translationsOf(project, sources)
        }

        assertEquals(mapOf("common:menu.home" to mapOf("en" to "Home")), loaded)
    }

    /** Typing is a write action: it must cancel the load rather than wait for it to end. */
    @Test
    fun aWriteRequestedDuringALoadDoesNotWaitForTheLoadToEnd() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}}""")
        val reading = CountDownLatch(1)
        val written = AtomicBoolean()
        val readEndedBeforeTheWrite = AtomicBoolean()
        val sources = TranslationDataLoader.findSources(project).map { source ->
            source.copy(tree = source.tree?.let { real ->
                object : Tree<PsiElement> by real {
                    override fun findChildren(prefix: String): List<Tree<PsiElement>> {
                        reading.countDown()
                        // A read that lasts until the write has run; the deadline only keeps a
                        // blocking read from hanging the test.
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                        while (!written.get() && System.nanoTime() < deadline) {
                            ProgressManager.checkCanceled()
                            Thread.sleep(5)
                        }
                        if (!written.get()) readEndedBeforeTheWrite.set(true)
                        return real.findChildren(prefix)
                    }
                }
            })
        }

        val load = ApplicationManager.getApplication()
            .executeOnPooledThread<Map<String, Map<String, String>>> { TranslationDataLoader.translationsOf(project, sources) }
        assertTrue(reading.await(30, TimeUnit.SECONDS), "the load must have started")
        ApplicationManager.getApplication().runWriteAction { written.set(true) }
        val loaded = load.get(30, TimeUnit.SECONDS)

        assertFalse(readEndedBeforeTheWrite.get(), "the write waited for the read to end")
        assertEquals(mapOf("common:menu.home" to mapOf("en" to "Home", "fr" to "Accueil")), loaded)
    }

    /** The files are read one by one: a write in between may invalidate what was found before it. */
    @Test
    fun aSourceInvalidatedSinceItWasFoundIsReadAgain() = myFixture.runWithConfig(Config()) {
        val file: PsiFile = addFileToProject("locales/en/common.json", """{"menu": "Menu"}""")
        val sources: List<LocalizationSource> = TranslationDataLoader.findSources(project)
        val documents = PsiDocumentManager.getInstance(project)
        WriteCommandAction.runWriteCommandAction(project) {
            val document = documents.getDocument(file)!!
            document.setText("""["replaced"]""")
            documents.commitDocument(document)
            document.setText("""{"title": "Title"}""")
            documents.commitDocument(document)
        }
        assertFalse(sources.single().tree!!.value().isValid, "the edit must invalidate the tree found before it")

        val loaded = TranslationDataLoader.translationsOf(project, sources)

        assertEquals(mapOf("common:title" to mapOf("en" to "Title")), loaded)
    }
}
