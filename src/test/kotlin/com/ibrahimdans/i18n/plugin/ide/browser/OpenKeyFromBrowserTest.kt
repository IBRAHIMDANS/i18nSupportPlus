package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonParser
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.browser.BrowserKeyOpener.Answer
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

class OpenKeyFromBrowserTest : PlatformBaseTest() {

    @TempDir
    lateinit var home: Path

    private val link get() = BrowserLink.getInstance(project)
    private val file get() = BrowserLinkFile(home).of(project.basePath!!)

    private fun turn(on: Boolean) {
        BrowserLinkPreference(project).enabled = on
        link.refreshForTest(BrowserLinkFile(home), 63342)
    }

    private fun token(): String = JsonParser.parseString(Files.readString(file)).asJsonObject["token"].asString

    @AfterEach
    fun turnOff() = turn(false)

    // ── The link ────────────────────────────────────────────────────────────

    @Test
    fun `off by default, nothing is written and no token is accepted`() {
        link.refreshForTest(BrowserLinkFile(home), 63342)
        Assertions.assertFalse(Files.exists(file))
        Assertions.assertFalse(link.accepts(""))
    }

    @Test
    fun `turned on, the port and the token are written for the user alone, and removed when turned off`() {
        turn(true)
        val written = JsonParser.parseString(Files.readString(file)).asJsonObject
        Assertions.assertEquals(63342, written["port"].asInt)
        Assertions.assertEquals(project.basePath, written["project"].asString)
        Assertions.assertTrue(link.accepts(token()))
        if ("posix" in file.fileSystem.supportedFileAttributeViews()) {
            Assertions.assertEquals(2, Files.getPosixFilePermissions(file).size)
        }
        val old = token()
        turn(false)
        Assertions.assertFalse(Files.exists(file))
        Assertions.assertFalse(link.accepts(old))
        turn(true)
        Assertions.assertNotEquals(old, token())
    }

    @Test
    fun `the file another IDE wrote since is left in place`() {
        turn(true)
        BrowserLinkFile(home).write(project.basePath!!, 63343, "other")
        turn(false)
        Assertions.assertEquals("other", token())
    }

    // ── The request ─────────────────────────────────────────────────────────

    private fun request(method: HttpMethod, origin: String?, host: String = "localhost:63342", uri: String = OpenKeyRequestHandler.PATH) =
        DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, uri).apply {
            headers().set("Host", host)
            origin?.let { headers().set("Origin", it) }
        }

    @Test
    fun `only a POST of a local page is read`() {
        val handler = OpenKeyRequestHandler()
        Assertions.assertTrue(handler.isSupported(request(HttpMethod.POST, null)))
        Assertions.assertFalse(handler.isSupported(request(HttpMethod.GET, null)))
        Assertions.assertFalse(handler.isSupported(request(HttpMethod.POST, null, uri = "/other")))
        Assertions.assertTrue(handler.isAccessible(request(HttpMethod.POST, "http://localhost:5173")))
        Assertions.assertTrue(handler.isAccessible(request(HttpMethod.POST, null, host = "127.0.0.1:63342")), "a development server")
        Assertions.assertFalse(handler.isAccessible(request(HttpMethod.POST, "https://example.com")))
        Assertions.assertFalse(handler.isAccessible(request(HttpMethod.POST, null, host = "example.com")))
    }

    @Test
    fun `a request from another computer is not read, whatever its headers say`() {
        Assertions.assertTrue(OpenKeyRequestHandler.isFromThisComputer(InetSocketAddress("127.0.0.1", 50_000)))
        Assertions.assertTrue(OpenKeyRequestHandler.isFromThisComputer(InetSocketAddress("::1", 50_000)))
        Assertions.assertFalse(OpenKeyRequestHandler.isFromThisComputer(InetSocketAddress("192.168.1.20", 50_000)))
        Assertions.assertFalse(OpenKeyRequestHandler.isFromThisComputer(null))
    }

    @Test
    fun `a request without a token or a key is none`() {
        for (body in listOf("", "[]", "{", """{"key":"a"}""", """{"token":"t"}""", """{"token":1,"key":"a"}""")) {
            Assertions.assertNull(OpenKeyRequest.parse(body), body)
        }
        Assertions.assertEquals(OpenKeyRequest("t", "a", "ns"), OpenKeyRequest.parse("""{"token":"t","key":"a","namespace":"ns","locale":""}"""))
    }

    @Test
    fun `a wrong token, or any token once turned off, is refused`() {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        Assertions.assertEquals(Answer.REFUSED, BrowserKeyOpener.answer(null))
        turn(true)
        val good = token()
        Assertions.assertEquals(Answer.REFUSED, BrowserKeyOpener.answer(OpenKeyRequest("wrong", "title", "common")))
        Assertions.assertEquals(Answer.OPENED, BrowserKeyOpener.answer(OpenKeyRequest(good, "title", "common")))
        Assertions.assertEquals(Answer.NOT_FOUND, BrowserKeyOpener.answer(OpenKeyRequest(good, "absent", "common")))
        turn(false)
        Assertions.assertEquals(Answer.REFUSED, BrowserKeyOpener.answer(OpenKeyRequest(good, "title", "common")))
    }

    // ── The key ─────────────────────────────────────────────────────────────

    /** The path of the file opened, then the text at the offset opened. */
    private fun located(key: String, namespace: String?, locale: String? = null, directory: String? = null): String? =
        BrowserKeyOpener.locate(project, OpenKeyRequest("t", key, namespace, locale, directory))?.let { (file, offset) ->
            file.path.substringAfter("/src/") + " " + String(file.contentsToByteArray()).substring(offset).substringBefore(',').substringBefore('}')
        }

    @Test
    fun `the key opens in the locale shown, else in the reference one`() = myFixture.runWithConfig(Config(defaultNs = "common")) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "help": "Help"}}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}}""")
        addFileToProject("locales/en/shop.json", """{"items_one": "One", "items_other": "Many"}""")
        Assertions.assertEquals("""locales/fr/common.json "Accueil"""", located("menu.home", "common", "fr"))
        Assertions.assertEquals("""locales/fr/common.json "Accueil"""", located("menu.home", "common", "fr-CA"))
        Assertions.assertEquals("""locales/en/common.json "Help"""", located("menu.help", "common", "fr"))
        Assertions.assertEquals("""locales/en/shop.json "Many"""", located("items_other", "shop"))
        Assertions.assertNull(located("menu.home", "shop"))
        Assertions.assertNull(located("menu", "common"), "an object is no text")
    }

    @Test
    fun `the directory tells the applications of a monorepo apart`() {
        val web = ModuleConfig(name = "web", rootDirectory = "src/apps/web")
        val admin = ModuleConfig(name = "admin", rootDirectory = "src/apps/admin")
        myFixture.runWithConfig(Config(modules = listOf(web, admin))) {
            addFileToProject("apps/web/locales/en/common.json", """{"title": "Web"}""")
            addFileToProject("apps/admin/locales/en/common.json", """{"title": "Admin"}""")
            Assertions.assertEquals("""apps/admin/locales/en/common.json "Admin"""", located("title", "common", "en", "${project.basePath}/src/apps/admin"))
            Assertions.assertEquals("""apps/web/locales/en/common.json "Web"""", located("title", "common", "en", "${project.basePath}/src/apps/web/"))
        }
    }
}
