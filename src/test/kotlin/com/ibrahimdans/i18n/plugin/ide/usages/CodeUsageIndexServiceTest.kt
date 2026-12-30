package com.ibrahimdans.i18n.plugin.ide.usages

import com.ibrahimdans.i18n.ComponentSourceProvider
import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.Lang
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.extensions.lang.js.JsLang
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ProjectConfigFile
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PsiTestUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * How [CodeUsageIndexService] keeps the code it read: once for every question, then file by file as
 * the files change, and whole again when the settings do.
 */
class CodeUsageIndexServiceTest : PlatformBaseTest() {

    private val index by lazy { IdeKeyUsageIndex(project) }
    private val service get() = CodeUsageIndexService.getInstance(project)
    private val settings get() = Settings.getInstance(project)

    private fun menu(): PsiFile = myFixture.addFileToProject("src/Menu.tsx", "export const home = () => i18n.t('menu.home');")
    private fun profile(): PsiFile = myFixture.addFileToProject("src/Profile.tsx", "export const name = () => i18n.t('profile.name');")

    private fun count(key: String): Int = index.usageCounts(listOf(key)).getValue(key)

    /** How many code files [block] made the index read. */
    private fun readsDuring(block: () -> Unit): Long {
        val before = service.filesRead()
        block()
        return service.filesRead() - before
    }

    /** How many translation files [block] made the index read for their linking values. */
    private fun translationReadsDuring(block: () -> Unit): Long {
        val before = service.linkedFilesRead()
        block()
        return service.linkedFilesRead() - before
    }

    private fun translation(locale: String, content: String, name: String = "translation"): PsiFile =
        myFixture.addFileToProject("locales/$locale/$name.json", content)

    private fun write(file: PsiFile, text: String) = WriteCommandAction.runWriteCommandAction(project) {
        val document = myFixture.getDocument(file)
        document.setText(text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
    }

    @AfterEach
    fun deleteConfigFile() {
        val file = project.guessProjectDir()?.findChild(ProjectConfigFile.PATH) ?: return
        val documents = FileDocumentManager.getInstance()
        documents.getCachedDocument(file)?.let { ApplicationManager.getApplication().invokeAndWait { documents.reloadFromDisk(it) } }
        WriteAction.runAndWait<Exception> { file.delete(this) }
        settings.endTypingPause()
    }

    @Test
    fun `with no key separator a key counts the calls writing it or a longer key, not one merely starting with it`() {
        myFixture.addFileToProject(
            "src/Flat.tsx",
            "export const a = () => [i18n.t('menu.home'), i18n.t('menu.home.title'), i18n.t('menu.homepage'), i18n.t('menu.about'), i18n.t('menu.home')];",
        )
        myFixture.runWithConfig(settings.config().copy(keySeparator = "")) {
            Assertions.assertEquals(
                mapOf("menu.home" to 3, "menu.homepage" to 1, "menu.about" to 1, "menu" to 5, "menu.contact" to 0, "zzz" to 0),
                index.usageCounts(listOf("menu.home", "menu.homepage", "menu.about", "menu", "menu.contact", "zzz")),
            )
        }
    }

    @Test
    fun `the code is read once for many questions`() {
        menu()
        profile()

        val first = readsDuring { Assertions.assertEquals(1, count("menu.home")) }
        val next = readsDuring {
            repeat(5) {
                Assertions.assertEquals(mapOf("menu.home" to 1, "profile.name" to 1), index.usageCounts(listOf("menu.home", "profile.name")))
                index.dynamicallyReached(listOf("menu.home", "profile.name"))
            }
        }

        Assertions.assertTrue(first >= 2, "both files read at the first question, read $first")
        Assertions.assertEquals(0, next)
    }

    @Test
    fun `what one key's question reads of the project serves the next ones, until something changes`() {
        val menu = menu()
        profile()
        Assertions.assertEquals(1, count("menu.home"))
        val service = CodeUsageIndexService.getInstance(project)
        val before = service.askedRead()

        repeat(5) { Assertions.assertEquals(1, count("profile.name")) }
        Assertions.assertEquals(before, service.askedRead())

        write(menu, "export const none = 1;")
        Assertions.assertEquals(0, count("menu.home"))
        Assertions.assertTrue(service.askedRead() > before)
    }

    @Test
    fun `an edited file is read again, and only it`() {
        val menu = menu()
        profile()
        count("menu.home")

        val reads = readsDuring {
            WriteCommandAction.runWriteCommandAction(project) {
                val document = myFixture.getDocument(menu)
                document.insertString(document.textLength, "\nexport const back = () => i18n.t('menu.home');")
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            Assertions.assertEquals(2, count("menu.home"))
        }

        Assertions.assertEquals(1, reads)
        Assertions.assertEquals(1, count("profile.name"))
    }

    @Test
    fun `a file reading a constant of an edited one is read again with it`() {
        val keys = myFixture.addFileToProject("src/keys.ts", "export const KEYS = { nav: 'nav' } as const;")
        myFixture.addFileToProject("src/Nav.ts", "import { KEYS } from './keys';\nexport const m = () => i18n.t(KEYS.nav, { returnObjects: true });")
        profile()
        val asked = listOf("nav.help", "menu.home")
        Assertions.assertEquals(setOf("nav.help"), index.dynamicallyReached(asked))

        fun write(text: String) = WriteCommandAction.runWriteCommandAction(project) {
            val document = myFixture.getDocument(keys)
            document.setText(text)
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }

        val reads = readsDuring {
            write("export const KEYS = { nav: 'menu' } as const;")
            Assertions.assertEquals(setOf("menu.home"), index.dynamicallyReached(asked))
        }
        Assertions.assertEquals(2, reads)

        // Broken while it is typed, then whole again.
        write("export const KEYS = { nav: } as const;")
        index.dynamicallyReached(asked)
        write("export const KEYS = { nav: 'nav' } as const;")
        Assertions.assertEquals(setOf("nav.help"), index.dynamicallyReached(asked))
    }

    @Test
    fun `a file matching its document is not desynced`() {
        val menu = menu()
        myFixture.getDocument(menu)

        Assertions.assertFalse(CodeUsageIndexService.isDesynced(menu))
    }

    @Test
    fun `a file edited but not committed yet is not desynced, and is read once committed`() {
        val menu = menu()
        count("menu.home")
        WriteCommandAction.runWriteCommandAction(project) {
            val document = myFixture.getDocument(menu)
            document.insertString(document.textLength, "\nexport const back = () => i18n.t('menu.home');")
            Assertions.assertFalse(CodeUsageIndexService.isDesynced(menu))
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }

        Assertions.assertEquals(2, count("menu.home"))
    }

    @Test
    fun `a deleted file leaves the index`() {
        val menu = menu()
        profile()
        Assertions.assertEquals(1, count("menu.home"))

        WriteCommandAction.runWriteCommandAction(project) { menu.virtualFile.delete(this) }

        Assertions.assertEquals(0, count("menu.home"))
        Assertions.assertEquals(1, count("profile.name"))
    }

    /** A `git checkout` deletes a file and writes another at its path: the new one's usages count, the old one's do not. */
    @Test
    fun `a file created again at the path of an edited and deleted one is read`() {
        val menu = menu()
        Assertions.assertEquals(1, count("menu.home"))
        // Edited, then deleted before the next question: it is still waiting to be read again.
        WriteCommandAction.runWriteCommandAction(project) {
            val document = myFixture.getDocument(menu)
            document.insertString(document.textLength, "\nexport const back = () => i18n.t('menu.home');")
            PsiDocumentManager.getInstance(project).commitDocument(document)
            menu.virtualFile.delete(this)
        }

        myFixture.addFileToProject("src/Menu.tsx", "export const about = () => i18n.t('menu.about');")

        Assertions.assertEquals(0, count("menu.home"))
        Assertions.assertEquals(1, count("menu.about"))
    }

    @Test
    fun `a moved file is found at its new place`() {
        val menu = menu()
        Assertions.assertEquals(1, count("menu.home"))
        val target = myFixture.tempDirFixture.findOrCreateDir("src/moved")

        WriteCommandAction.runWriteCommandAction(project) { menu.virtualFile.move(this, target) }

        val usage = index.usages("menu.home").single()
        Assertions.assertTrue(usage.path.endsWith("src/moved/Menu.tsx"), usage.path)
    }

    /** The places the index keeps are found again as the elements the code holds there. */
    @Test
    fun `a usage is found again as its literal`() {
        menu()

        val found = index.readUsages("menu.home") { it.text }

        Assertions.assertEquals(listOf("'menu.home'"), found)
    }

    @Test
    fun `a change of settings reads the code again`() {
        menu()
        profile()
        count("menu.home")

        val reads = readsDuring {
            myFixture.runWithConfig(Config(defaultNs = "common")) { Assertions.assertEquals(1, count("menu.home")) }
        }

        Assertions.assertTrue(reads >= 2, "every file read again, read $reads")
    }

    /** The files read are those a [Lang] says it reads: a language the plugin learns has its files read, with no list to edit. */
    @Test
    fun `the files read are those a language declares`() {
        menu()
        myFixture.addFileToProject("src/notes.txt", "i18n.t('menu.home')")

        Assertions.assertEquals(1, readsDuring { count("menu.home") }, "a text file is read by no language")

        val readsText = object : Lang by JsLang() {
            override fun indexes(type: FileType): Boolean = type == PlainTextFileType.INSTANCE
        }
        Extensions.LANG.point.registerExtension(readsText, testRootDisposable)
        service.forget()

        Assertions.assertEquals(2, readsDuring { count("menu.home") }, "the text file read once a language declares it")
    }

    /** One literal nothing expected stopped the usages of the whole project, at each question (#1176). */
    @Test
    fun `an element whose reading fails leaves the others of its file and of the project counted`() {
        profile()
        myFixture.addFileToProject("src/Broken.tsx", "export const a = () => [i18n.t('broken'), i18n.t('menu.home')];")
        val failing = object : Lang by JsLang() {
            override fun pathKeyOf(element: PsiElement): String? =
                if (element.text == "'broken'") throw IllegalStateException("cannot read") else null
        }
        Extensions.LANG.point.registerExtension(failing, testRootDisposable)
        service.forget()

        val logged = LoggedErrorProcessor.executeAndReturnLoggedError { Assertions.assertEquals(1, count("menu.home")) }

        Assertions.assertEquals("cannot read", logged.message)
        Assertions.assertEquals(0, readsDuring { Assertions.assertEquals(1, count("profile.name")) }, "the file is not read again")
    }

    /** The same of a translation value linking to a key: its error left through every question too. */
    @Test
    fun `a linking value whose reading fails leaves the other links and the code counted`() {
        menu()
        translation("en", """{"save": "Save", "broken": "Unreadable @:save", "button": "@:save"}""")
        val failing = object : ComponentSourceProvider {
            override fun sourcesFor(caller: PsiElement): List<LocalizationSource> =
                if (caller.text.contains("Unreadable")) throw IllegalStateException("cannot read") else emptyList()
        }
        Extensions.COMPONENT_SOURCES.point.registerExtension(failing, testRootDisposable)
        service.forget()

        val logged = LoggedErrorProcessor.executeAndReturnLoggedError { Assertions.assertEquals(1, count("save")) }

        Assertions.assertEquals("cannot read", logged.message)
        val reads = translationReadsDuring { Assertions.assertEquals(1, count("menu.home")) }
        Assertions.assertEquals(0, reads, "the file is not read again")
    }

    /**
     * `i18n-check.json` open in the editor is read unsaved once the typing in it pauses ([Settings]).
     * A keystroke that leaves the settings as they were costs the index nothing.
     */
    @Test
    fun `a keystroke in the open config file that leaves the settings as they were reads no code`() {
        menu()
        profile()
        val document = openConfigFile()
        count("menu.home")

        val reads = readsDuring {
            edit(document, "{", "{ ")
            settings.endTypingPause()
            Assertions.assertEquals(1, count("menu.home"))
        }

        Assertions.assertEquals(0, reads)
    }

    /**
     * Typing `node_modules` into `excludedDirectories` is twelve keystrokes, each changing the settings: the
     * index reads the project once, after the pause in the typing, not once per keystroke as #926 measured.
     */
    @Test
    fun `a burst of keystrokes in the open config file reads the code once, after the pause`() {
        menu()
        profile()
        val document = openConfigFile()
        count("menu.home")

        val whileTyping = readsDuring {
            var typed = "x"
            for (letter in "node_modules") {
                edit(document, "\"$typed\"", "\"$typed$letter\"")
                typed += letter
                Assertions.assertEquals(1, count("menu.home"))
            }
        }
        val afterPause = readsDuring {
            settings.endTypingPause()
            Assertions.assertEquals(1, count("menu.home"))
        }

        Assertions.assertEquals(0, whileTyping, "nothing read while the typing goes on")
        Assertions.assertEquals(2, afterPause, "every file read once after the pause")
    }

    /** A keystroke that changes a setting the index reads with — a separator — reads the code again, all of it, after the pause. */
    @Test
    fun `a keystroke in the open config file that changes a separator reads the code again`() {
        menu()
        profile()
        val document = openConfigFile()
        count("menu.home")

        val whileTyping = readsDuring {
            edit(document, "\"keySeparator\": \".\"", "\"keySeparator\": \"/\"")
            count("menu.home")
        }
        val afterPause = readsDuring {
            settings.endTypingPause()
            count("menu.home")
        }

        Assertions.assertEquals(0, whileTyping, "nothing read before the pause")
        Assertions.assertTrue(afterPause >= 2, "every file read again, read $afterPause")
    }

    @Test
    fun `a keystroke in a translation file reads only that one`() {
        val en = translation("en", """{"save": "Save"}""")
        translation("fr", """{"save": "Enregistrer"}""")
        translation("de", """{"save": "Speichern"}""")
        count("save")

        val reads = translationReadsDuring {
            write(en, """{"save": "Saved"}""")
            count("save")
        }

        Assertions.assertEquals(1, reads)
    }

    /** A link is resolved against every translation file: the files writing one are read again with the edited one. */
    @Test
    fun `a keystroke in a translation file reads it and the linking ones, not the others`() {
        val en = translation("en", """{"save": "Save"}""")
        translation("fr", """{"save": "Enregistrer", "button": "@:save"}""")
        translation("de", """{"save": "Speichern"}""")
        count("save")

        val reads = translationReadsDuring {
            write(en, """{"save": "Saved"}""")
            Assertions.assertEquals(1, count("save"))
        }

        Assertions.assertEquals(2, reads)
    }

    @Test
    fun `an image created reads the linking files only`() {
        translation("en", """{"save": "Save", "button": "@:save"}""")
        translation("fr", """{"save": "Enregistrer"}""")
        count("save")

        val reads = translationReadsDuring {
            myFixture.addFileToProject("src/assets/logo.png", "png")
            Assertions.assertEquals(1, count("save"))
        }

        Assertions.assertEquals(1, reads)
    }

    @Test
    fun `a link written, then removed, is counted then not`() {
        val en = translation("en", """{"save": "Save", "button": "Click"}""")
        Assertions.assertEquals(0, count("save"))

        write(en, """{"save": "Save", "button": "@:save"}""")
        Assertions.assertEquals(1, count("save"))

        write(en, """{"save": "Save", "button": "Click"}""")
        Assertions.assertEquals(0, count("save"))
    }

    /** The link stays as it was: the key it names appears in another file. */
    @Test
    fun `a key declared after a link to it counts the link`() {
        translation("en", """{"button": "@:save"}""")
        val fr = translation("fr", """{"other": "Autre"}""")
        Assertions.assertEquals(0, count("save"))

        write(fr, """{"save": "Enregistrer"}""")

        Assertions.assertEquals(1, count("save"))
    }

    @Test
    fun `a link changed on disk, with no document open, is counted`() {
        val en = translation("en", """{"save": "Save", "button": "Click"}""").virtualFile
        Assertions.assertEquals(0, count("save"))

        WriteAction.runAndWait<Exception> { VfsUtil.saveText(en, """{"save": "Save", "button": "@:save"}""") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        Assertions.assertEquals(1, count("save"))
    }

    @Test
    fun `a linking file created, renamed, moved then deleted is followed`() {
        translation("en", """{"save": "Save"}""")
        Assertions.assertEquals(0, count("save"))

        val file = translation("fr", """{"button": "@:save"}""").virtualFile
        fun paths() = index.usages("save").map { it.path }
        Assertions.assertEquals(listOf(file.path), paths())

        WriteCommandAction.runWriteCommandAction(project) { file.rename(this, "menu.json") }
        Assertions.assertEquals(listOf(file.path), paths())

        val target = myFixture.tempDirFixture.findOrCreateDir("locales/es")
        WriteCommandAction.runWriteCommandAction(project) { file.move(this, target) }
        Assertions.assertEquals(listOf(file.path), paths())

        WriteCommandAction.runWriteCommandAction(project) { file.delete(this) }
        Assertions.assertEquals(emptyList<String>(), paths())
    }

    @Test
    fun `a linking file renamed to another type leaves the index`() {
        translation("en", """{"save": "Save"}""")
        val file = translation("fr", """{"button": "@:save"}""").virtualFile
        Assertions.assertEquals(1, count("save"))

        WriteCommandAction.runWriteCommandAction(project) { file.rename(this, "translation.png") }

        Assertions.assertEquals(0, count("save"))
    }

    @Test
    fun `a folder of linking files renamed then deleted is followed`() {
        translation("en", """{"save": "Save"}""")
        val file = translation("fr", """{"button": "@:save"}""").virtualFile
        val folder = file.parent
        Assertions.assertEquals(1, count("save"))

        WriteCommandAction.runWriteCommandAction(project) { folder.rename(this, "it") }
        Assertions.assertEquals(listOf(file.path), index.usages("save").map { it.path })

        WriteCommandAction.runWriteCommandAction(project) { folder.delete(this) }
        Assertions.assertEquals(0, count("save"))
    }

    @Test
    fun `a linking file in a folder excluded since is not counted, and is once included again`() {
        translation("en", """{"save": "Save"}""")
        val folder = translation("fr", """{"button": "@:save"}""").virtualFile.parent
        Assertions.assertEquals(1, count("save"))

        PsiTestUtil.addExcludedRoot(myFixture.module, folder)
        try {
            Assertions.assertEquals(0, count("save"))
        } finally {
            PsiTestUtil.removeExcludedRoot(myFixture.module, folder)
        }

        Assertions.assertEquals(1, count("save"))
    }

    @Test
    fun `a file whose reading is interrupted is read by the next question`() {
        translation("en", """{"save": "Save"}""")
        val fr = translation("fr", """{"button": "Click"}""")
        val de = translation("de", """{"button": "Klick"}""")
        Assertions.assertEquals(0, count("save"))
        write(fr, """{"button": "@:save"}""")
        write(de, """{"button": "@:save"}""")

        service.onLinkedRead = { throw ProcessCanceledException() }
        try {
            Assertions.assertThrows(ProcessCanceledException::class.java) { count("save") }
        } finally {
            service.onLinkedRead = null
        }

        Assertions.assertEquals(2, count("save"))
    }

    private fun openConfigFile(): Document {
        val file = addFileToProject(ProjectConfigFile.PATH, """{ "excludedDirectories": "x", "keySeparator": "." }""").virtualFile
        myFixture.openFileInEditor(file)
        return FileDocumentManager.getInstance().getDocument(file)!!
    }

    /** Replaces [from] by [to] in [document] without saving it, as typing does. */
    private fun edit(document: Document, from: String, to: String) {
        WriteCommandAction.runWriteCommandAction(project) {
            val at = document.text.indexOf(from)
            check(at >= 0) { "$from not in ${document.text}" }
            document.replaceString(at, at + from.length, to)
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
        Assertions.assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document))
    }
}
