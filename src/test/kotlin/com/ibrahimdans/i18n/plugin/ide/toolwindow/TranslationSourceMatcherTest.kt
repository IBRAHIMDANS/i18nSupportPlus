package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Covers the rule that decides whether a VFS change is worth reloading the tool window for.
 *
 * The case that matters most is the negative one: a project writes files constantly, and a
 * reload re-reads the whole PSI tree of every translation file. A change outside the
 * translations must cost a set lookup and nothing else.
 */
class TranslationSourceMatcherTest : PlatformBaseTest() {

    private fun matcherSeededWith(vararg files: String): TranslationSourceMatcher {
        files.forEach { addFileToProject(it, """{"hello": "Bonjour"}""") }
        return TranslationSourceMatcher(project).apply { PlatformTestUtil.waitForPromise(rememberDisplayedSources()) }
    }

    @Test
    fun displayedTranslationFileIsPartOfTheSnapshot() {
        val file = addFileToProject("locales/fr/common.json", """{"hello": "Bonjour"}""").virtualFile
        val matcher = TranslationSourceMatcher(project)

        PlatformTestUtil.waitForPromise(matcher.rememberDisplayedSources())

        assertTrue(
            matcher.displayedSourcePaths().contains(file.path),
            "The scan feeding the tool window must feed the rule too"
        )
    }

    @Test
    fun editingDisplayedTranslationFileTriggersReload() {
        val matcher = matcherSeededWith("locales/fr/common.json")
        val file = myFixture.findFileInTempDir("locales/fr/common.json")

        assertTrue(matcher.matches(file, isContentChange = true))
    }

    @Test
    fun editingFileOutsideTranslationsTriggersNothing() {
        val matcher = matcherSeededWith("locales/fr/common.json")
        val source = addFileToProject("src/App.tsx", "export const App = () => null").virtualFile

        assertFalse(matcher.matches(source, isContentChange = true), "A source file is not a translation")
        assertFalse(matcher.matches(source, isContentChange = false), "…not even when created")
    }

    @Test
    fun editingUndisplayedJsonTriggersNothing() {
        val matcher = matcherSeededWith("locales/fr/common.json")
        // package.json is json, and is written on every dependency change.
        val other = addFileToProject("package.json", """{"name": "app"}""").virtualFile

        assertFalse(
            matcher.matches(other, isContentChange = true),
            "The plugin's own formats are used for everything else too"
        )
    }

    @Test
    fun creatingUndisplayedJsonTriggersReload() {
        val matcher = matcherSeededWith("locales/fr/common.json")
        val added = addFileToProject("locales/en/common.json", """{"hello": "Hello"}""").virtualFile

        assertFalse(matcher.displayedSourcePaths().contains(added.path), "Not in the snapshot yet")
        assertTrue(
            matcher.matches(added, isContentChange = false),
            "A structural change is the only way a new translation file gets in"
        )
    }

    /** The platform sends one event for a folder, none for the files in it. */
    @Test
    fun aFolderHoldingTranslationsTriggersReload() {
        val displayed = setOf("/app/locales/fr/common.json")
        val matcher = TranslationSourceMatcher(project)

        assertTrue(matcher.matchesFolder(listOf("/app/locales/fr"), displayed), "the folder of a displayed file, deleted")
        assertTrue(matcher.matchesFolder(listOf("/app/i18n", "/app/locales"), displayed), "a folder above it, renamed")
        assertTrue(matcher.matchesFolder(listOf("/app/locales/de"), displayed), "a locale appearing next to the others")
        assertFalse(matcher.matchesFolder(listOf("/app/dist"), displayed), "a build folder")
        assertFalse(matcher.matchesFolder(listOf("/app/locales/f"), displayed.map { it.replace("/fr/", "/x/y/fr/") }.toSet()), "a name is not a prefix")
    }

    @Test
    fun deletingTheFolderOfALocaleTriggersReload() {
        val matcher = matcherSeededWith("locales/fr/common.json", "locales/en/common.json")
        val events = mutableListOf<VFileEvent>()
        project.messageBus.connect(testRootDisposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(batch: MutableList<out VFileEvent>) { events += batch }
        })

        runWriteAction { myFixture.findFileInTempDir("locales/fr").delete(this) }

        assertTrue(matcher.matchesAny(events))
    }

    @Test
    fun emptyBatchTriggersNothing() {
        val matcher = matcherSeededWith("locales/fr/common.json")

        assertFalse(matcher.matchesAny(emptyList()))
    }
}
