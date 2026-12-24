package com.ibrahimdans.i18n.plugin.format

import com.ibrahimdans.i18n.plugin.utils.TextSpan

/**
 * A gettext catalogue (`.po`, `.pot`) read without the PSI: a flat tree, one leaf per entry, its
 * `msgid` the key and its `msgstr` the value — the plugin's `PlainObjectTextTree` reads the same keys.
 *
 * - The header (`msgid ""`) is no key; comments and obsolete entries (`#~`) are skipped.
 * - A `#, fuzzy` entry is a translation to review, which gettext does not use: it keeps its key,
 *   with an empty value.
 * - An entry with a `msgctxt` is another key than the same `msgid` without one, as gettext reads it:
 *   it is spelled `msgid (msgctxt: context)`.
 * - A plural entry (`msgid_plural`, `msgstr[0]`, `msgstr[1]`…) is one key; its value is empty when
 *   any of its forms is, so a form left to translate is reported as an empty value.
 */
class PoTranslationTree private constructor(node: ParsedNode, children: List<PoTranslationTree>?) : ParsedNodeTree(node, children) {

    companion object {

        /** The tree of [text]; null when a line is neither a comment, a keyword line nor a string continuing one. */
        fun parse(text: String): PoTranslationTree? {
            val entries = read(text) ?: return null
            return PoTranslationTree(ParsedNode(null, null, null, TextSpan(0, text.length)), entries.mapNotNull { it.toLeaf() })
        }

        /** The entries of [text] as an editor writes them, the header left out; none for a text [parse] refuses. */
        fun editableEntries(text: String): List<PoEntry> = read(text)?.mapNotNull { it.toEditable() }.orEmpty()

        private fun read(text: String): List<Entry>? {
            val entries = mutableListOf<Entry>()
            var entry = Entry()
            var field: Field? = null
            var offset = 0
            // Read on a comment line, ahead of the entry it flags.
            var fuzzy = false
            val flagLines = mutableListOf<TextSpan>()
            val previousLines = mutableListOf<TextSpan>()
            for (rawLine in text.split('\n')) {
                val lineStart = offset
                offset += rawLine.length + 1
                val line = rawLine.trimEnd('\r').trim()
                val indent = rawLine.length - rawLine.trimStart().length
                val lineEnd = lineStart + rawLine.trimEnd('\r').length
                // With its line break, so that removing the line leaves no blank one.
                val wholeLine = TextSpan(lineStart, minOf(offset, text.length))
                when {
                    line.startsWith("#,") -> if (isFuzzyFlags(line)) {
                        fuzzy = true
                        flagLines += wholeLine
                    }
                    line.startsWith("#|") -> previousLines += wholeLine
                    // The flags read so far were an obsolete entry's.
                    line.startsWith("#~") -> {
                        fuzzy = false
                        flagLines.clear()
                        previousLines.clear()
                    }
                    line.isEmpty() || line.startsWith("#") -> continue
                    line.startsWith("\"") -> {
                        val string = readString(line) ?: return null
                        field?.append(string) ?: return null
                        if (field in entry.values) entry.end = lineEnd
                    }
                    else -> {
                        val keyword = line.takeWhile { !it.isWhitespace() }
                        val string = readString(line.drop(keyword.length).trim()) ?: return null
                        // A msgctxt or msgid after a msgstr starts the next entry, with or without a blank line between.
                        if ((keyword == "msgctxt" || keyword == "msgid") && entry.hasValue()) {
                            entries += entry
                            entry = Entry()
                        }
                        if (keyword == "msgctxt" || keyword == "msgid") {
                            entry.fuzzy = entry.fuzzy || fuzzy
                            entry.flagLines += flagLines
                            entry.previousLines += previousLines
                            entry.start = minOf(entry.start, lineStart)
                            fuzzy = false
                            flagLines.clear()
                            previousLines.clear()
                        }
                        val start = lineStart + indent + keyword.length + 1
                        field = Field(string, TextSpan(start, lineEnd))
                        when {
                            keyword == "msgctxt" -> entry.context = field
                            keyword == "msgid" -> entry.id = field
                            keyword == "msgid_plural" -> entry.plural = field
                            keyword == "msgstr" -> entry.values += field
                            PLURAL_FORM.matches(keyword) -> entry.values += field
                            else -> return null
                        }
                        if (field in entry.values) entry.end = lineEnd
                    }
                }
            }
            entries += entry
            return entries
        }

        private fun isFuzzyFlags(line: String): Boolean = line.drop(2).split(',').any { it.trim() == "fuzzy" }

        private val PLURAL_FORM = Regex("msgstr\\[\\d+]")

        /** The text of the C string [quoted], escapes decoded; null when it is not one. */
        private fun readString(quoted: String): String? {
            if (quoted.length < 2 || !quoted.startsWith('"') || !quoted.endsWith('"')) return null
            val result = StringBuilder()
            var i = 1
            while (i < quoted.length - 1) {
                val c = quoted[i]
                if (c == '\\' && i + 1 < quoted.length - 1) {
                    result.append(
                        when (val escaped = quoted[i + 1]) {
                            'n' -> '\n'
                            't' -> '\t'
                            'r' -> '\r'
                            else -> escaped
                        },
                    )
                    i += 2
                } else {
                    result.append(c)
                    i++
                }
            }
            return result.toString()
        }
    }

    /** One keyword's string, its continuation lines appended; [span] covers its first line's string. */
    private class Field(var text: String, val span: TextSpan) {
        fun append(more: String) {
            text += more
        }
    }

    private class Entry {
        var context: Field? = null
        var id: Field? = null
        var plural: Field? = null
        val values = mutableListOf<Field>()
        var fuzzy = false
        val flagLines = mutableListOf<TextSpan>()
        val previousLines = mutableListOf<TextSpan>()

        /** Offsets of its first keyword line and of the end of its `msgstr`. */
        var start = Int.MAX_VALUE
        var end = 0

        fun hasValue(): Boolean = values.isNotEmpty()

        /** The entry as an editor writes it; null when it is no key, or has no `msgstr`. */
        fun toEditable(): PoEntry? {
            if (toLeaf() == null || values.isEmpty()) return null
            return PoEntry(
                value = values.joinToString("\n") { it.text },
                fuzzy = fuzzy,
                plural = plural != null,
                span = TextSpan(start, end),
                msgstr = TextSpan(values.first().span.start, end),
                flagLines = flagLines,
                previousLines = previousLines,
            )
        }

        /** The entry as a leaf; null for the header, or for an entry without a msgid. */
        fun toLeaf(): PoTranslationTree? {
            val id = id ?: return null
            if (id.text.isEmpty() && context == null) return null
            val key = context?.let { "${id.text} (msgctxt: ${it.text})" } ?: id.text
            val value = if (fuzzy || values.any { it.text.isEmpty() }) "" else values.joinToString("\n") { it.text }
            return PoTranslationTree(ParsedNode(key, value, id.span, values.firstOrNull()?.span ?: id.span), null)
        }
    }
}

/**
 * An entry of a catalogue as an editor writes it, offsets in the text read. [value] is its `msgstr`,
 * escapes read and continuation lines joined, kept for a [fuzzy] entry: it is the draft to review.
 * [span] runs from its `msgid` (or `msgctxt`) line to the end of its `msgstr`.
 */
class PoEntry internal constructor(
    val value: String,
    val fuzzy: Boolean,
    val plural: Boolean,
    val span: TextSpan,
    private val msgstr: TextSpan,
    private val flagLines: List<TextSpan>,
    private val previousLines: List<TextSpan>,
) {
    /**
     * The replacements of [text] writing [newValue] as the translation, last first so that each keeps
     * the offsets of the next. A value written by hand is reviewed: the `fuzzy` flag goes, the other
     * flags stay, and the `#|` lines telling the previous source text go with it. None for a plural
     * entry, whose forms one text cannot fill.
     */
    fun rewrite(text: String, newValue: String): List<Pair<TextSpan, String>> {
        if (plural) return emptyList()
        return lastFirst(unflag(text) + (msgstr to "\"${escape(newValue)}\""))
    }

    /**
     * The replacements of [text] taking a fuzzy draft as it is, last first: its flag and `#|` lines go as
     * in [rewrite], its `msgstr` stays. None for an entry that is not fuzzy.
     */
    fun accept(text: String): List<Pair<TextSpan, String>> = lastFirst(unflag(text))

    private fun lastFirst(edits: List<Pair<TextSpan, String>>) = edits.sortedByDescending { it.first.start }

    private fun unflag(text: String): List<Pair<TextSpan, String>> {
        if (!fuzzy) return emptyList()
        val flags = flagLines.map { line ->
            val written = text.substring(line.start, line.end).trimEnd('\n', '\r')
            val kept = written.trim().removePrefix("#,").split(',').map { it.trim() }
                .filter { it.isNotEmpty() && it != "fuzzy" }
            if (kept.isEmpty()) line to ""
            else TextSpan(line.start, line.start + written.length) to "#, ${kept.joinToString(", ")}"
        }
        return flags + previousLines.map { it to "" }
    }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r")
}
