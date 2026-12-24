package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.utils.IcuMessageRenderer
import com.ibrahimdans.i18n.plugin.utils.MessagePlaceholders

/**
 * This translation with the whitespace [source] starts and ends with in place of its own: `"Price: "` is
 * joined to an amount, and an engine drops the space or adds a line break. A blank one stays as it is.
 */
internal fun String.withEdgesOf(source: String): String =
    if (isBlank()) this
    else source.takeWhile { it.isWhitespace() } + trim() + source.takeLastWhile { it.isWhitespace() }

/**
 * Hides what a translation engine must not touch — variables, markup tags, ICU syntax — behind
 * neutral `<x id="N"/>` tags, and puts it back afterwards.
 *
 * An engine translates or moves `{{name}}`, `%s` or `<0>`: the message then breaks at runtime. DeepL
 * keeps XML tags in place with `tag_handling=xml`, and an LLM copies them when asked to, so each
 * protected piece becomes one such tag, numbered in order.
 *
 * - **Variables** are those [MessagePlaceholders.protectedRanges] recognises (`{{x}}`, `%{x}`, `{x}`,
 *   `%s`, `%.2f`, `%name%`, `:name`), plus `#` inside a plural branch. A translation may move them.
 * - **Markup** (`<0>`, `</0>`, `<b>`, `<br/>`) is masked tag by tag, the text between them left to
 *   translate. The tags must still nest correctly once restored.
 * - **ICU blocks** (`{count, plural, one {# item} other {# items}}`) keep their branch text
 *   translatable: only the syntax is masked — `{count, plural,`, `one {`, each `}`. Those pieces
 *   must come back in their original order, or the block no longer parses.
 * - **Line breaks** only when asked: an engine told the text is HTML may read one as a space.
 *
 * Pure: no platform, no network.
 */
object PlaceholderMask {

    /** What a protected piece is, which decides what the translation may do with it. */
    enum class Kind { VARIABLE, MARKUP, ICU, LINE_BREAK }

    data class Token(val kind: Kind, val original: String)

    /** [text] with every protected piece replaced by `<x id="N"/>`, N indexing [tokens]. */
    data class Masked(val text: String, val tokens: List<Token>)

    /** Why a translation was refused. */
    enum class Rejection {
        /** A tag of the masked text is absent. */
        MISSING,

        /** A tag appears more than once. */
        DUPLICATED,

        /** A tag that was never sent appears. */
        UNKNOWN,

        /** The ICU syntax pieces came back in another order. */
        ICU_REORDERED,

        /** The markup tags no longer nest. */
        MARKUP_BROKEN
    }

    sealed interface Unmasked {
        data class Restored(val text: String) : Unmasked
        data class Rejected(val reason: Rejection) : Unmasked
    }

    private val ICU_HEADER = Regex("""^\{\s*[\w.]+\s*,\s*(plural|select|selectordinal)\s*,""")
    private val ICU_SELECTOR = Regex("""\s*(=\d+|[\w-]+|offset:\d+\s+[\w=]+)\s*\{""")
    private val MARKUP = Regex("""</?[A-Za-z0-9][\w.-]*(\s[^<>]*)?/?>""")
    private val TAG = Regex("""<x\s+id\s*=\s*["']?(\d+)["']?\s*/?>(\s*</x>)?""")
    private val MARKUP_NAME = Regex("""^</?([A-Za-z0-9][\w.-]*)""")

    /** A line break or several, with the whitespace around: put back as one piece, whatever spaces the engine leaves there. */
    private val LINE_BREAK = Regex("""[\s\p{Z}]*[\r\n][\s\p{Z}]*""")

    /** [text] masked; its [lineBreaks] too for an engine that reads HTML, but for those at its ends, which [withEdgesOf] keeps. */
    fun mask(text: String, lineBreaks: Boolean = false): Masked {
        val tokens = mutableListOf<Token>()
        val out = StringBuilder()
        scan(text, 0, text.length, inPlural = false, tokens, out)
        if (!lineBreaks) return Masked(out.toString(), tokens)
        val masked = LINE_BREAK.replace(out.trim()) { found ->
            // The spaces keep the words of two lines apart for the engine.
            " <x id=\"${tokens.size}\"/> ".also { tokens.add(Token(Kind.LINE_BREAK, found.value)) }
        }
        return Masked(masked.withEdgesOf(out.toString()), tokens)
    }

    /** [text] with [transform] applied to each stretch a person reads, every protected piece left as it is, in place. */
    fun mapText(text: String, transform: (String) -> String): String {
        val masked = mask(text)
        val out = StringBuilder()
        var from = 0
        TAG.findAll(masked.text).forEach { tag ->
            out.append(transform(masked.text.substring(from, tag.range.first))).append(masked.tokens[tag.groupValues[1].toInt()].original)
            from = tag.range.last + 1
        }
        return out.append(transform(masked.text.substring(from))).toString()
    }

    /** Masks [text] from [start] to [end] into [out]; [inPlural] makes `#` a variable. */
    private fun scan(text: String, start: Int, end: Int, inPlural: Boolean, tokens: MutableList<Token>, out: StringBuilder) {
        // Ranges come relative to the slice: shifted back onto [text].
        val variables = MessagePlaceholders.protectedRanges(text.substring(start, end)).associate { it.first + start to it.last + start }
        var i = start
        while (i < end) {
            val c = text[i]
            if (c == '{') {
                val close = matchingBrace(text, i, end)
                val header = if (close > 0) ICU_HEADER.find(text.substring(i, close + 1)) else null
                if (header != null) {
                    i = icu(text, i, close, header.value, header.groupValues[1] == "plural", tokens, out)
                    continue
                }
            }
            val variable = variables[i]
            val markup = if (c == '<') MARKUP.matchAt(text, i)?.takeIf { it.range.last < end } else null
            when {
                variable != null -> { protect(Kind.VARIABLE, text.substring(i, variable + 1), tokens, out); i = variable + 1 }
                markup != null -> { protect(Kind.MARKUP, markup.value, tokens, out); i = markup.range.last + 1 }
                c == '#' && inPlural -> { protect(Kind.VARIABLE, "#", tokens, out); i++ }
                else -> { out.append(c); i++ }
            }
        }
    }

    /** Masks the ICU block from [open] to [close], its branches scanned as text; returns the index after it. */
    private fun icu(text: String, open: Int, close: Int, header: String, plural: Boolean, tokens: MutableList<Token>, out: StringBuilder): Int {
        protect(Kind.ICU, header, tokens, out)
        var i = open + header.length
        while (i < close) {
            val selector = ICU_SELECTOR.matchAt(text, i)
            if (selector == null) {
                // Not a branch: the block is malformed, keep the rest of it whole.
                protect(Kind.ICU, text.substring(i, close), tokens, out)
                i = close
                break
            }
            protect(Kind.ICU, selector.value, tokens, out)
            val branchOpen = selector.range.last
            val branchClose = matchingBrace(text, branchOpen, close)
            if (branchClose < 0) {
                protect(Kind.ICU, text.substring(branchOpen + 1, close), tokens, out)
                i = close
                break
            }
            scan(text, branchOpen + 1, branchClose, plural, tokens, out)
            protect(Kind.ICU, "}", tokens, out)
            i = branchClose + 1
            // Whitespace after the last branch belongs to the closing piece.
            if (text.substring(i, close).isBlank()) {
                protect(Kind.ICU, text.substring(i, close + 1), tokens, out)
                return close + 1
            }
        }
        protect(Kind.ICU, "}", tokens, out)
        return close + 1
    }

    /**
     * The index of the `}` closing the `{` at [open], before [end]; -1 when it does not close. ICU's quotes
     * are read only when the braces of [text] do not close without them: elsewhere an apostrophe is an elision.
     */
    private fun matchingBrace(text: String, open: Int, end: Int): Int {
        if ('\'' in text && !MessagePlaceholders.bracesClose(text)) {
            IcuMessageRenderer.matchingBrace(text, open, end)?.let { return it }
        }
        var depth = 0
        for (j in open until end) {
            when (text[j]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return j
            }
        }
        return -1
    }

    private fun protect(kind: Kind, original: String, tokens: MutableList<Token>, out: StringBuilder) {
        out.append("<x id=\"").append(tokens.size).append("\"/>")
        tokens.add(Token(kind, original))
    }

    /** [translated] with the tags of [masked] replaced by what they hid, or why it is refused. */
    fun unmask(translated: String, masked: Masked): Unmasked {
        val found = TAG.findAll(translated).toList()
        val ids = found.map { it.groupValues[1].toInt() }
        if (ids.any { it !in masked.tokens.indices }) return Unmasked.Rejected(Rejection.UNKNOWN)
        if (ids.size != ids.toSet().size) return Unmasked.Rejected(Rejection.DUPLICATED)
        if (ids.size != masked.tokens.size) return Unmasked.Rejected(Rejection.MISSING)
        val icu = ids.filter { masked.tokens[it].kind == Kind.ICU }
        if (icu != icu.sorted()) return Unmasked.Rejected(Rejection.ICU_REORDERED)
        val markup = ids.filter { masked.tokens[it].kind == Kind.MARKUP }.map { masked.tokens[it].original }
        if (!nests(markup)) return Unmasked.Rejected(Rejection.MARKUP_BROKEN)
        return Unmasked.Restored(restored(translated, found, masked.tokens))
    }

    /** [translated] with its [tags] replaced by what [tokens] hid; a line break takes the place of the spaces around its tag. */
    private fun restored(translated: String, tags: List<MatchResult>, tokens: List<Token>): String {
        val out = StringBuilder()
        var from = 0
        var afterBreak = false
        for (tag in tags) {
            val token = tokens[tag.groupValues[1].toInt()]
            val isBreak = token.kind == Kind.LINE_BREAK
            var text = translated.substring(from, tag.range.first)
            if (afterBreak) text = text.trimStart()
            if (isBreak) text = text.trimEnd()
            out.append(text).append(token.original)
            from = tag.range.last + 1
            afterBreak = isBreak
        }
        val rest = translated.substring(from)
        return out.append(if (afterBreak) rest.trimStart() else rest).toString()
    }

    /**
     * Whether [translation], written in clear rather than masked, keeps what [source] protects: the
     * same variables, tags and ICU pieces, as many times each, its tags still nesting. A variable may
     * move; it may not be dropped, doubled or renamed.
     */
    fun samePlaceholders(source: String, translation: String): Boolean {
        if (!MessagePlaceholders.keepsLaravelVariables(source, translation)) return false
        val expected = mask(source).tokens.filterNot(::isLaravel)
        val found = mask(translation).tokens.filterNot(::isLaravel)
        if (expected.groupingBy { it }.eachCount() != found.groupingBy { it }.eachCount()) return false
        return nests(found.filter { it.kind == Kind.MARKUP }.map { it.original })
    }

    private fun isLaravel(token: Token): Boolean = token.kind == Kind.VARIABLE && MessagePlaceholders.isLaravel(token.original)

    /** Whether the [tags], in order, open and close as a well-formed tree. */
    private fun nests(tags: List<String>): Boolean {
        val open = ArrayDeque<String>()
        for (tag in tags) {
            val name = MARKUP_NAME.find(tag)?.groupValues?.get(1) ?: return false
            when {
                tag.endsWith("/>") -> Unit
                tag.startsWith("</") -> if (open.removeLastOrNull() != name) return false
                else -> open.addLast(name)
            }
        }
        return open.isEmpty()
    }
}
