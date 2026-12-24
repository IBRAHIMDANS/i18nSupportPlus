package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Before a tool answers, the folders of the translation files are refreshed with their content, and the folder
 * above them alone: enough to see a value or a locale an agent wrote outside the IDE, without walking the project.
 *
 * Assertions are qualified: `BasePlatformTestCase` inherits JUnit 3's reversed `assertEquals(message, …)`.
 */
class TranslationFilesRefreshTest : PlatformBaseTest() {

    /** A content root on the real disk: a file of the fixture's in-memory one cannot be written outside the IDE. */
    @TempDir
    lateinit var outside: Path

    @Test
    fun `a key whose call was written outside the IDE is not deleted as unused`() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        val source = Files.writeString(outside.resolve("App.js"), "export const a = (t) => 1;")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outside)!!
        PsiTestUtil.addContentRoot(myFixture.module, root)
        try {
            val unused = { offEdt { KeyMaintenanceTools(project).planDelete(null, listOf("common:title")).keys } }
            // As a first tool call: the index then holds the code as it was.
            Assertions.assertEquals(listOf("common:title"), unused())

            Files.writeString(source, "export const a = (t) => t('common:title');")
            val refreshed = ApplicationManager.getApplication().executeOnPooledThread<Unit> {
                runBlocking { TranslationFilesRefresh.refreshCode(project) }
            }
            PlatformTestUtil.waitWithEventsDispatching("the refresh never ended", { refreshed.isDone }, 30)
            refreshed.get()

            Assertions.assertEquals(emptyList<String>(), unused())
        } finally {
            PsiTestUtil.removeContentEntry(myFixture.module, root)
        }
    }

    private fun paths(files: List<VirtualFile>) =
        files.map { it.path.substringAfter("/src/") }.sorted()

    @Test
    fun `one folder per locale is refreshed with its content, the folder above them alone`() {
        val en = myFixture.addFileToProject("locales/en/common.json", "{}").virtualFile
        val enAuth = myFixture.addFileToProject("locales/en/auth.json", "{}").virtualFile
        val fr = myFixture.addFileToProject("locales/fr/common.json", "{}").virtualFile

        val (folders, parents) = TranslationFilesRefresh.foldersOf(listOf(en, enAuth, fr))

        Assertions.assertEquals(listOf("locales/en", "locales/fr"), paths(folders))
        Assertions.assertEquals(listOf("locales"), paths(parents))
    }

    @Test
    fun `a folder that holds files is never refreshed alone as well`() {
        val en = myFixture.addFileToProject("locales/en.json", "{}").virtualFile
        val de = myFixture.addFileToProject("locales/de/common.json", "{}").virtualFile

        val (folders, parents) = TranslationFilesRefresh.foldersOf(listOf(en, de))

        Assertions.assertEquals(listOf("locales", "locales/de"), paths(folders))
        Assertions.assertFalse(parents.any { it.path.endsWith("/locales") }, "locales is already refreshed with its content")
    }

    @Test
    fun `no translation file, nothing to refresh`() {
        val (folders, parents) = TranslationFilesRefresh.foldersOf(emptyList())

        Assertions.assertTrue(folders.isEmpty() && parents.isEmpty())
    }
}
