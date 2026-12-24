package com.ibrahimdans.i18n.plugin.utils

import org.w3c.dom.Element
import org.w3c.dom.Text
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure XLIFF 1.2 codec for translation export/import — the format CAT tools (Trados, memoQ,
 * Phrase, Crowdin's manual import) read, where [CsvTranslationCodec] is a format of our own.
 *
 * One document per reference → target pair: a `<file>` whose `<trans-unit id="key">` holds the
 * reference value as `<source>` and the target value as `<target>`, marked
 * `state="needs-translation"` when empty. A plural form is a key of its own, so it is a unit of its
 * own. Values are text: `<b>` in a value is escaped, never written as XML markup. A control
 * character, which XML 1.0 cannot hold even escaped, travels as an empty `<x/>` a CAT tool keeps.
 *
 * Parsing yields the same records as [CsvTranslationCodec.parse] — a `key` header, one column per
 * target language — so the import plan ([CsvTranslationCodec.computeImportPlan]) is shared. It
 * reads what another tool wrote back: unknown attributes and elements are ignored, and the text of
 * inline markup inside a `<target>` is kept. External entities and DTDs are refused.
 *
 * No IntelliJ dependency on purpose — everything here is unit-testable.
 */
object XliffTranslationCodec {

    /** The extensions an XLIFF file is recognised by. */
    val EXTENSIONS = setOf("xlf", "xliff")

    private const val NEEDS_TRANSLATION = "needs-translation"

    /** The `ctype` of the `<x/>` standing for a character XML cannot hold, followed by its code in hexadecimal. */
    private const val CODE_POINT = "x-cp-"

    // ── Encoding ──────────────────────────────────────────────────────────────

    /**
     * Encodes the keys of [translations] (key → locale → value) that have a value in
     * [sourceLocale], with their value in [targetLocale]. Units are sorted by key for stable diffs.
     *
     * @throws IllegalArgumentException when a key holds a character XML cannot write.
     */
    fun encode(sourceLocale: String, targetLocale: String, translations: Map<String, Map<String, String>>): String =
        buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
            append("""<xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">""").append('\n')
            append("""  <file original="translations" datatype="plaintext" """)
            append("""source-language="${attribute(sourceLocale)}" target-language="${attribute(targetLocale)}" """)
            // Without it a CAT tool may collapse the runs of spaces and the line breaks of a value.
            append("""xml:space="preserve">""").append('\n')
            append("    <body>\n")
            for (key in translations.keys.sorted()) {
                val source = translations[key]?.get(sourceLocale)?.takeIf { it.isNotEmpty() } ?: continue
                val target = translations[key]?.get(targetLocale).orEmpty()
                append("""      <trans-unit id="${attribute(key)}">""").append('\n')
                append("        <source>").append(content(source)).append("</source>\n")
                if (target.isEmpty()) append("""        <target state="$NEEDS_TRANSLATION"></target>""").append('\n')
                else append("        <target>").append(content(target)).append("</target>\n")
                append("      </trans-unit>\n")
            }
            append("    </body>\n")
            append("  </file>\n")
            append("</xliff>\n")
        }

    /** [text] as element content, each character XML cannot hold as an `<x/>`. */
    private fun content(text: String): String {
        var codes = 0
        return escape(text) { """<x id="${++codes}" ctype="$CODE_POINT${it.toString(16)}"/>""" }
    }

    /**
     * [text] as an attribute value: written as is, XML parsing would read a line break or a tab
     * back as a space. An attribute holds no element, so a character XML cannot hold is refused.
     */
    private fun attribute(text: String): String =
        escape(text) {
            val shown = text.map { if (it.isISOControl()) '?' else it }.joinToString("")
            throw IllegalArgumentException(CoreMessages.message("xliff.error.key.unwritable", shown))
        }.replace("\n", "&#10;").replace("\t", "&#9;")

    /**
     * Escapes [text] for XML, [unwritable] giving what stands for a character XML 1.0 has no room
     * for. `\r` becomes a character reference: written as is, XML parsing would read `\r\n` and a
     * lone `\r` back as `\n`, and the import would then see a changed value.
     */
    private fun escape(text: String, unwritable: (Int) -> String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            when {
                c == '&'.code -> append("&amp;")
                c == '<'.code -> append("&lt;")
                c == '>'.code -> append("&gt;")
                c == '"'.code -> append("&quot;")
                c == '\''.code -> append("&apos;")
                c == '\r'.code -> append("&#13;")
                !isXmlChar(c) -> append(unwritable(c))
                else -> appendCodePoint(c)
            }
        }
    }

    private fun isXmlChar(c: Int): Boolean =
        c == 0x9 || c == 0xA || c == 0xD || c in 0x20..0xD7FF || c in 0xE000..0xFFFD || c >= 0x10000

    // ── Parsing ───────────────────────────────────────────────────────────────

    /**
     * Parses XLIFF [text] into CSV-shaped records: `key` then one column per target language,
     * then one row per unit id. A unit without a `<target>`, or an empty one, leaves its cell
     * empty — "no change" for the import plan.
     *
     * @throws IllegalArgumentException when the text is not well-formed XML, or holds no unit.
     */
    fun parse(text: String): List<List<String>> {
        val document = try {
            builderFactory().newDocumentBuilder()
                .apply { setErrorHandler(SilentErrorHandler) }
                .parse(InputSource(StringReader(text)))
        } catch (e: SAXException) {
            throw IllegalArgumentException(CoreMessages.message("xliff.error.malformed", e.message ?: ""), e)
        }
        val values = linkedMapOf<String, MutableMap<String, String>>()
        val locales = linkedSetOf<String>()
        val files = document.getElementsByTagNameNS("*", "file")
        for (i in 0 until files.length) {
            val file = files.item(i) as Element
            val locale = file.getAttribute("target-language").takeIf { it.isNotBlank() } ?: continue
            locales += locale
            val units = file.getElementsByTagNameNS("*", "trans-unit")
            for (j in 0 until units.length) {
                val unit = units.item(j) as Element
                val key = unit.getAttribute("id").takeIf { it.isNotBlank() } ?: continue
                val target = firstChild(unit, "target")?.let(::textOf).orEmpty()
                values.getOrPut(key) { linkedMapOf() }[locale] = target
            }
        }
        require(values.isNotEmpty()) { CoreMessages.message("xliff.error.no.unit") }
        val header = listOf(CsvTranslationCodec.KEY_COLUMN) + locales
        return listOf(header) + values.map { (key, byLocale) -> listOf(key) + locales.map { byLocale[it].orEmpty() } }
    }

    /** The text of [element] and of the inline markup inside it, the characters [encode] set apart put back. */
    private fun textOf(element: Element): String = buildString {
        var node = element.firstChild
        while (node != null) {
            when (val child = node) {
                is Text -> append(child.data)
                is Element -> append(inlineText(child))
            }
            node = node.nextSibling
        }
    }

    private fun inlineText(code: Element): String {
        val type = code.getAttribute("ctype")
        return if (type.startsWith(CODE_POINT)) codePoint(type.removePrefix(CODE_POINT)).orEmpty() else textOf(code)
    }

    private fun codePoint(hex: String): String? =
        hex.toIntOrNull(16)?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }

    private fun firstChild(parent: Element, localName: String): Element? {
        var node = parent.firstChild
        while (node != null) {
            if (node is Element && (node.localName ?: node.nodeName) == localName) return node
            node = node.nextSibling
        }
        return null
    }

    /** Turns every parse problem into the exception [parse] reports, instead of printing it. */
    private object SilentErrorHandler : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException): Unit = throw exception
        override fun fatalError(exception: SAXParseException): Unit = throw exception
    }

    /** A namespace-aware parser that refuses DTDs and external entities (XXE). */
    private fun builderFactory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }
}
