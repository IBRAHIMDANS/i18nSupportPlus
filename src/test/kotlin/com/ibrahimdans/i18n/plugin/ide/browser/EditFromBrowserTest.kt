package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonParser
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.browser.BrowserKeyEditor.Answer
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class EditFromBrowserTest : PlatformBaseTest() {

    @TempDir
    lateinit var home: Path

    private val preference get() = BrowserLinkPreference(project)

    private fun turnOn(editing: Boolean = true): String {
        preference.enabled = true
        preference.editing = editing
        BrowserLink.getInstance(project).refreshForTest(BrowserLinkFile(home), 63342)
        return JsonParser.parseString(Files.readString(BrowserLinkFile(home).of(project.basePath!!))).asJsonObject["token"].asString
    }

    @AfterEach
    fun turnOff() {
        preference.enabled = false
        preference.editing = false
        BrowserLink.getInstance(project).refreshForTest(BrowserLinkFile(home), 63342)
    }

    /** As the handler calls it: off the EDT, which the write waits for. */
    private fun write(token: String, key: String, locale: String?, value: String, expected: String?): Answer {
        val answer = ApplicationManager.getApplication().executeOnPooledThread<Answer> {
            BrowserKeyEditor.write(OpenKeyRequest(token, key, "common", locale, edit = ValueEdit(value, expected)))
        }
        PlatformTestUtil.waitWithEventsDispatching("the write never ended", { answer.isDone }, 30)
        return answer.get()
    }

    private fun onDisk(file: PsiFile) = String(file.virtualFile.contentsToByteArray())

    private val config = Config(defaultNs = "common")

    @Test
    fun `nothing is read nor written without the token, or while only opening is allowed`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val token = turnOn(editing = false)
        Assertions.assertEquals(Answer.Refused, BrowserKeyEditor.read(null))
        Assertions.assertEquals(Answer.NotAllowed, BrowserKeyEditor.read(OpenKeyRequest(token, "save", "common")))
        Assertions.assertEquals(Answer.NotAllowed, write(token, "save", "en", "Changed", "Save"))
        turnOn()
        Assertions.assertEquals(Answer.Refused, write("wrong", "save", "en", "Changed", "Save"))
        Assertions.assertTrue("Changed" !in onDisk(en))
    }

    @Test
    fun `every locale is read, the ones lacking the key too`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        addFileToProject("locales/fr/common.json", """{"other": "Autre"}""")
        val token = turnOn()
        Assertions.assertEquals(
            Answer.Values(mapOf("en" to "Save", "fr" to null), "en"),
            BrowserKeyEditor.read(OpenKeyRequest(token, "save", "common"))
        )
        Assertions.assertEquals(Answer.NotFound, BrowserKeyEditor.read(OpenKeyRequest(token, "absent", "common")))
        val json = OpenKeyRequestHandler.answerTo(OpenKeyRequestHandler.VALUES_PATH, OpenKeyRequest(token, "save", "common")).json
        Assertions.assertEquals("""{"result":"values","reference":"en","values":[{"locale":"en","value":"Save"},{"locale":"fr","value":null}]}""", json.toString())
    }

    @Test
    fun `a value is replaced or added, saved, and undone in the IDE`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save", "exit": "Exit"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Sauver"}""")
        val token = turnOn()
        Assertions.assertEquals(Answer.Written, write(token, "save", "fr", "Enregistrer", "Sauver"))
        Assertions.assertEquals(Answer.Written, write(token, "exit", "fr", "Quitter", null))
        Assertions.assertTrue("\"Enregistrer\"" in onDisk(fr) && "\"Quitter\"" in onDisk(fr), onDisk(fr))
        Assertions.assertTrue(UndoManager.getInstance(project).isUndoAvailable(null))
    }

    @Test
    fun `a value changed since the page read it is left as it is`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val fr = addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        val token = turnOn()
        Assertions.assertEquals(Answer.Changed, write(token, "save", "fr", "Stocker", "Sauver"))
        Assertions.assertEquals(Answer.Changed, write(token, "save", "fr", "Stocker", null))
        Assertions.assertTrue("Enregistrer" in onDisk(fr))
    }

    @Test
    fun `a key or a locale the project does not have is never created`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val token = turnOn()
        Assertions.assertEquals(Answer.NotFound, write(token, "absent", "en", "x", null))
        Assertions.assertEquals(Answer.NotFound, write(token, "save", "de", "x", null))
        Assertions.assertEquals(Answer.NotFound, write(token, "save", null, "x", null))
        Assertions.assertEquals("""{"save": "Save"}""", onDisk(en))
    }

    @Test
    fun `a write still running after the wait is answered with what it did, never busy`() {
        var writer: Thread? = null
        val answer = BrowserKeyEditor.writeWithin(200, { writer = Thread(it).apply { start() } }) {
            Thread.sleep(1_000)
            Answer.Written
        }
        writer?.join()
        Assertions.assertEquals(Answer.Written, answer)
    }

    @Test
    fun `a write not started after the wait is answered busy, and never runs`() {
        var posted: Runnable? = null
        var writes = 0
        val answer = BrowserKeyEditor.writeWithin(1, { posted = it }) {
            writes++
            Answer.Written
        }
        posted!!.run()
        Assertions.assertEquals(Answer.Busy, answer)
        Assertions.assertEquals(0, writes)
    }

    @Test
    fun `while the IDE indexes, the page is told it is busy, not that the key is absent`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val token = turnOn()
        val request = OpenKeyRequest(token, "save", "common", "en", edit = ValueEdit("Changed", "Save"))
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            Assertions.assertEquals(Answer.Busy, BrowserKeyEditor.read(request))
            Assertions.assertEquals(Answer.Busy, BrowserKeyEditor.write(request))
            Assertions.assertEquals(BrowserKeyOpener.Answer.BUSY, BrowserKeyOpener.answer(request))
        }
    }

    @Test
    fun `a blank value is a value in a request to write`() {
        val request = OpenKeyRequest.parse("""{"token":"t","key":"a","value":"","expected":"b"}""")
        Assertions.assertEquals(ValueEdit("", "b"), request?.edit)
        Assertions.assertNull(OpenKeyRequest.parse("""{"token":"t","key":"a"}""")?.edit)
    }
}
