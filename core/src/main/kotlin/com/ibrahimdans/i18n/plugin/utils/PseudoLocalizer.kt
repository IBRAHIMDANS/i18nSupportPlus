package com.ibrahimdans.i18n.plugin.utils

/**
 * Turns a message into its pseudo-localized form: `Settings` → `[Šéţţîñĝš ···]`.
 *
 * Run in the application, a pseudo-locale shows at a glance what was never extracted (it stays in
 * plain text) and what overflows its box (the text is about 30 % longer, as German or French
 * often are). Brackets show where a message is cut.
 *
 * Only the text a user reads changes. A variable, a tag or a format specifier is kept as is, so
 * the message still interpolates: `{{name}}`, `{{- name}}`, `%{name}`, `{name}`, `%s` / `%1$s` /
 * `%.2f`, Symfony's `%name%`, Laravel's `:name` ([MessagePlaceholders]), `<1>…</1>`, `<br/>`, HTML
 * entities. In an ICU block — `{count, plural, one {# item} other {# items}}` — the argument, the
 * keywords and the selectors are kept and only the text of each branch is accented.
 *
 * A reference to another key is kept too, so the nested text still shows: i18next nesting with its
 * default prefix and suffix — `$t(common:save)`, `$t(key, { "count": {{count}} })` — and vue-i18n
 * linked messages — `@:common.save`, `@.lower:key`, `@:{'key'}`, and vue-i18n 8's `@:(key)`. A
 * custom `nestingPrefix` / `nestingSuffix` is not known here: such a reference is accented as text.
 * A brace ICU quotes (`Type '{' to open`) is text, kept with its quotes. An `@` not followed by `:` or `.modifier:` (`user@example.com`) is text.
 *
 * [Style.RIGHT_TO_LEFT] shows the other half, the layout of an Arabic or Hebrew version: the letters
 * stay readable but run from right to left, word by word, as Android's and Chrome's `ar-XB` does.
 *
 * Deterministic: the same message always gives the same result, so regenerating an unchanged file
 * changes nothing.
 */
object PseudoLocalizer {

    /** What is done to the text a user reads. */
    enum class Style {
        /** Accented, and about 30 % longer. */
        ACCENTED,

        /** Each word shown from right to left by Unicode marks, its letters and length unchanged. */
        RIGHT_TO_LEFT,
    }

    /** Languages written from right to left: a pseudo-locale of one of them (`ar-XB`) is mirrored, not accented. */
    private val RIGHT_TO_LEFT_LANGUAGES = setOf("ar", "fa", "he", "iw", "ps", "ur", "yi")

    /** The style the pseudo-locale [locale] is written in, told by its language. */
    fun styleOf(locale: String): Style =
        if (locale.lowercase().split('-', '_').first() in RIGHT_TO_LEFT_LANGUAGES) Style.RIGHT_TO_LEFT else Style.ACCENTED

    /** A right-to-left mark then an override, and what closes them: neutral characters around the word follow it. */
    private const val RTL_START = "\u200F\u202E"
    private const val RTL_END = "\u202C\u200F"

    private val WORD = Regex("""\p{L}[\p{L}\p{M}\p{N}]*""")

    /** One `·` for every [PADDING_RATIO] letters of text, rounded up. */
    private const val PADDING_RATIO = 0.3

    private val ICU_TYPES = setOf("plural", "select", "selectordinal")

    /**
     * Placeholders, tags, entities, format specifiers and vue-i18n linked references outside braces:
     * kept verbatim. A linked key ends where vue-i18n's tokenizer ends it — at a space, `{`, `@`, `|`,
     * `(` or `)` — and the `{…}` of `@:{'key'}` is kept as any brace group.
     */
    private val PROTECTED = (
        MessagePlaceholders.UNBRACED + """|%\{[^{}]*}|%(?:\d+\$)?[sdif]|</?[A-Za-z0-9_.-]+(?:\s[^<>]*?)?\s*/?>|&#?\w+;""" +
            """|@(?:\.[\w$-]+)?:(?:\([^()]*\)|[^\s{}@|()]+)?"""
        ).toPattern()

    /** i18next's default nesting prefix; the reference runs to its matching `)`. */
    private const val NESTING_PREFIX = "\$t("

    private val ACCENTS: Map<Char, Char> = (
        "abcdefghijklmnopqrstuvwxyz".zip("áƀçđéƒĝĥîĵķļɱñöþǫŕšţûṽŵẋýž") +
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ".zip("ÅƁÇĐÉƑĜĤÎĴĶĻṀÑÖÞǪŔŠŢÛṼŴẊÝŽ")
        ).toMap()

    /** [message] pseudo-localized; an empty or blank message is returned as is. */
    fun localize(message: String, style: Style = Style.ACCENTED): String {
        if (message.isBlank()) return message
        if (style == Style.RIGHT_TO_LEFT) return message(message, ::rightToLeft)
        val counter = LetterCounter()
        val body = message(message) { accent(it, counter) }
        val padding = "·".repeat(maxOf(1, Math.ceil(counter.letters * PADDING_RATIO).toInt()))
        return "[$body $padding]"
    }

    private class LetterCounter {
        var letters = 0
    }

    /** [text] with its readable parts passed through [transform] and every brace group handled by [braces]. */
    private fun message(text: String, transform: (String) -> String): String {
        val out = StringBuilder()
        val quotes = MessagePlaceholders.quotesBraces(text)
        var index = 0
        while (index < text.length) {
            val quoted = if (quotes) quotedRun(text, index) else null
            if (quoted != null && quoted.first == index) {
                out.append(text, index, quoted.last + 1)
                index = quoted.last + 1
                continue
            }
            if (text.startsWith(NESTING_PREFIX, index)) {
                val end = nestingEnd(text, index)
                if (end >= 0) {
                    out.append(text, index, end + 1)
                    index = end + 1
                    continue
                }
            }
            if (text[index] == '{') {
                val end = MessagePlaceholders.matchingBrace(text, index, text.length)
                if (end < 0) {
                    out.append(text, index, text.length)
                    break
                }
                out.append(braces(text.substring(index, end + 1), transform))
                index = end + 1
                continue
            }
            // From index + 1: a `$t(` at index was either kept above or is never closed, then text.
            val next = listOf(text.indexOf('{', index), text.indexOf(NESTING_PREFIX, index + 1), quoted?.first ?: -1)
                .filter { it >= 0 }.minOrNull() ?: text.length
            out.append(plain(text, index, next, transform))
            index = next
        }
        return out.toString()
    }

    /**
     * A `{…}` group: a variable (`{name}`, `{{name}}`, `{amount, number}`) is kept; an ICU
     * `plural` / `select` / `selectordinal` keeps its argument and selectors, its branches
     * being messages of their own.
     */
    private fun braces(group: String, transform: (String) -> String): String {
        val inner = group.substring(1, group.length - 1)
        val parts = topLevelSplit(inner, limit = 3)
        if (parts.size < 3 || parts[1].trim() !in ICU_TYPES) return group
        val branches = StringBuilder()
        var index = 0
        val rest = parts[2]
        while (index < rest.length) {
            val open = rest.indexOf('{', index)
            if (open < 0) {
                branches.append(rest, index, rest.length)
                break
            }
            val close = MessagePlaceholders.matchingBrace(rest, open, rest.length)
            if (close < 0) return group
            branches.append(rest, index, open + 1)
            branches.append(message(rest.substring(open + 1, close), transform))
            branches.append('}')
            index = close + 1
        }
        return "{${parts[0]},${parts[1]},$branches}"
    }

    /** [text] from [start] to [end], outside any brace: passed through [transform], protected tokens kept. */
    private fun plain(text: String, start: Int, end: Int, transform: (String) -> String): String {
        val out = StringBuilder()
        var index = start
        // Transparent bounds: whether a token is one depends on the brace just before or after the stretch.
        val token = PROTECTED.matcher(text).region(start, end).useTransparentBounds(true)
        while (token.find()) {
            out.append(transform(text.substring(index, token.start())))
            out.append(token.group())
            index = token.end()
        }
        out.append(transform(text.substring(index, end)))
        return out.toString()
    }

    private fun rightToLeft(text: String): String = WORD.replace(text) { RTL_START + it.value + RTL_END }

    private fun accent(text: String, counter: LetterCounter): String =
        text.map { char ->
            if (char.isLetter()) counter.letters++
            ACCENTS[char] ?: char
        }.joinToString("")

    /**
     * The index of the `)` closing the `$t(` at [start], or -1 when it is never closed. A `)` inside
     * the options' braces or a JSON string does not count.
     */
    private fun nestingEnd(text: String, start: Int): Int {
        var braces = 0
        var quoted = false
        var index = start + NESTING_PREFIX.length
        while (index < text.length) {
            val char = text[index]
            when {
                quoted -> if (char == '\\') index++ else if (char == '"') quoted = false
                char == '"' -> quoted = true
                char == '{' -> braces++
                char == '}' -> braces--
                char == ')' && braces == 0 -> return index
            }
            index++
        }
        return -1
    }

    /** The next run ICU quotes at or after [from], such as `'{'`, its quotes included; null when there is none. */
    private fun quotedRun(text: String, from: Int): IntRange? {
        var index = text.indexOf('\'', from)
        while (index >= 0) {
            val end = IcuMessageRenderer.readQuoted(text, index, text.length, null)
            val closed = end - index > 2 && text[end - 1] == '\''
            if (closed) return index until end
            // `''`, or an apostrophe quoting nothing.
            index = text.indexOf('\'', if (end - index == 2) end else index + 1)
        }
        return null
    }

    /** [text] split on its commas outside braces, into at most [limit] parts. */
    private fun topLevelSplit(text: String, limit: Int): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        for ((index, char) in text.withIndex()) {
            when (char) {
                '{' -> depth++
                '}' -> depth--
                ',' -> if (depth == 0 && parts.size < limit - 1) {
                    parts += text.substring(start, index)
                    start = index + 1
                }
            }
        }
        parts += text.substring(start)
        return parts
    }
}
