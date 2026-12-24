package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonParser
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.toolwindow.RuntimeMissingKeysPanel
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.SimpleColoredComponent
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The keys the running application misses: reported by a page, listed in the IDE, created from there. */
class MissingKeysFromBrowserTest : PlatformBaseTest() {

    @TempDir
    lateinit var home: Path

    private val config = Config(defaultNs = "common")

    // One per test: the project, and its service with it, is shared by the tests of a light fixture.
    private val missingKeys by lazy { RuntimeMissingKeys(project) }

    private fun turn(on: Boolean) {
        BrowserLinkPreference(project).enabled = on
        BrowserLink.getInstance(project).refreshForTest(BrowserLinkFile(home), 63342)
    }

    private fun token(): String =
        JsonParser.parseString(Files.readString(BrowserLinkFile(home).of(project.basePath!!))).asJsonObject["token"].asString

    @AfterEach
    fun turnOff() = turn(false)

    private fun answer(body: String?): String =
        OpenKeyRequestHandler.answerToBody(OpenKeyRequestHandler.MISSING_PATH, body).json["result"].asString

    // ── The request ─────────────────────────────────────────────────────────

    @Test
    fun `the keys reported are listed, and refused with a wrong token or the setting off`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"save": "Save"}""")
        val entry = """{"namespace": "common", "key": "reported.by.page", "locale": "fr", "value": "Reported"}"""
        fun reported() = RuntimeMissingKeys.getInstance(project).missing().filter { it.key == "reported.by.page" }

        Assertions.assertEquals("refused", answer("""{"token": "t", "keys": [$entry]}"""))
        turn(true)
        val token = token()
        Assertions.assertEquals("refused", answer("""{"token": "wrong", "keys": [$entry]}"""))
        Assertions.assertEquals("refused", answer("""{"keys": [$entry]}"""))
        Assertions.assertEquals("refused", answer(null))
        turn(false)
        Assertions.assertEquals("refused", answer("""{"token": "$token", "keys": [$entry]}"""))
        Assertions.assertEquals(emptyList<RuntimeMissingKey>(), reported())

        turn(true)
        Assertions.assertEquals("listed", answer("""{"token": "${token()}", "keys": [$entry]}"""))
        Assertions.assertEquals(listOf(RuntimeMissingKey("reported.by.page", "common", "fr", "Reported")), reported())
    }

    @Test
    fun `the request is one the handler reads`() {
        Assertions.assertTrue(
            OpenKeyRequestHandler().isSupported(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, OpenKeyRequestHandler.MISSING_PATH))
        )
    }

    @Test
    fun `what comes from the page is bounded, and anything that is no key is left out`() {
        for (body in listOf("", "[]", """{"token": "t"}""", """{"token": "t", "keys": {}}""")) {
            Assertions.assertNull(MissingKeysRequest.parse(body), body)
        }
        val odd = """1, null, [], {}, {"key": 1}, {"key": " "}, {"key": "${"k".repeat(1_001)}"}, {"key": "a", "namespace": "${"n".repeat(201)}"}"""
        val long = """{"key": "a", "locale": "${"l".repeat(201)}", "value": "${"v".repeat(5_001)}"}"""
        Assertions.assertEquals(
            MissingKeysRequest("t", listOf(RuntimeMissingKey("a", directory = "/app"))),
            MissingKeysRequest.parse("""{"token": "t", "directory": "/app", "keys": [$odd, $long]}""")
        )
        val many = (1..600).joinToString { """{"key": "key$it"}""" }
        Assertions.assertEquals(RuntimeMissingKeys.MAX_KEPT, MissingKeysRequest.parse("""{"token": "t", "keys": [$many]}""")!!.keys.size)
    }

    // ── The list ────────────────────────────────────────────────────────────

    @Test
    fun `a key is listed once, until a file holds it`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "empty": ""}""")
        val help = RuntimeMissingKey("menu.help", "common", "fr")
        val cart = RuntimeMissingKey("title", "cart", "fr")
        missingKeys.report(listOf(help, RuntimeMissingKey("menu.home", "common", "fr"), RuntimeMissingKey("empty", "common", "fr"), cart))
        missingKeys.report(listOf(help.copy(defaultValue = "Help")))
        Assertions.assertEquals(listOf(help.copy(defaultValue = "Help"), cart), missingKeys.missing())

        addFileToProject("locales/en/cart.json", """{"title": "Cart"}""")
        Assertions.assertEquals(listOf("menu.help"), missingKeys.missing().map { it.key })
    }

    @Test
    fun `the last keys reported are kept`() = myFixture.runWithConfig(config) {
        missingKeys.report((1..RuntimeMissingKeys.MAX_KEPT + 1).map { RuntimeMissingKey("key$it", "common") })
        val kept = missingKeys.missing().map { it.key }
        Assertions.assertEquals(RuntimeMissingKeys.MAX_KEPT, kept.size)
        Assertions.assertEquals("key2", kept.first())
    }

    @Test
    fun `a key another application of the monorepo holds is still missing`() {
        val web = ModuleConfig(name = "web", rootDirectory = "src/apps/web")
        val admin = ModuleConfig(name = "admin", rootDirectory = "src/apps/admin")
        myFixture.runWithConfig(Config(modules = listOf(web, admin))) {
            addFileToProject("apps/web/locales/en/common.json", """{"title": "Web"}""")
            addFileToProject("apps/admin/locales/en/common.json", """{"other": "Other"}""")
            val ofAdmin = RuntimeMissingKey("title", "common", "en", directory = "${project.basePath}/src/apps/admin")
            missingKeys.report(listOf(ofAdmin, ofAdmin.copy(directory = "${project.basePath}/src/apps/web")))
            Assertions.assertEquals(listOf(ofAdmin), missingKeys.missing())
        }
    }

    // ── The creation ────────────────────────────────────────────────────────

    @Test
    fun `a key is created from the list with the text of its call`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/cart.json", "{}")
        addFileToProject("locales/fr/cart.json", "{}")
        missingKeys.report(listOf(RuntimeMissingKey("promo.applied", "cart", "fr", "Applied")))
        var created = 0
        var confirms = false
        val panel = RuntimeMissingKeysPanel(project, onCreated = { created++ }) { dialog: TranslationDialog ->
            Assertions.assertEquals("Applied", dialog.valueOf("en"))
            Assertions.assertEquals("", dialog.valueOf("fr"))
            if (confirms) dialog.confirm()
            Disposer.dispose(dialog.disposable)
            confirms
        }
        panel.show(missingKeys.missing())
        Assertions.assertEquals(1, panel.table.rowCount)

        panel.createSelected()
        Assertions.assertEquals("{}", textOf("locales/en/cart.json"), "nothing selected")
        panel.table.setRowSelectionInterval(0, 0)
        panel.createSelected()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        Assertions.assertEquals(0, created)
        Assertions.assertEquals("{}", textOf("locales/en/cart.json"), "cancelled")

        confirms = true
        panel.createSelected()
        PlatformTestUtil.waitWithEventsDispatching("the key was not created", { created == 1 }, 10)
        Assertions.assertEquals("""{"promo":{"applied":"Applied"}}""", textOf("locales/en/cart.json"))
        panel.show(missingKeys.missing())
        Assertions.assertEquals(emptyList<RuntimeMissingKey>(), panel.keys)
    }

    @Test
    fun `a text of the page is drawn as it is written`() {
        val panel = RuntimeMissingKeysPanel(project, onCreated = {}, confirm = { false })
        val html = "<html><img src='http://example.com/x.png'>"
        panel.show(listOf(RuntimeMissingKey(html, "common", "fr", html)))
        for (column in listOf(0, 3)) {
            val drawn = panel.table.prepareRenderer(panel.table.getCellRenderer(0, column), 0, column)
            Assertions.assertEquals(html, (drawn as SimpleColoredComponent).getCharSequence(false).toString())
        }
    }

    private fun textOf(path: String): String =
        FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text.replace(Regex("\\s"), "")
}
