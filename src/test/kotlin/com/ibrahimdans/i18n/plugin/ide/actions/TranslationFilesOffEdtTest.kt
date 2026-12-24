package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.TranslationSource
import com.ibrahimdans.i18n.Workspace
import com.ibrahimdans.i18n.extensions.technology.SimpleTechnology
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.translate.Cancellation
import com.ibrahimdans.i18n.plugin.translate.Proofreader
import com.ibrahimdans.i18n.plugin.translate.Translation
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.translate.TranslationRequest
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TestActionEvent
import io.mockk.mockk
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What opens a dialog on the project's translation files finds them off the EDT: parsing them all held the IDE
 * for seconds in a large project. A technology tells the thread each search runs on.
 */
class TranslationFilesOffEdtTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    /** How many files were created to empty the cache: each needs a name of its own. */
    private var colds = 0

    /** Whether each search of the translation files [open] made ran on the EDT; progresses run off it, as in the IDE. */
    private fun searchesDuring(open: () -> Unit): List<Boolean> {
        val onEdt = ConcurrentLinkedQueue<Boolean>()
        val technology = object : SimpleTechnology() {
            override fun translationFunctionNames(): List<String> = emptyList()
            override fun findSourcesByConfiguration(workspace: Workspace): List<TranslationSource<Nothing, Nothing>> {
                onEdt += ApplicationManager.getApplication().isDispatchThread
                return emptyList()
            }
        }
        val registered = Disposer.newDisposable()
        val before = System.setProperty(ASYNC_PROGRESS, "true")
        try {
            Extensions.TECHNOLOGY.point.registerExtension(technology, registered)
            // Any change of a file makes the next question search again.
            addFileToProject("src/cold${colds++}.ts", "export const cold = 1;")
            open()
        } finally {
            if (before == null) System.clearProperty(ASYNC_PROGRESS) else System.setProperty(ASYNC_PROGRESS, before)
            Disposer.dispose(registered)
        }
        return onEdt.toList()
    }

    private fun assertOffEdt(open: () -> Unit) {
        val searches = searchesDuring(open)
        Assertions.assertTrue(searches.isNotEmpty(), "nothing was searched: the test proves nothing")
        Assertions.assertFalse(true in searches, "searched on the EDT: $searches")
    }

    private fun perform(action: AnAction) =
        action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)))

    private fun <T> withEngine(run: () -> T): T {
        val previous = FillMissingTranslationsAction.machineTranslator
        FillMissingTranslationsAction.machineTranslator = {
            object : TranslationProvider {
                override fun translate(request: TranslationRequest, cancellation: Cancellation?): List<Translation> = emptyList()
            }
        }
        try {
            return run()
        } finally {
            FillMissingTranslationsAction.machineTranslator = previous
        }
    }

    // One locale only: each action ends on "no other locale", before its dialog.

    @Test
    fun `Fill Missing Translations`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        withEngine { assertOffEdt { perform(FillMissingTranslationsAction()) } }
    }

    @Test
    fun `Retranslate Stale Translations`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject(".i18n-reviews/fr.json", "")
        withEngine { assertOffEdt { perform(RetranslateStaleAction()) } }
    }

    @Test
    fun `Proofread Translations`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject(".i18n-reviews/fr.json", "")
        val previous = ProofreadTranslationsAction.proofreader
        ProofreadTranslationsAction.proofreader = { mockk<Proofreader>() }
        try {
            assertOffEdt { perform(ProofreadTranslationsAction()) }
            assertOffEdt { ProofreadTranslationsAction.proofread(project, null, mapOf("en" to null)) }
        } finally {
            ProofreadTranslationsAction.proofreader = previous
        }
    }

    @Test
    fun `the dialog of a key, opened to create one or to edit it`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        for ((key, mode) in listOf("common:" to Mode.CREATE, "common:save" to Mode.EDIT)) {
            assertOffEdt {
                Disposer.dispose(TranslationDialog(project, KeysSynchronizer().buildFullKey(key, config), mode).disposable)
            }
        }
    }

    private companion object {
        /** Read by the platform: a headless IDE runs a synchronous progress on the calling thread without it. */
        const val ASYNC_PROGRESS = "intellij.progress.task.ignoreHeadless"
    }
}
