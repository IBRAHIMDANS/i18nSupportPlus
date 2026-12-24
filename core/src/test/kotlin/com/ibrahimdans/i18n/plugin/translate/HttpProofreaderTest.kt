package com.ibrahimdans.i18n.plugin.translate

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An LLM proofreads with the request it translates with, and only a whole, well-formed answer is read. */
class HttpProofreaderTest {

    private class Recorder(private val status: Int = 200, private val answer: (String) -> String) : HttpTransport {
        val bodies = mutableListOf<String>()
        override fun post(url: String, headers: Map<String, String>, body: String): HttpTransport.Response {
            bodies += body
            return HttpTransport.Response(status, answer(body))
        }
    }

    private val openai = TranslationEngines.preset("openai-compatible")!!
    private val anthropic = TranslationEngines.preset("anthropic")!!

    private val save = ProofreadEntry("common:save", "Save {text} \"now\"", "Sauver {text}", "Button of the editor")
    private val cancel = ProofreadEntry("common:cancel", "Cancel", " Anuler")
    private val request = ProofreadRequest(listOf(save, cancel), "en", "fr")

    /** [text] as the content of an OpenAI-compatible answer. */
    private fun chat(text: String): String = JsonObject().apply {
        add("choices", JsonArray().apply {
            add(JsonObject().apply { add("message", JsonObject().apply { addProperty("content", text) }) })
        })
    }.toString()

    private fun proofread(answer: String): ProofreadOutcome =
        HttpProofreader.of(openai, { "k" }, Recorder { chat(answer) })!!.proofread(request)

    private fun json(body: String): JsonObject = JsonParser.parseString(body).asJsonObject

    @Test
    fun `only the engines asked with chat messages proofread`() {
        val reading = TranslationEngines.presets.filter { HttpProofreader.of(it, { "" }, Recorder { "" }) != null }.map { it.id }

        assertEquals(setOf("openai-compatible", "anthropic", "gemini"), reading.toSet())
        assertNull(HttpProofreader.of(openai.copy(body = "not json {text}", batch = null), { "" }, Recorder { "" }))
    }

    @Test
    fun `the request keeps the engine's fields and sends the texts unmasked, their own braces untouched`() {
        val transport = Recorder { chat("[]") }

        HttpProofreader.of(openai, { "k" }, transport)!!.proofread(request)

        val body = json(transport.bodies.single())
        assertEquals("llama3.1", body.get("model").asString)
        val messages = body.getAsJsonArray("messages").map { it.asJsonObject }
        assertEquals(listOf("system", "user"), messages.map { it.get("role").asString })
        val prompt = messages[0].get("content").asString
        assertTrue("the fr translations" in prompt && "translated from en" in prompt && "{glossary}" !in prompt, prompt)
        val sent = JsonParser.parseString(messages[1].get("content").asString).asJsonArray.map { it.asJsonObject }
        assertEquals(listOf(save.source, cancel.source), sent.map { it.get("source").asString })
        assertEquals(listOf(save.translation, cancel.translation), sent.map { it.get("translation").asString })
        assertEquals("Button of the editor", sent[0].get("note").asString)
        assertFalse(sent[1].has("note"))
    }

    @Test
    fun `Anthropic gets the prompt in its system field, with the room of its batch form`() {
        val transport = Recorder { """{"content": [{"type": "thinking", "thinking": ""}, {"type": "text", "text": "[]"}]}""" }

        val outcome = HttpProofreader.of(anthropic, { "k" }, transport)!!.proofread(request)

        val body = json(transport.bodies.single())
        assertTrue(body.get("system").asString.startsWith("You proofread"))
        assertEquals(16000, body.get("max_tokens").asInt)
        assertEquals(1, body.getAsJsonArray("messages").size())
        assertEquals(ProofreadOutcome.Read(emptyList(), TranslatedBy("Anthropic (Claude)", false)), outcome)
    }

    @Test
    fun `the glossary, the form of address and the terms kept as they are go in the prompt`() {
        val transport = Recorder { chat("[]") }
        val engine = openai.copy(
            glossary = Glossary(listOf(Glossary.Term("Save", mapOf("fr" to "Enregistrer")), Glossary.Term("Cancel"), Glossary.Term("Acme"))),
            style = Style(mapOf("fr" to Formality.FORMAL))
        )

        HttpProofreader.of(engine, { "k" }, transport)!!.proofread(request)

        val prompt = json(transport.bodies.single()).getAsJsonArray("messages")[0].asJsonObject.get("content").asString
        assertTrue("\"Save\" → \"Enregistrer\"" in prompt && "formal form of address" in prompt, prompt)
        assertTrue("Never translate \"Cancel\"" in prompt && "Acme" !in prompt, prompt)
    }

    @Test
    fun `remarks are read by number, a proposal keeping the spaces around the translation`() {
        val outcome = proofread("```json\n[{\"id\": 2, \"problem\": \"Typo\\nin it\", \"proposal\": \"Annuler\"}, {\"id\": 1, \"problem\": \"Odd\", \"proposal\": null}]\n```")

        val read = outcome as ProofreadOutcome.Read
        assertEquals(listOf(ProofreadRemark(cancel, "Typo in it", " Annuler"), ProofreadRemark(save, "Odd")), read.remarks)
        assertEquals(0, read.ignored)
    }

    @Test
    fun `an answer cut, malformed or of another shape is a failure, never an empty list`() {
        val unread = listOf(
            "", "All good!", "{}", "null",
            """[{"id": 1, "problem": "Odd"}, {"id": 2, "pro""",
            """[{"id": 1, "problem": "Odd"}""",
            """["Odd"]""",
            """[{"problem": "Odd"}]""",
            """[{"id": 1}]""",
            """[{"id": 1, "problem": 3}]""",
            """[{"id": 1, "problem": "Odd", "proposal": {"text": "x"}}]""",
        )
        for (answer in unread) assertTrue(proofread(answer) is ProofreadOutcome.Failed, answer)
    }

    @Test
    fun `remarks on nothing sent, empty or repeated are left out and counted`() {
        val outcome = proofread(
            """[{"id": 9, "problem": "x"}, {"id": 0, "problem": "x"}, {"id": 1, "problem": " "}, {"id": 2, "problem": "a"}, {"id": 2, "problem": "b"}]"""
        ) as ProofreadOutcome.Read

        assertEquals(listOf("a"), outcome.remarks.map { it.problem })
        assertEquals(4, outcome.ignored)
    }

    @Test
    fun `an oversized problem is cut, and an oversized or unchanged proposal dropped`() {
        val long = "x".repeat(5_000)
        val outcome = proofread(
            """[{"id": 1, "problem": "$long", "proposal": "$long"}, {"id": 2, "problem": "a", "proposal": "Anuler"}]"""
        ) as ProofreadOutcome.Read

        assertEquals(501, outcome.remarks[0].problem.length)
        assertEquals(listOf(null, null), outcome.remarks.map { it.proposal })
        assertTrue(proofread("[" + " ".repeat(200_001) + "]") is ProofreadOutcome.Failed)
    }

    @Test
    fun `a refused key is a failure, and the next engine is then asked`() {
        val refused = HttpProofreader.of(openai.copy(name = "First"), { "k" }, Recorder(401) { "" })!!
        val second = HttpProofreader.of(openai.copy(name = "Second"), { "k" }, Recorder { chat("[]") })!!

        assertTrue(refused.proofread(request) is ProofreadOutcome.Failed)
        val both = FallbackProofreader(listOf(refused, second))
        assertEquals(listOf("First", "Second"), both.engines.map { it.name })
        assertEquals("Second", (both.proofread(request) as ProofreadOutcome.Read).engine.name)
        assertTrue(FallbackProofreader(listOf(second, refused)).proofread(request) is ProofreadOutcome.Read)
    }

    @Test
    fun `a cancelled pass asks nothing`() {
        val transport = Recorder { chat("[]") }
        val proofreader = FallbackProofreader(listOf(HttpProofreader.of(openai, { "k" }, transport)!!))

        assertThrows(IllegalStateException::class.java) { proofreader.proofread(request, Cancellation { throw IllegalStateException("cancelled") }) }
        assertTrue(transport.bodies.isEmpty())
    }

    @Test
    fun `requests are bounded in entries and in characters, none lost`() {
        val short = (1..25).map { ProofreadEntry("k$it", "a", "b") }
        assertEquals(listOf(10, 10, 5), Proofreader.batches(short).map { it.size })
        assertEquals(short, Proofreader.batches(short).flatten())

        val long = ProofreadEntry("long", "a".repeat(9_000), "b")
        assertEquals(listOf(1, 1, 1), Proofreader.batches(listOf(short[0], long, short[1])).map { it.size })
        assertTrue(Proofreader.batches(emptyList()).isEmpty())
    }

    private fun applicable(source: String, translation: String, proposal: String?, target: String = "fr", key: String = "k") =
        ProofreadRemark(ProofreadEntry(key, source, translation), "x", proposal).isApplicable(target)

    @Test
    fun `a proposal is applicable when it keeps variables, tags and plural branches`() {
        assertTrue(applicable("Hello {{name}}", "Salut", "Bonjour {{name}}"))
        assertFalse(applicable("Hello {{name}}", "Salut {{name}}", "Bonjour"))
        assertFalse(applicable("Hello {{name}}", "Salut {{name}}", "Bonjour {{nom}}"))
        assertFalse(applicable("<b>Hi</b>", "<b>Salut</b>", "Bonjour"))
        assertFalse(applicable("Hello", "Salut", null))
        assertTrue(applicable("{{count}} item", "Un élément", "Un article", key = "item_one"), "a plural form may leave the count out")

        val icu = "{n, plural, one {# file} other {# files}}"
        assertTrue(applicable(icu, "x", "{n, plural, one {# файл} few {# файла} many {# файлов} other {# файла}}", "ru"))
        assertFalse(applicable(icu, "x", "{n, plural, one {# файл} other {# файла}}", "ru"), "few and many are missing")
        assertNotNull(PluralTranslationPlan.icu(icu, "ru"))
    }
}
