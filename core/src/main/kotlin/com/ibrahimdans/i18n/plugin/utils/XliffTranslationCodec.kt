package com.ibrahimdans.i18n.plugin.utils

import org.w3c.dom.Element
import org.w3c.dom.Text
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure XLIFF codec, writing 1.2 and reading 1.2 and 2.x, for translation export/import — the format CAT tools (Trados, memoQ,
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
 * In a 2.x document a `<unit id="key">` holds its text in `<segment>` and `<ignorable>` parts, and
 * the codes of the original text apart, in `<originalData>`: both are put back together. A unit
 * with a segment left to translate, or a code whose text the file does not tell, stays empty, so
 * that a truncated text is never imported.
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
    fun parse(text: String): List<List<String>> = parse(InputSource(StringReader(text)))

    /** [parse] of a file, read in the encoding its XML declaration names. */
    fun parse(bytes: ByteArray): List<List<String>> = parse(InputSource(ByteArrayInputStream(bytes)))

    private fun parse(input: InputSource): List<List<String>> {
        val document = try {
            builderFactory().newDocumentBuilder()
                .apply { setErrorHandler(SilentErrorHandler) }
                .parse(input)
        } catch (e: SAXException) {
            throw IllegalArgumentException(CoreMessages.message("xliff.error.malformed", e.message ?: ""), e)
        } catch (e: IOException) {
            // Bytes that are not in the declared encoding.
            throw IllegalArgumentException(CoreMessages.message("xliff.error.malformed", e.message ?: ""), e)
        }
        val values = linkedMapOf<String, MutableMap<String, String>>()
        val locales = linkedSetOf<String>()
        fun add(locale: String, unit: Element, target: String) {
            val key = unit.getAttribute("id").takeIf { it.isNotBlank() } ?: return
            values.getOrPut(key) { linkedMapOf() }[locale] = target
        }

        val root = document.documentElement
        if (root.getAttribute("version").startsWith("2")) {
            val locale = root.getAttribute("trgLang")
            if (locale.isNotBlank()) for (unit in elements(root, "unit")) {
                locales += locale
                add(locale, unit, targetOfParts(unit))
            }
        } else {
            for (file in elements(root, "file")) {
                val locale = file.getAttribute("target-language").takeIf { it.isNotBlank() } ?: continue
                locales += locale
                for (unit in elements(file, "trans-unit")) {
                    add(locale, unit, firstChild(unit, "target")?.let { textOf(it, data = null) }.orEmpty())
                }
            }
        }
        require(values.isNotEmpty()) { CoreMessages.message("xliff.error.no.unit") }
        val header = listOf(CsvTranslationCodec.KEY_COLUMN) + locales
        return listOf(header) + values.map { (key, byLocale) -> listOf(key) + locales.map { byLocale[it].orEmpty() } }
    }

    /**
     * The target of a 2.x unit: its parts in order, a part moved by the translation saying where it
     * goes (`order`). Empty while a segment has no translation; an ignorable part without a target
     * keeps its source, as the specification says.
     */
    private fun targetOfParts(unit: Element): String {
        val data = firstChild(unit, "originalData")?.let { elements(it, "data") }.orEmpty()
            .associate { it.getAttribute("id") to textOf(it, data = null).orEmpty() }
        val parts = childElements(unit).filter { nameOf(it) == "segment" || nameOf(it) == "ignorable" }
        val texts = parts.mapIndexed { index, part ->
            val source = firstChild(part, "source")
            val target = firstChild(part, "target")
            val written = target ?: source?.takeIf { nameOf(part) == "ignorable" } ?: return ""
            val text = textOf(written, data) ?: return ""
            if (text.isEmpty() && !source?.textContent.isNullOrEmpty()) return ""
            (target?.getAttribute("order")?.toIntOrNull() ?: (index + 1)) to text
        }
        return texts.sortedBy { it.first }.joinToString("") { it.second }
    }

    /**
     * The text of [element] and of the inline markup inside it, the characters [encode] set apart
     * put back. [data] holds the original codes of a 2.x unit by id, and is null where the markup
     * carries its code itself. Null when a code's text is not told.
     */
    private fun textOf(element: Element, data: Map<String, String>?): String? {
        val text = StringBuilder()
        var node = element.firstChild
        while (node != null) {
            when (val child = node) {
                is Text -> text.append(child.data)
                is Element -> text.append(inlineText(child, data) ?: return null)
            }
            node = node.nextSibling
        }
        return text.toString()
    }

    private fun inlineText(code: Element, data: Map<String, String>?): String? {
        val name = nameOf(code)
        if (name == "cp") return codePoint(code.getAttribute("hex"))
        val type = code.getAttribute("ctype")
        if (type.startsWith(CODE_POINT)) return codePoint(type.removePrefix(CODE_POINT))
        if (data == null) return textOf(code, data = null)

        fun original(ref: String, equivalent: String): String? =
            data[code.getAttribute(ref)] ?: code.getAttribute(equivalent).takeIf { it.isNotEmpty() }
        return when (name) {
            "ph", "sc", "ec" -> original("dataRef", "equiv")
            "pc" -> {
                val start = original("dataRefStart", "equivStart") ?: return null
                val content = textOf(code, data) ?: return null
                val end = original("dataRefEnd", "equivEnd") ?: return null
                start + content + end
            }
            else -> textOf(code, data)
        }
    }

    private fun codePoint(hex: String): String? =
        hex.toIntOrNull(16)?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }

    private fun nameOf(element: Element): String = element.localName ?: element.nodeName

    /** The elements called [name] anywhere under [parent], whatever their namespace. */
    private fun elements(parent: Element, name: String): List<Element> {
        val found = parent.getElementsByTagNameNS("*", name)
        return List(found.length) { found.item(it) as Element }
    }

    private fun childElements(parent: Element): List<Element> =
        generateSequence(parent.firstChild) { it.nextSibling }.filterIsInstance<Element>().toList()

    private fun firstChild(parent: Element, localName: String): Element? =
        childElements(parent).firstOrNull { nameOf(it) == localName }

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
