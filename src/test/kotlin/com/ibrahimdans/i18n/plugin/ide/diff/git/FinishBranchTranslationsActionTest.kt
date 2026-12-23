package com.ibrahimdans.i18n.plugin.ide.diff.git

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.diff.LaggingLocale
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChanges
import com.ibrahimdans.i18n.plugin.translate.Cancellation
import com.ibrahimdans.i18n.plugin.translate.Translation
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.translate.TranslationRequest
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** *Finish This Branch's Translations* ships in `gitConfig.xml`, loaded only with the Git plugin. */
class FinishBranchTranslationsActionTest : PlatformBaseTest() {

    private val action get() = ActionManager.getInstance().getAction("com.ibrahimdans.i18n.FinishBranchTranslations")

    private val engine = object : TranslationProvider {
        override fun translate(request: TranslationRequest, cancellation: Cancellation?): List<Translation> = emptyList()
    }

    private fun translated(found: TranslationChanges): List<TranslationChanges> {
        val received = mutableListOf<TranslationChanges>()
        val job = FinishBranchTranslationsAction.run(project, "main", engine, { _, _ -> found }) { _, changes, _ -> received += changes }
        PlatformTestUtil.waitWithEventsDispatching("the action never ended", { job.isCompleted }, 30)
        return received
    }

    @Test
    fun theActionIsRegisteredAndHiddenWithoutAGitRepository() {
        Assertions.assertTrue(action is FinishBranchTranslationsAction)
        val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
        action.update(event)
        Assertions.assertFalse(event.presentation.isEnabledAndVisible)
    }

    @Test
    fun whatLagsBehindIsTranslated() {
        val found = TranslationChanges(emptyList(), listOf(LaggingLocale("common", listOf("save"), "fr")), "en")
        Assertions.assertEquals(listOf(found), translated(found))
    }

    @Test
    fun nothingIsTranslatedWhenEveryLocaleFollowed() {
        Assertions.assertEquals(emptyList<TranslationChanges>(), translated(TranslationChanges(emptyList(), emptyList(), "en")))
    }

    /** The base went on after the branch left it: the comparison starts where they parted. */
    @Test
    fun theComparisonStartsWhereTheBranchLeftItsBase(@TempDir directory: Path) {
        git(directory, "init", "-q", "-b", "main")
        val start = commit(directory, "start")
        git(directory, "checkout", "-q", "-b", "feature")
        commit(directory, "on the branch")
        git(directory, "checkout", "-q", "main")
        commit(directory, "on main since")
        git(directory, "checkout", "-q", "feature")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory)!!

        Assertions.assertEquals(start, BranchTranslationChanges.startOf(project, root, "main"))
        Assertions.assertEquals("gone", BranchTranslationChanges.startOf(project, root, "gone"), "no common commit: the branch itself")
    }

    private fun commit(directory: Path, text: String): String {
        Files.writeString(directory.resolve("en.json"), text)
        git(directory, "add", ".")
        git(directory, "-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false", "commit", "-q", "-m", text)
        return git(directory, "rev-parse", "HEAD")
    }

    private fun git(directory: Path, vararg arguments: String): String {
        val process = ProcessBuilder("git", *arguments).directory(directory.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        check(process.waitFor() == 0) { output }
        return output
    }
}
