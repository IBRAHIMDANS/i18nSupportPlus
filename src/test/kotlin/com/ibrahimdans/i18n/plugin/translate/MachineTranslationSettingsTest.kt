package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.IdeApplication
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.util.xmlb.XmlSerializer
import com.intellij.openapi.util.JDOMUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPasswordField
import javax.swing.JTextField

/**
 * Machine translation is off until a project opts in, and its API keys never reach the project files.
 */
@ExtendWith(IdeApplication::class)
class MachineTranslationSettingsTest {

    private class MemoryKeys : ApiKeyStore {
        val keys = mutableMapOf<String, String>()
        override fun get(entry: String) = keys[entry].orEmpty()
        override fun set(entry: String, key: String) { keys[entry] = key }
    }

    private val deepl = EngineState.of(TranslationEngines.preset("deepl")!!)

    @Test
    fun `machine translation is off by default`() {
        val settings = MachineTranslationSettings()

        assertFalse(settings.state.enabled)
        assertNull(settings.provider(MemoryKeys()), "no provider before the project opts in")
        settings.loadState(MachineTranslationSettings.Settings(enabled = true))
        assertNull(settings.provider(MemoryKeys()), "no provider without an engine")
    }

    @Test
    fun `the stored state round-trips and holds no API key`() {
        val settings = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl))
        val xml = JDOMUtil.write(XmlSerializer.serialize(settings))

        assertFalse("secret" in xml)
        assertEquals(settings, XmlSerializer.deserialize(JDOMUtil.load(xml), MachineTranslationSettings.Settings::class.java))
    }

    @Test
    fun `the provider sends the key from the key store`() {
        val keys = MemoryKeys().apply { keys[deepl.id] = "secret" }
        val settings = MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(deepl))) }
        var header: String? = null
        val transport = HttpTransport { _, headers, _ ->
            header = headers["Authorization"]
            HttpTransport.Response(200, """{"translations":[{"text":"Bonjour"}]}""")
        }

        assertEquals(listOf(Translation.Done("Bonjour")), settings.provider(keys, transport)!!.translate(TranslationRequest(listOf("Hello"), "en", "fr")))
        assertEquals("DeepL-Auth-Key secret", header)
    }

    /** Opening the keychain can freeze: a menu or an inspection only asks whether there is a provider. */
    @Test
    fun `the key store is not read before the first request`() {
        var reads = 0
        val keys = object : ApiKeyStore {
            override fun get(entry: String) = "secret".also { reads++ }
            override fun set(entry: String, key: String) = Unit
        }
        val settings = MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(deepl))) }
        val provider = settings.provider(keys) { _, _, _ -> HttpTransport.Response(200, """{"translations":[{"text":"Bonjour"}]}""") }!!
        assertEquals(0, reads)

        repeat(2) { provider.translate(TranslationRequest(listOf("Hello"), "en", "fr")) }

        assertEquals(1, reads)
    }

    @Test
    fun `an entry keeps its fields and reads its headers line by line`() {
        val config = deepl.copy(headers = "Authorization: Bearer {apiKey}\nX-Team:  web \nbroken line").toConfig()

        assertEquals(mapOf("Authorization" to "Bearer {apiKey}", "X-Team" to "web"), config.headers)
        assertEquals(TranslationEngines.preset("deepl")!!.body, config.body)
        assertNotEquals(EngineState.of(TranslationEngines.preset("deepl")!!).id, deepl.id, "each entry has an id of its own")
    }

    private val google = EngineState.of(TranslationEngines.preset("google-cloud")!!)

    /** A Google entry as saved while the preset sent the key in the URL. */
    private val legacyGoogle = google.copy(url = EngineState.LEGACY_GOOGLE_URL, headers = "")

    private fun loaded(vararg engines: EngineState) =
        MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, engines.toMutableList())) }

    @Test
    fun `a Google entry saved with the key in its URL sends it in a header once loaded`() {
        val keys = MemoryKeys().apply { keys[legacyGoogle.id] = "secret" }
        val settings = loaded(legacyGoogle.copy(name = "Google (team)"))
        var sent: Pair<String, Map<String, String>>? = null
        val transport = HttpTransport { url, headers, _ ->
            sent = url to headers
            HttpTransport.Response(200, """{"data":{"translations":[{"translatedText":"Bonjour"}]}}""")
        }

        val engine = settings.state.engines.single()
        assertEquals(google.url, engine.url)
        assertEquals("X-goog-api-key: {apiKey}", engine.headers)
        assertEquals(legacyGoogle.id, engine.id, "the key stays found under the same id")
        assertEquals("Google (team)", engine.name, "the other fields are kept")
        assertEquals(listOf(Translation.Done("Bonjour")), settings.provider(keys, transport)!!.translate(TranslationRequest(listOf("Hello"), "en", "fr")))
        val (url, headers) = sent!!
        assertEquals("https://translation.googleapis.com/language/translate/v2", url)
        assertEquals("secret", headers["X-goog-api-key"])
    }

    @Test
    fun `the migration keeps the headers written and leaves an edited URL or another engine as it is`() {
        val withHeaders = loaded(legacyGoogle.copy(headers = "X-Team: web\nx-goog-api-key: {apiKey}")).state.engines.single()
        assertEquals("X-Team: web\nx-goog-api-key: {apiKey}", withHeaders.headers, "a header already written is not added twice")
        assertEquals(google.url, withHeaders.url)

        val gateway = legacyGoogle.copy(url = "https://gateway.example.test/translate?key={apiKey}")
        assertEquals(gateway, loaded(gateway).state.engines.single(), "an edited URL is the user's: left as it is")
        val other = deepl.copy(url = EngineState.LEGACY_GOOGLE_URL)
        assertEquals(other, loaded(other).state.engines.single(), "only a Google entry is migrated")
        assertEquals(google, loaded(google).state.engines.single(), "an entry already migrated is unchanged")
    }

    @Test
    fun `an entry keeps its preset's batch form while it sends the preset's request`() {
        Assertions.assertEquals(TranslationEngines.preset("deepl")!!.batch, deepl.copy(url = "https://api.deepl.com/v2/translate").toConfig().batch, "a Pro URL keeps it")
        Assertions.assertNull(deepl.copy(body = """{"text":["{text}"]}""").toConfig().batch, "a rewritten body drops it")
        Assertions.assertNull(EngineState.of(TranslationEngines.preset("libretranslate")!!).toConfig().batch, "LibreTranslate has none")
    }

    private fun find(root: Component, name: String): Component? {
        if (root.name == name) return root
        return (root as? Container)?.components?.firstNotNullOfOrNull { find(it, name) }
    }

    @Test
    fun `the form edits the copy and keeps typed keys apart`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl))
        val panel = MachineTranslationPanel(copy, { _, _ -> }) { _, _, _ -> }

        (find(panel, PluginBundle.message("settings.translate.name")) as JTextField).text = "DeepL Pro"
        panel.keyField.text = "secret"

        assertEquals("DeepL Pro", copy.engines.single().name)
        assertEquals(mapOf(deepl.id to "secret"), panel.keys)
        assertFalse("secret" in copy.toString(), "the key stays out of the stored state")
    }

    @Test
    fun `choosing a preset fills the engine and keeps its id`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl))
        val panel = MachineTranslationPanel(copy, { _, _ -> }) { _, _, _ -> }

        (find(panel, PluginBundle.message("settings.translate.preset")) as JComboBox<*>).selectedItem = "libretranslate"

        val engine = copy.engines.single()
        assertEquals(deepl.id, engine.id)
        assertEquals("libretranslate", engine.preset)
        assertEquals(TranslationEngines.preset("libretranslate")!!.url, engine.url)
    }

    @Test
    fun `Test reports the sample's translation or the reason`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl))
        var tested: Pair<EngineConfig, String>? = null
        val panel = MachineTranslationPanel(copy, { _, report -> report(KeyAccess.Granted("stored")) }) { engine, key, report -> tested = engine to key; report("result") }

        (find(panel, "translate.test") as JButton).doClick()

        assertEquals("stored", tested!!.second, "the stored key is used when none was typed")
        assertEquals("result", panel.testResult.text)
        val done = MachineTranslationConfigurable.testMessage(HttpTranslationProvider(deepl.toConfig(), "k") { _, _, _ ->
            HttpTransport.Response(200, """{"translations":[{"text":"Bonjour <x id=\"0\"/>"}]}""")
        })
        assertEquals(PluginBundle.message("settings.translate.test.done", "Bonjour {{name}}"), done)
        val failed = MachineTranslationConfigurable.testMessage(HttpTranslationProvider(deepl.toConfig(), "k") { _, _, _ -> HttpTransport.Response(403, "") })
        assertEquals(PluginBundle.message("translate.error.key", deepl.name), failed)
        assertTrue(done.isNotBlank())
    }

    @Test
    fun `a stored key read late is not written over a typed one nor on another engine`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = engines("deepl", "openai-compatible"))
        val reads = mutableMapOf<String, (KeyAccess) -> Unit>()
        val panel = MachineTranslationPanel(copy, { engine, report -> reads[engine.id] = report }) { _, _, _ -> }
        val field = find(panel, PluginBundle.message("settings.translate.apiKey")) as JPasswordField
        val list = find(panel, "translate.engines") as JList<*>
        val (first, second) = copy.engines.map { it.id }

        list.selectedIndex = 0
        list.selectedIndex = 1
        reads.getValue(first)(KeyAccess.Granted("first"))
        assertEquals("", String(field.password))
        reads.getValue(second)(KeyAccess.Granted("second"))
        assertEquals("second", String(field.password))
        assertTrue(panel.keys.isEmpty(), "a key shown is not a key typed")

        list.selectedIndex = 0
        field.text = "typed"
        reads.getValue(first)(KeyAccess.Granted("first"))
        assertEquals("typed", String(field.password))
        assertEquals(mapOf(first to "typed"), panel.keys.toMap())
    }

    @Test
    fun `a withheld key is neither shown nor tested until it is confirmed`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl.copy(url = "https://gateway.example/v2/translate")))
        var tested: String? = null
        val panel = MachineTranslationPanel(copy, { _, report -> report(KeyAccess.Withheld("https://gateway.example", "secret")) }) { _, key, _ -> tested = key }
        val note = find(panel, "translate.key.note") as JLabel

        (find(panel, "translate.test") as JButton).doClick()
        assertNull(tested)
        assertEquals("", String(panel.keyField.password))
        assertTrue(note.parent.isVisible && "https://gateway.example" in note.text, note.text)

        (find(panel, "translate.key.confirm") as JButton).doClick()
        assertEquals(mapOf(deepl.id to "secret"), panel.keys.toMap(), "saved for this address on Apply")
        assertFalse(note.parent.isVisible)
        (find(panel, "translate.test") as JButton).doClick()
        assertEquals("secret", tested)
    }

    @Test
    fun `an address the user never confirmed is confirmed with a button, one just typed needs none`() {
        val libre = EngineState.of(TranslationEngines.preset("libretranslate")!!).copy(url = "https://translate.example/translate")
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(libre))
        val tested = mutableListOf<String>()
        val panel = MachineTranslationPanel(copy, { engine, report -> report(engine.keyAccess(MemoryKeys())) }) { engine, _, _ -> tested += engine.url }
        val note = find(panel, "translate.key.note") as JLabel
        val confirm = find(panel, "translate.key.confirm") as JButton

        (find(panel, "translate.test") as JButton).doClick()
        assertTrue(tested.isEmpty(), "$tested")
        assertTrue(note.parent.isVisible && "https://translate.example" in note.text, note.text)
        assertEquals(PluginBundle.message("settings.translate.address.confirm"), confirm.text)

        confirm.doClick()
        assertEquals(mapOf(libre.id to ""), panel.keys.toMap(), "saved for this address on Apply")
        assertFalse(note.parent.isVisible)

        panel.keys.clear()
        (find(panel, PluginBundle.message("settings.translate.url")) as JTextField).text = "https://mine.example/translate"
        (find(panel, "translate.test") as JButton).doClick()
        assertEquals(listOf("https://mine.example/translate"), tested)
    }

    @Test
    fun `a URL without a fixed host is explained, with nothing to confirm`() {
        val libre = EngineState.of(TranslationEngines.preset("libretranslate")!!).copy(url = "https://{target}.example/translate")
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(libre))
        val panel = MachineTranslationPanel(copy, { engine, report -> report(engine.keyAccess(MemoryKeys())) }) { _, _, _ -> }
        val note = find(panel, "translate.key.note") as JLabel

        assertTrue(note.parent.isVisible)
        assertTrue(PluginBundle.message("settings.translate.address.noHost", libre.url) in note.text, note.text)
        assertTrue("{source}" in note.text, note.text)
        assertFalse(find(panel, "translate.key.confirm")!!.isVisible)
    }

    @Test
    fun `a stored key is asked again once the URL typed points to another address`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = mutableListOf(deepl))
        val keys = MemoryKeys().also { deepl.bindKey(it, "secret") }
        val panel = MachineTranslationPanel(copy, { engine, report -> report(engine.keyAccess(keys)) }) { _, _, _ -> }
        val url = find(panel, PluginBundle.message("settings.translate.url")) as JTextField
        fun leaveUrl() = url.focusListeners.forEach { it.focusLost(java.awt.event.FocusEvent(url, java.awt.event.FocusEvent.FOCUS_LOST)) }
        assertEquals("secret", String(panel.keyField.password))

        url.text = "https://api.deepl.com/v2/translate"
        leaveUrl()
        assertEquals("", String(panel.keyField.password))
        assertTrue(panel.keys.isEmpty())

        url.text = deepl.url
        leaveUrl()
        assertEquals("secret", String(panel.keyField.password))
    }

    private fun engines(vararg ids: String) = ids.map { EngineState.of(TranslationEngines.preset(it)!!) }.toMutableList()

    @Test
    fun `Move Down and Move Up change the fallback order of the copy`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = engines("openai-compatible", "deepl", "google-cloud"))
        val panel = MachineTranslationPanel(copy, { _, _ -> }) { _, _, _ -> }
        val list = find(panel, "translate.engines") as javax.swing.JList<*>

        (find(panel, "translate.moveDown") as JButton).doClick()
        assertEquals(listOf("deepl", "openai-compatible", "google-cloud"), copy.engines.map { it.preset })
        assertEquals(1, list.selectedIndex, "the moved engine stays selected")
        assertEquals(copy.engines[0], list.model.getElementAt(0), "the list shows the new order")

        (find(panel, "translate.moveUp") as JButton).doClick()
        assertEquals(listOf("openai-compatible", "deepl", "google-cloud"), copy.engines.map { it.preset })
    }

    @Test
    fun `the first engine cannot move up nor the last one down`() {
        val copy = MachineTranslationSettings.Settings(enabled = true, engines = engines("openai-compatible", "deepl"))
        val panel = MachineTranslationPanel(copy, { _, _ -> }) { _, _, _ -> }
        val up = find(panel, "translate.moveUp") as JButton
        val down = find(panel, "translate.moveDown") as JButton

        assertFalse(up.isEnabled)
        down.doClick()
        assertFalse(down.isEnabled)
        down.doClick()
        assertEquals(listOf("deepl", "openai-compatible"), copy.engines.map { it.preset })
    }

    @Test
    fun `the preset box renders without an engine selected`() {
        val panel = MachineTranslationPanel(MachineTranslationSettings.Settings(), { _, _ -> }) { _, _, _ -> }
        @Suppress("UNCHECKED_CAST")
        val combo = find(panel, PluginBundle.message("settings.translate.preset")) as JComboBox<String>
        val render = { value: String? -> combo.renderer.getListCellRendererComponent(JList(), value, -1, false, false) as JLabel }

        assertNull(combo.selectedItem)
        assertEquals("", render(null).text)
        assertEquals(TranslationEngines.preset("deepl")!!.name, render("deepl").text)
    }
}
