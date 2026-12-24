package com.ibrahimdans.i18n.plugin.format

import com.ibrahimdans.i18n.plugin.check.LocaleCheck
import com.ibrahimdans.i18n.plugin.check.ValueCheck
import com.ibrahimdans.i18n.plugin.check.ValueProblem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PoTranslationTreeTest {

    private fun values(text: String): List<Pair<String, String?>> =
        PoTranslationTree.parse(text)!!.entries().map { (key, node) -> key to node.value().value }

    @Test
    fun `msgid is the key, msgstr the value, the header no key`() {
        val text = """
            msgid ""
            msgstr "Language: fr\n"

            #: src/App.tsx:12
            #, php-format
            msgid "Hello"
            msgstr "Bonjour"
            msgid "Bye"
            msgstr "Salut"
        """.trimIndent()
        assertEquals(listOf("Hello" to "Bonjour", "Bye" to "Salut"), values(text))
    }

    @Test
    fun `continuation lines are joined and escapes decoded`() {
        val text = "msgid \"\"\n\"Two \"\n\"lines\"\nmsgstr \"Deux\\nlignes \\\"ici\\\"\""
        assertEquals(listOf("Two lines" to "Deux\nlignes \"ici\""), values(text))
    }

    @Test
    fun `msgctxt makes another key, an obsolete entry none`() {
        val text = """
            msgctxt "menu"
            msgid "Open"
            msgstr "Ouvrir"

            msgid "Open"
            msgstr "Ouvre"

            #~ msgid "Old"
            #~ msgstr "Vieux"
        """.trimIndent()
        assertEquals(listOf("Open (msgctxt: menu)" to "Ouvrir", "Open" to "Ouvre"), values(text))
    }

    @Test
    fun `a plural entry is one key, empty when any form is`() {
        val text = """
            msgid "one item"
            msgid_plural "many items"
            msgstr[0] "un élément"
            msgstr[1] "des éléments"

            msgid "one file"
            msgid_plural "many files"
            msgstr[0] "un fichier"
            msgstr[1] ""
        """.trimIndent()
        assertEquals(listOf("one item" to "un élément\ndes éléments", "one file" to ""), values(text))
    }

    @Test
    fun `a fuzzy entry keeps its key and has no translation`() {
        val text = """
            #, fuzzy
            msgid ""
            msgstr "Language: fr\n"

            #, fuzzy, c-format
            #| msgid "Hallo"
            msgid "Hello"
            msgstr "Bonjour"
            msgid "Bye"
            msgstr "Salut"

            #, fuzzy
            msgctxt "menu"
            msgid "Open"
            msgstr "Ouvrir"

            #, fuzzy
            #~ msgid "Old"
            #~ msgstr "Vieux"

            msgid "Save"
            msgstr "Enregistrer"
        """.trimIndent()
        assertEquals(listOf("Hello" to "", "Bye" to "Salut", "Open (msgctxt: menu)" to "", "Save" to "Enregistrer"), values(text))
    }

    private fun rewritten(text: String, key: Int, value: String): String {
        val entry = PoTranslationTree.editableEntries(text)[key]
        return entry.rewrite(text, value).fold(text) { result, (span, replacement) ->
            result.replaceRange(span.start, span.end, replacement)
        }
    }

    @Test
    fun `writing a fuzzy entry drops its flag and previous text, other flags kept`() {
        val text = "#: a.php:1\n#, fuzzy, php-format\n#| msgid \"Old\"\nmsgid \"Hello\"\nmsgstr \"\"\n\"Bon\"\n\"jour\"\n\nmsgid \"Bye\"\nmsgstr \"Salut\"\n"

        assertEquals("Bonjour", PoTranslationTree.editableEntries(text).first().value)
        assertEquals(
            "#: a.php:1\n#, php-format\nmsgid \"Hello\"\nmsgstr \"Dit \\\"salut\\\"\\n\"\n\nmsgid \"Bye\"\nmsgstr \"Salut\"\n",
            rewritten(text, 0, "Dit \"salut\"\n"),
        )
    }

    @Test
    fun `a flag line holding fuzzy alone is removed, an entry without it is only rewritten`() {
        val text = "#, fuzzy\nmsgid \"a\"\nmsgstr \"x\"\n\n#| msgid \"kept\"\nmsgid \"b\"\nmsgstr \"y\""

        assertEquals("msgid \"a\"\nmsgstr \"z\"\n\n#| msgid \"kept\"\nmsgid \"b\"\nmsgstr \"y\"", rewritten(text, 0, "z"))
        assertEquals("#, fuzzy\nmsgid \"a\"\nmsgstr \"x\"\n\n#| msgid \"kept\"\nmsgid \"b\"\nmsgstr \"z\"", rewritten(text, 1, "z"))
    }

    @Test
    fun `accepting a draft drops its flag and previous text, its msgstr untouched`() {
        val text = "#, fuzzy, php-format\n#| msgid \"Helo\"\nmsgid \"hello\"\nmsgstr \"\"\n\"Bon\"\n\"jour\"\n"

        val accepted = PoTranslationTree.editableEntries(text).single().accept(text)
            .fold(text) { result, (span, replacement) -> result.replaceRange(span.start, span.end, replacement) }

        assertEquals("#, php-format\nmsgid \"hello\"\nmsgstr \"\"\n\"Bon\"\n\"jour\"\n", accepted)
        assertEquals(emptyList<Any>(), PoTranslationTree.editableEntries(accepted).single().accept(accepted))
    }

    @Test
    fun `a plural entry is not rewritten`() {
        val text = "msgid \"one\"\nmsgid_plural \"many\"\nmsgstr[0] \"un\"\nmsgstr[1] \"des\""

        assertEquals(text, rewritten(text, 0, "z"))
    }

    @Test
    fun `a fuzzy reference entry costs the other locales nothing`() {
        val reference = values("#, fuzzy\nmsgid \"hello\"\nmsgstr \"Hello {name}\"")
        val translated = values("msgid \"hello\"\nmsgstr \"Bonjour {name}\"")
        val translations = mapOf("hello" to mapOf("en" to reference.single().second!!, "fr" to translated.single().second!!))

        val french = LocaleCheck.run(translations, "en").single { it.locale == "fr" }
        assertEquals(0, french.count)
        assertEquals(emptyList<ValueProblem>(), ValueCheck.run(translations, "en").getValue("fr"))
    }

    @Test
    fun `text that is no catalogue gives no tree`() {
        assertNull(PoTranslationTree.parse("{\"hello\": \"world\"}"))
        assertNull(PoTranslationTree.parse("msgid Hello"))
    }
}
