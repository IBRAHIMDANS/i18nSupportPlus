package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ApplicationManager
import java.util.concurrent.TimeUnit
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ContentRevision
import com.intellij.openapi.vcs.changes.CurrentContentRevision
import com.intellij.openapi.vcs.history.VcsRevisionNumber
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The working copy's side of the diff: a file's text before the change against the file as it is. */
class LocalTranslationChangesTest : PlatformBaseTest() {

    private fun versions(path: String, before: String?): FileVersions? = ReadAction.compute<FileVersions?, RuntimeException> {
        LocalTranslationChanges.versionsOf(PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path))!!, before)
    }

    @Test
    fun aChangedTranslationFileIsComparedWithItsPreviousText() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home page", "new": "New"}}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}}""")
        val en = versions("locales/en/common.json", """{"menu": {"home": "Home"}}""")!!
        assertEquals("common", en.namespace)
        assertEquals("en", en.locale)

        val found = ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.compare(project, listOf(en)) }
        assertEquals(listOf(listOf("menu", "home"), listOf("menu", "new")), found.changes.map { it.path })
        assertEquals(setOf("fr"), found.lagging.map { it.locale }.toSet())
    }

    /**
     * The path of [file] that finds it again: a plain [FilePath] looks it up in the local file
     * system, where the test fixture's in-memory files are not.
     */
    private fun pathOf(file: VirtualFile): FilePath = object : FilePath by VcsUtil.getFilePath(file) {
        override fun getVirtualFile() = file
    }

    /** The names of the files whose base content was read, in order. */
    private val read = mutableListOf<String>()

    /** A file's content at the base of a comparison. */
    private fun baseRevision(text: String, path: FilePath) = object : ContentRevision {
        override fun getContent(): String {
            read += path.name
            return text
        }
        override fun getFile() = path
        override fun getRevisionNumber(): VcsRevisionNumber = VcsRevisionNumber.NULL
    }

    /** Any source of changes will do — a comparison with a branch hands over the same [Change]s. */
    @Test
    fun changesFromAnySourceAreCollected() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home page"}}""")
        val readme = addFileToProject("README.md", "new")
        val changes = listOf(
            Change(baseRevision("""{"menu": {"home": "Home"}}""", pathOf(en.virtualFile)), CurrentContentRevision(pathOf(en.virtualFile))),
            Change(baseRevision("old", pathOf(readme.virtualFile)), CurrentContentRevision(pathOf(readme.virtualFile))),
        )

        val found = ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.collect(project, changes) }

        assertEquals(listOf(TranslationChange.Kind.MODIFIED), found.changes.map { it.kind })
        assertEquals(listOf("menu", "home"), found.changes.single().path)
    }

    /** A large diff is mostly code: its before-content, which a VCS may fetch, is never read. */
    @Test
    fun onlyTheBaseOfTranslationFilesIsRead() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home page"}}""")
        val code = addFileToProject("src/App.tsx", "export const App = () => null")
        val changes = listOf(
            Change(baseRevision("export const App = 1", pathOf(code.virtualFile)), CurrentContentRevision(pathOf(code.virtualFile))),
            Change(baseRevision("""{"menu": {"home": "Home"}}""", pathOf(en.virtualFile)), CurrentContentRevision(pathOf(en.virtualFile))),
        )

        val found = ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.collect(project, changes) }

        assertEquals(listOf("common.json"), read)
        assertEquals(listOf(listOf("menu", "home")), found.changes.map { it.path })
    }

    /** `git show` under a read action holds back typing: the text is read outside, and only once. */
    @Test
    fun theTextBeforeIsReadOutsideAnyReadAction() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = pathOf(addFileToProject("locales/en/common.json", """{"menu": {"home": "Home page"}}""").virtualFile)
        val code = pathOf(addFileToProject("src/App.tsx", "export const App = () => null").virtualFile)
        val underReadAction = mutableListOf<Boolean>()
        fun revision(path: FilePath, text: String) = object : ContentRevision {
            override fun getContent(): String = text.also { underReadAction += ApplicationManager.getApplication().isReadAccessAllowed }
            override fun getFile() = path
            override fun getRevisionNumber(): VcsRevisionNumber = VcsRevisionNumber.NULL
        }
        val changes = listOf(
            Change(revision(en, """{"menu": {"home": "Home"}}"""), CurrentContentRevision(en)),
            Change(revision(code, "old"), CurrentContentRevision(code)),
        )

        val found = ApplicationManager.getApplication().executeOnPooledThread<TranslationChanges> {
            val loaded = LocalTranslationChanges.withTextsBefore(project, changes)
            ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.collect(project, loaded) }
        }.get(20, TimeUnit.SECONDS)

        assertEquals(listOf(false), underReadAction)
        assertEquals(listOf(listOf("menu", "home")), found.changes.map { it.path })
    }

    @Test
    fun anAddedFileHasNoPreviousKeys() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        assertEquals(emptyMap<List<String>, String>(), versions("locales/en/common.json", null)!!.before)
    }

    @Test
    fun aFileThatIsNotATranslationIsLeftOut() {
        addFileToProject("package.json", """{"name": "app"}""")
        assertNull(versions("package.json", """{"name": "old"}"""))
    }
}
