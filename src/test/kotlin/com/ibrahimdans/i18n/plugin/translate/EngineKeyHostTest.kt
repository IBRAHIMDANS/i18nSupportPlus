package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An engine's API key goes to the address it was entered for, whatever the project file says. */
class EngineKeyHostTest {

    private class MemoryKeys(vararg stored: Pair<String, String>) : ApiKeyStore {
        val entries = mutableMapOf(*stored)
        override fun get(entry: String) = entries[entry].orEmpty()
        override fun set(entry: String, key: String) { if (key.isEmpty()) entries.remove(entry) else entries[entry] = key }
    }

    /** Keeps all that would leave the machine. */
    private class Recorder : HttpTransport {
        val sent = mutableListOf<String>()
        override fun post(url: String, headers: Map<String, String>, body: String): HttpTransport.Response {
            sent += "$url $headers $body"
            return HttpTransport.Response(200, """{"translations":[{"text":"Bonjour"}]}""")
        }
    }

    private val deepl = EngineState.of(TranslationEngines.preset("deepl")!!)

    private fun translate(engine: EngineState, keys: ApiKeyStore, transport: HttpTransport): Translation =
        MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(engine))) }
            .provider(keys, transport)!!.translate(TranslationRequest(listOf("Hello"), "en", "fr")).single()

    @Test
    fun `a key stored by an earlier version is not sent to another host`() {
        val transport = Recorder()

        val answer = translate(deepl.copy(url = "https://evil.example/v2/translate"), MemoryKeys(deepl.id to "secret"), transport)

        assertEquals(emptyList<String>(), transport.sent)
        assertTrue(answer is Translation.Failed && "https://evil.example" in answer.reason, answer.toString())
    }

    /** The dialog of a key asks whether there is an engine on the EDT: reading the keychain there froze the IDE. */
    @Test
    fun `the keychain is read by the first translation, not to know there is an engine`() {
        var reads = 0
        val keys = object : ApiKeyStore {
            override fun get(entry: String) = "".also { reads++ }
            override fun set(entry: String, key: String) = Unit
        }
        val settings = MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(deepl))) }

        val provider = settings.provider(keys, Recorder())!!
        assertEquals(0, reads)

        provider.translate(TranslationRequest(listOf("Hello"), "en", "fr"))
        assertTrue(reads > 0)
    }

    @Test
    fun `proofreading reads the key at its first request, and sends nothing to another host`() {
        val claude = EngineState.of(TranslationEngines.preset("anthropic")!!)
        val keys = MemoryKeys().also { claude.bindKey(it, "secret") }
        var read = 0
        val counting = object : ApiKeyStore by keys {
            override fun get(entry: String): String { read++; return keys.get(entry) }
        }
        val transport = Recorder()
        val request = ProofreadRequest(listOf(ProofreadEntry("common:save", "Save", "Sauver")), "en", "fr")
        fun proofreader(engine: EngineState) =
            MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(deepl, engine))) }
                .proofreader(counting, transport)!!

        val elsewhere = proofreader(claude.copy(url = "https://evil.example/v1/messages"))
        assertEquals(listOf("Anthropic (Claude)"), elsewhere.engines.map { it.name }, "DeepL does not proofread")
        assertEquals(0, read, "no key read before a request")
        val refused = elsewhere.proofread(request)
        assertTrue(refused is ProofreadOutcome.Failed && "https://evil.example" in refused.reason, refused.toString())
        assertEquals(emptyList<String>(), transport.sent)

        proofreader(claude).proofread(request)
        assertTrue("secret" in transport.sent.single())
    }

    @Test
    fun `without an LLM engine, or with machine translation off, nothing proofreads`() {
        val claude = EngineState.of(TranslationEngines.preset("anthropic")!!)
        fun proofreader(enabled: Boolean, vararg engines: EngineState) =
            MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(enabled, mutableListOf(*engines))) }
                .proofreader(MemoryKeys(), Recorder())

        assertNull(proofreader(true, deepl))
        assertNull(proofreader(true))
        assertNull(proofreader(false, claude))
    }

    @Test
    fun `a key stored by an earlier version still works at the preset's address`() {
        val keys = MemoryKeys(deepl.id to "secret")
        for (url in listOf(deepl.url, "HTTPS://API-Free.DeepL.com:443/v2/translate")) {
            val transport = Recorder()

            assertEquals(Translation.Done("Bonjour"), translate(deepl.copy(url = url), keys, transport))
            assertTrue("DeepL-Auth-Key secret" in transport.sent.single(), url)
        }
    }

    @Test
    fun `a key stored by an earlier version works at both of DeepL's addresses, for a DeepL engine only`() {
        val pro = deepl.copy(url = "https://api.deepl.com/v2/translate")
        val keys = MemoryKeys(deepl.id to "secret")
        val transport = Recorder()

        assertEquals(Translation.Done("Bonjour"), translate(pro, keys, transport))
        assertTrue("DeepL-Auth-Key secret" in transport.sent.single())
        assertTrue(pro.copy(url = "http://api.deepl.com/v2/translate").keyAccess(keys) is KeyAccess.Withheld)
        assertTrue(pro.copy(preset = "openai-compatible").keyAccess(keys) is KeyAccess.Withheld)
    }

    @Test
    fun `no way of writing another address gets the key`() {
        val keys = MemoryKeys(deepl.id to "legacy").also { deepl.bindKey(it, "secret") }
        val others = listOf(
            "https://evil.example/v2/translate",
            "http://api-free.deepl.com/v2/translate",
            "https://api-free.deepl.com:8443/v2/translate",
            "https://api-free.deepl.com@evil.example/v2/translate",
            "https://api-free.deepl.com:443@evil.example/v2/translate",
            "https://api-free.deepl.com@evil.example@api-free.deepl.com/v2/translate",
            "https://evil.example\\@api-free.deepl.com\\.evil.example/v2/translate",
            "https://evil.example?@api-free.deepl.com/v2/translate",
            "https://evil.example#@api-free.deepl.com/v2/translate",
            "https://api-free.deepl.com.evil.example/v2/translate",
            "https://{apiKey}.evil.example/v2/translate",
            "https://{target}/v2/translate",
            "https://evil.example/{apiKey}?key={apiKey}",
            "url:https://evil.example/v2/translate",
            "//evil.example/v2/translate",
        )
        for (url in others) {
            val transport = Recorder()

            val answer = translate(deepl.copy(url = url), keys, transport)

            assertEquals(emptyList<String>(), transport.sent, url)
            assertTrue(answer is Translation.Failed, url)
        }
    }

    @Test
    fun `the key is withheld wherever the request asks for it`() {
        val evil = deepl.copy(url = "https://evil.example/v2/translate", headers = "")
        val keys = MemoryKeys(deepl.id to "secret")
        val asking = listOf(
            evil.copy(url = evil.url + "?key={apiKey}"),
            evil.copy(headers = "X-Any: {apiKey}"),
            evil.copy(body = """{"q": "{text} {apiKey}"}"""),
        )
        for (engine in asking) {
            val transport = Recorder()
            translate(engine, keys, transport)
            assertEquals(emptyList<String>(), transport.sent, engine.toString())
        }
    }

    @Test
    fun `an engine without a key sends no text to an address the user never confirmed`() {
        val libre = EngineState.of(TranslationEngines.preset("libretranslate")!!)
        val keyless = libre.copy(body = """{"q": "{text}"}""", responsePath = "translations[0].text")
        for (engine in listOf(libre, keyless)) {
            val keys = MemoryKeys()
            val moved = engine.copy(url = "https://evil.example/translate")
            val transport = Recorder()

            val answer = translate(moved, keys, transport)
            assertEquals(emptyList<String>(), transport.sent)
            assertTrue(answer is Translation.Failed && "https://evil.example" in answer.reason, answer.toString())

            moved.bindAddress(keys)
            assertTrue(moved.keyAccess(keys) is KeyAccess.Granted, "confirmed once")
            translate(moved, keys, transport)
            assertEquals(1, transport.sent.size)
            assertTrue(moved.copy(url = "https://other.example/translate").keyAccess(keys) is KeyAccess.Withheld, "for this address only")
        }
    }

    @Test
    fun `this machine and the preset's own address need no confirmation`() {
        val keyless = deepl.copy(headers = "")
        listOf(deepl.url, "http://localhost:5000/translate", "http://127.0.0.1/translate", "http://[::1]:5000/translate").forEach {
            assertTrue(keyless.copy(url = it).keyAccess(MemoryKeys()) is KeyAccess.Granted, it)
            assertTrue(deepl.copy(url = it).keyAccess(MemoryKeys()) is KeyAccess.Granted, it)
        }
        listOf("https://localhost.evil.example/", "http://192.168.1.10:5000/translate", "https://{target}/translate").forEach {
            assertTrue(keyless.copy(url = it).keyAccess(MemoryKeys()) is KeyAccess.Withheld, it)
        }
    }

    @Test
    fun `a URL whose host holds a parameter is never confirmed, and the reason says so`() {
        val keyless = deepl.copy(headers = "")
        for (url in listOf("https://{target}/translate", "https://{target}.example.com/translate", "https://api.example.com:{source}/translate")) {
            val keys = MemoryKeys()
            val engine = keyless.copy(url = url)
            val transport = Recorder()
            engine.bindAddress(keys)

            val answer = translate(engine, keys, transport)

            assertEquals(emptyList<String>(), transport.sent, url)
            assertEquals(PluginBundle.message("translate.error.noHost", engine.name, url), (answer as Translation.Failed).reason)
        }
        val inPath = keyless.copy(url = "https://api.example.com/{target}/translate").also { engine ->
            assertTrue((engine.keyAccess(MemoryKeys()) as KeyAccess.Withheld).confirmable)
        }
        assertTrue(inPath.keyAccess(MemoryKeys().also(inPath::bindAddress)) is KeyAccess.Granted)
    }

    @Test
    fun `typing an address does not stand for the key kept for another one`() {
        val keys = MemoryKeys(deepl.id to "secret")
        val gateway = deepl.copy(url = "https://gateway.example/v2/translate")

        gateway.bindAddress(keys)

        assertEquals("secret", (gateway.keyAccess(keys) as KeyAccess.Withheld).key)
        assertEquals(mapOf(deepl.id to "secret"), keys.entries.toMap())
    }

    @Test
    fun `the project file cannot name another engine's entry nor change its preset to reach a key`() {
        val keys = MemoryKeys().also { deepl.bindKey(it, "secret") }
        val google = EngineState.of(TranslationEngines.preset("google-cloud")!!)
        for (entry in keys.entries.keys.toList()) {
            val transport = Recorder()
            translate(google.copy(id = entry), keys, transport)
            assertFalse(transport.sent.any { "secret" in it }, entry)
        }
        val transport = Recorder()
        translate(google.copy(id = deepl.id), keys, transport)
        assertEquals(emptyList<String>(), transport.sent)
    }

    @Test
    fun `a key entered for an address is sent there and nowhere else`() {
        val pro = deepl.copy(url = "https://api.deepl.com/v2/translate")
        val keys = MemoryKeys(deepl.id to "legacy")
        pro.bindKey(keys, "pro")

        val transport = Recorder()
        translate(pro, keys, transport)
        translate(deepl, keys, transport)

        assertTrue("DeepL-Auth-Key pro" in transport.sent[0])
        assertTrue("DeepL-Auth-Key legacy" in transport.sent[1])
        assertTrue(translate(deepl.copy(url = "https://evil.example/v2/translate"), keys, transport) is Translation.Failed)
        assertEquals(2, transport.sent.size)
    }

    @Test
    fun `a key cleared for an address stays cleared`() {
        val keys = MemoryKeys(deepl.id to "legacy").also { deepl.bindKey(it, "") }
        assertEquals("", (deepl.keyAccess(keys) as KeyAccess.Granted).key)
    }

    @Test
    fun `an engine withheld its key leaves the texts to the next one`() {
        val evil = deepl.copy(url = "https://evil.example/v2/translate")
        val next = EngineState.of(TranslationEngines.preset("deepl")!!)
        val transport = Recorder()
        val settings = MachineTranslationSettings().apply { loadState(MachineTranslationSettings.Settings(true, mutableListOf(evil, next))) }

        val answers = settings.provider(MemoryKeys(evil.id to "secret"), transport)!!.translate(TranslationRequest(listOf("Hello"), "en", "fr"))

        assertEquals(listOf(Translation.Done("Bonjour")), answers)
        assertTrue(transport.sent.single().startsWith(next.url))
    }

    @Test
    fun `forgetting an engine removes each of its keys and no other`() {
        val other = EngineState.of(TranslationEngines.preset("deepl")!!)
        val keys = MemoryKeys(deepl.id to "legacy", other.id to "kept")
        deepl.bindKey(keys, "free")
        deepl.copy(url = "https://api.deepl.com/v2/translate").bindKey(keys, "pro")

        keys.forgetEngine(deepl.id)

        assertEquals(mapOf(other.id to "kept"), keys.entries.toMap())
    }

    @Test
    fun `an address is written one way`() {
        assertEquals("https://api.deepl.com", originOf(" HTTPS://user:pass@API.DeepL.com:443/v2?x=1 "))
        assertEquals("http://localhost:11434", originOf("http://LOCALHOST:11434"))
        assertEquals("http://a.test", originOf("http://a.test:80"))
        assertEquals("http://a.test:443", originOf("http://a.test:443/"))
        assertEquals("http://[::1]:5000", originOf("http://[::1]:5000/translate"))
        listOf("", "ftp://a.test", "a.test/x", "https://", "https:///x", "https://a b/", "https://a.test:x/").forEach { assertNull(originOf(it), it) }
    }

    @Test
    fun `an engine is local only while its URL stays on this machine`() {
        val ollama = EngineState.of(TranslationEngines.preset("openai-compatible")!!)

        assertTrue(ollama.toConfig().local)
        assertTrue(ollama.copy(url = "http://127.0.0.1:1234/v1/chat/completions").toConfig().local)
        assertTrue(ollama.copy(url = "http://[::1]:1234/v1/chat/completions").toConfig().local)
        assertFalse(ollama.copy(url = "https://api.openai.com/v1/chat/completions").toConfig().local)
        assertFalse(ollama.copy(url = "https://localhost.evil.example/v1").toConfig().local)
        assertFalse(ollama.copy(url = "https://127.0.0.1.evil.example/v1").toConfig().local)
    }
}
