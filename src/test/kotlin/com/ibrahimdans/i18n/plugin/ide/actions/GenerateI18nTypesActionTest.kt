package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.GenerateI18nTypesAction.Reading
import com.ibrahimdans.i18n.plugin.ide.actions.GenerateI18nTypesAction.Target
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch

/**
 * What *Generate i18next Types* reads before writing anything: the declaration of the reference
 * locale's keys, or the reason there is none — never a declaration without keys, which would turn
 * every `t('…')` of the module into a type error.
 */
class GenerateI18nTypesActionTest : PlatformBaseTest() {

    @AfterEach
    fun resetDialogs() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
    }

    private fun reading(target: Target = Target(null, "/project"), config: Config = Config()): Reading {
        var result: Reading? = null
        myFixture.runWithConfig(config) {
            read { result = GenerateI18nTypesAction.readReference(project, target) }
        }
        return result!!
    }

    @Test
    fun `the keys of the reference locale are declared`() {
        addFileToProject("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        addFileToProject("locales/fr/common.json", """{"actions": {"save": "Enregistrer", "extra": "x"}}""")

        val declaration = assertInstanceOf(Reading.Declaration::class.java, reading())
        assertTrue("save: string;" in declaration.text, declaration.text)
        assertTrue("extra" !in declaration.text, declaration.text)
        assertEquals(emptyList<String>(), declaration.unread)
    }

    @Test
    fun `no file of the reference locale, nothing to declare`() {
        addFileToProject("locales/fr/common.json", """{"actions": {"save": "Enregistrer"}}""")
        addFileToProject("locales/de/common.json", """{"actions": {"save": "Speichern"}}""")

        assertEquals(Reading.NoReference("en", listOf("de", "fr")), reading())
    }

    @Test
    fun `a misspelled reference locale of the module, nothing to declare`() {
        addFileToProject("apps/web/locales/en/common.json", """{"actions": {"save": "Save"}}""")
        val module = ModuleConfig(name = "web", rootDirectory = "apps/web", referenceLocale = "eng")

        assertEquals(
            Reading.NoReference("eng", listOf("en")),
            reading(Target(module, "/project/apps/web"), Config(modules = listOf(module)))
        )
    }

    @Test
    fun `a namespace in a format the generator does not read is named, the others declared`() {
        addFileToProject("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        addFileToProject("locales/en/errors.po", "msgid \"not_found\"\nmsgstr \"Not found\"\n")

        val declaration = assertInstanceOf(Reading.Declaration::class.java, reading())
        assertTrue("save: string;" in declaration.text, declaration.text)
        assertEquals(listOf("errors"), declaration.unread)
    }

    @Test
    fun `only files in a format the generator does not read, nothing to declare`() {
        addFileToProject("locales/en/errors.po", "msgid \"not_found\"\nmsgstr \"Not found\"\n")

        assertEquals(Reading.NoReference("en", listOf("en")), reading())
    }

    @Test
    fun `a language alone finds its regional variant`() {
        addFileToProject("locales/en-US/common.json", """{"actions": {"save": "Save"}}""")

        val declaration = assertInstanceOf(Reading.Declaration::class.java, reading())
        assertTrue("save: string;" in declaration.text, declaration.text)
    }

    @Test
    fun `a generation cancelled while it reads writes nothing and asks nothing`() {
        addFileToProject("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        val target = Target(null, project.basePath!!)
        val started = CountDownLatch(1)
        // A reading that ends only once cancelled, checking for it as the real one does between files.
        fun endless(
            @Suppress("UNUSED_PARAMETER") project: Project,
            @Suppress("UNUSED_PARAMETER") targets: List<Target>,
            @Suppress("UNUSED_PARAMETER") indicator: ProgressIndicator,
        ): Map<Target, GenerateI18nTypesAction.Plan> {
            started.countDown()
            while (true) {
                ProgressManager.checkCanceled()
                Thread.onSpinWait()
            }
        }
        TestDialogManager.setTestDialog { message -> throw AssertionError("Unexpected modal: $message") }

        val job = GenerateI18nTypesAction.run(project, listOf(target), ::endless)
        PlatformTestUtil.waitWithEventsDispatching("the reading never started", { started.count == 0L }, 30)
        job.cancel()
        PlatformTestUtil.waitWithEventsDispatching("the cancelled reading never ended", { job.isCompleted }, 30)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue(job.isCancelled, "the job ends cancelled")
        assertNull(LocalFileSystem.getInstance().findFileByPath(GenerateI18nTypesAction.targetFileOf(target)), "no declaration written")
        read {
            assertTrue(
                FilenameIndex.getVirtualFilesByName(GenerateI18nTypesAction.FILE_NAME, GlobalSearchScope.allScope(project)).isEmpty(),
                "no declaration in the project"
            )
        }
    }
}

/** The regeneration of an existing `i18next.d.ts` when the reference locale is saved. */
class I18nTypesRegenerationTest : PlatformBaseTest() {

    private val en = """{"actions": {"save": "Save"}}"""

    // The generated file lives on disk under the project's base path; the translations, in the fixture's memory VFS.
    private val target get() = Target(null, project.basePath!!)

    // The base path is shared by the tests of the class: a file left on disk would be the next test's.
    @AfterEach
    fun removeGenerated() {
        val file = LocalFileSystem.getInstance().findFileByPath(GenerateI18nTypesAction.targetFileOf(target)) ?: return
        WriteAction.runAndWait<Throwable> { file.delete(this) }
    }

    private fun outdated(): List<Pair<String, String>> {
        var result: List<Pair<String, String>> = emptyList()
        myFixture.runWithConfig(Config()) {
            read {
                result = GenerateI18nTypesAction.outdatedDeclarations(project, listOf(target), listOf("${project.basePath}/locales/en/common.json"))
            }
        }
        return result
    }

    private fun declaration(): String {
        var text = ""
        myFixture.runWithConfig(Config()) {
            read { text = (GenerateI18nTypesAction.readReference(project, target) as Reading.Declaration).text }
        }
        return text
    }

    private fun writeGenerated(text: String): String {
        val path = GenerateI18nTypesAction.targetFileOf(target)
        WriteAction.runAndWait<Throwable> {
            val directory = VfsUtil.createDirectoryIfMissing(path.substringBeforeLast('/'))!!
            VfsUtil.saveText(directory.findChild(GenerateI18nTypesAction.FILE_NAME) ?: directory.createChildData(this, GenerateI18nTypesAction.FILE_NAME), text)
        }
        return path
    }

    @Test
    fun `a key added to the reference locale is declared again`() {
        val file = addFileToProject("locales/en/common.json", en).virtualFile
        val path = writeGenerated(declaration())

        WriteCommandAction.runWriteCommandAction(project) {
            FileDocumentManager.getInstance().getDocument(file)!!.setText("""{"actions": {"save": "Save", "cancel": "Cancel"}}""")
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        val declarations = outdated()

        assertEquals(listOf(path), declarations.map { it.first })
        assertTrue("cancel: string;" in declarations.single().second)
        WriteAction.runAndWait<Throwable> { GenerateI18nTypesAction.writeDeclarations(declarations) }
        assertTrue("cancel: string;" in VfsUtilCore.loadText(LocalFileSystem.getInstance().refreshAndFindFileByPath(path)!!))
        assertTrue(outdated().isEmpty(), "once written, nothing left to write")
    }

    @Test
    fun `nothing is written when the declaration does not change`() {
        addFileToProject("locales/en/common.json", en)
        writeGenerated(declaration())

        assertTrue(outdated().isEmpty())
    }

    @Test
    fun `nothing is written without a generated file`() {
        addFileToProject("locales/en/common.json", en)

        assertTrue(outdated().isEmpty())
    }

    @Test
    fun `a hand-written declaration is left alone`() {
        addFileToProject("locales/en/common.json", en)
        writeGenerated("// mine\n")

        assertTrue(outdated().isEmpty())
    }

    @Test
    fun `the option is on by default`() {
        assertTrue(I18nTypesSettings.getInstance(project).autoRegenerate)
    }
}

/** Which saved, deleted or renamed files make [I18nTypesRegenerationListener] read the reference again. */
class I18nTypesRegenerationListenerTest : PlatformBaseTest() {

    private val en = """{"actions": {"save": "Save"}}"""
    private val target get() = Target(null, project.basePath!!)

    private fun relevant(changes: I18nTypesRegenerationListener.Companion.Changes): List<String> {
        var result: List<String> = emptyList()
        myFixture.runWithConfig(Config()) {
            read { result = I18nTypesRegenerationListener.relevantPaths(project, listOf(target), changes) }
        }
        return result
    }

    @Test
    fun `a saved package json is not a reason to read the reference`() {
        addFileToProject("locales/en/common.json", en)
        val packageJson = "${project.basePath}/package.json"

        assertTrue(relevant(I18nTypesRegenerationListener.Companion.Changes(listOf(packageJson), emptyList())).isEmpty())
    }

    @Test
    fun `a saved file of another locale is not a reason either`() {
        addFileToProject("locales/en/common.json", en)
        addFileToProject("locales/fr/common.json", en)

        val changes = I18nTypesRegenerationListener.Companion.Changes(listOf("${project.basePath}/locales/fr/common.json"), emptyList())
        assertTrue(relevant(changes).isEmpty())
    }

    @Test
    fun `a saved reference file is kept`() {
        // The fixture's files live in a memory VFS: its path, not the base path, is the file's.
        val path = addFileToProject("locales/en/common.json", en).virtualFile.path

        assertEquals(listOf(path), relevant(I18nTypesRegenerationListener.Companion.Changes(listOf(path), emptyList())))
    }

    @Test
    fun `a deleted or renamed file is kept, as it is no source any more`() {
        addFileToProject("locales/en/common.json", en)
        val old = "${project.basePath}/locales/en/old.json"

        assertEquals(listOf(old), relevant(I18nTypesRegenerationListener.Companion.Changes(emptyList(), listOf(old))))
    }

    @Test
    fun `a renamed reference file regenerates the declaration`() {
        val file = addFileToProject("locales/en/common.json", en).virtualFile
        // The memory VFS path differs from the base path the target's root is made of: the old one is built on it.
        val oldPath = "${project.basePath}/locales/en/common.json"
        val generated = GenerateI18nTypesAction.targetFileOf(target)
        var declarations: List<Pair<String, String>> = emptyList()
        myFixture.runWithConfig(Config()) {
            read {
                val text = (GenerateI18nTypesAction.readReference(project, target) as Reading.Declaration).text
                WriteAction.runAndWait<Throwable> {
                    val directory = VfsUtil.createDirectoryIfMissing(generated.substringBeforeLast('/'))!!
                    VfsUtil.saveText(directory.createChildData(this, GenerateI18nTypesAction.FILE_NAME), text)
                }
            }
        }
        try {
            WriteAction.runAndWait<Throwable> { file.rename(this, "shared.json") }
            val changes = I18nTypesRegenerationListener.Companion.Changes(listOf(file.path), listOf(oldPath))
            myFixture.runWithConfig(Config()) {
                read {
                    val paths = I18nTypesRegenerationListener.relevantPaths(project, listOf(target), changes)
                    declarations = GenerateI18nTypesAction.outdatedDeclarations(project, listOf(target), paths)
                }
            }
            assertEquals(listOf(generated), declarations.map { it.first })
        } finally {
            LocalFileSystem.getInstance().findFileByPath(generated)?.let { f -> WriteAction.runAndWait<Throwable> { f.delete(this) } }
        }
    }
}
