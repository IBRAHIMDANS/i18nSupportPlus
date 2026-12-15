package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.history.Freshness
import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.history.KeyFreshness
import com.ibrahimdans.i18n.plugin.ide.inspection.GitStaleTranslationInspection
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The inspection on freshness handed in by a fake [GitStaleTranslations]: no git runs. */
class GitStaleTranslationInspectionTest : PlatformBaseTest() {

    private val stale = KeyFreshness(Freshness.STALE, "0123456789abcdef", "Save", "Save and close", "Enregistrer")
    private val message = PluginBundle.message("inspection.stale.git.message", "en", "01234567", "Save", "Save and close")

    private fun serve(states: Map<List<String>, KeyFreshness>?) {
        val fake = object : GitStaleTranslations {
            override fun cachedFreshness(translation: VirtualFile, reference: VirtualFile) = states
            override fun freshness(translation: VirtualFile, reference: VirtualFile) = states.orEmpty()
        }
        project.replaceService(GitStaleTranslations::class.java, fake, testRootDisposable)
    }

    private fun warnings(path: String = "locales/fr/common.json"): List<String> {
        myFixture.enableInspections(GitStaleTranslationInspection())
        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir(path))
        return myFixture.doHighlighting().mapNotNull { it.description }.filter { it == message }
    }

    private fun files() {
        addFileToProject("locales/en/common.json", """{"save": "Save and close", "cancel": "Cancel"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer", "cancel": "Annuler"}""")
    }

    @Test
    fun aStaleTranslationIsReportedWithTheCommitAndBothSources() {
        files()
        serve(mapOf(listOf("save") to stale, listOf("cancel") to KeyFreshness(Freshness.UP_TO_DATE, value = "Annuler")))

        assertEquals(listOf(message), warnings())
    }

    @Test
    fun anUnknownOrUpToDateKeyIsNotReported() {
        files()
        serve(mapOf(listOf("save") to KeyFreshness(Freshness.UNKNOWN, value = "Enregistrer")))

        assertEquals(emptyList<String>(), warnings())
    }

    @Test
    fun aValueEditedSinceTheLastCommitIsNotReported() {
        files()
        serve(mapOf(listOf("save") to stale.copy(value = "Sauvegarder")))

        assertEquals(emptyList<String>(), warnings())
    }

    @Test
    fun nothingIsReportedWhileTheHistoryIsBeingRead() {
        files()
        serve(null)

        assertEquals(emptyList<String>(), warnings())
    }

    @Test
    fun theReferenceFileIsNeverReported() {
        files()
        serve(mapOf(listOf("save") to stale.copy(value = "Save and close")))

        assertEquals(emptyList<String>(), warnings("locales/en/common.json"))
    }

    @Test
    fun aModuleWithReviewsLeavesItToTheReviewInspection() {
        files()
        serve(mapOf(listOf("save") to stale))
        WriteCommandAction.runWriteCommandAction(project) { ReviewStore.getInstance(project).enable(ReviewLocation.rootOf(project, null)!!) }

        assertEquals(emptyList<String>(), warnings())
    }
}
