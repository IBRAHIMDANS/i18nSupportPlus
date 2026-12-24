package com.ibrahimdans.i18n.plugin.utils

/**
 * Message variables, in the shapes the plugin recognises: i18next's `{{count}}`, i18n-js'
 * `%{count}`, ICU / react-intl's `{name}`, Symfony's `%name%`, printf's `%s`, `%1$s`, `%.2f`,
 * `%@`, `%(count)d`, and Laravel's `:name`.
 *
 * No framework is known here, so each shape is only read where plain text cannot look like it:
 * `10:30`, `Note: text`, `http://host`, `50 %`, `100% sure` and `100% free and 50% off` hold none.
 */
object MessagePlaceholders {

    /**
     * Symfony's `%name%`. The name has two characters or more, `%d%` being a printf variable before a
     * percent sign, and no letter follows it: `%dx%d` holds two printf variables.
     */
    internal const val SYMFONY = """(?<!\d)%[A-Za-z_]\w+(?:[.-]\w+)*%(?![\w{])"""

    /**
     * printf's. The space flag is left out: `100% sure` would hold a `% s`. `%s`, `%d` and `%@` are read
     * wherever they stand; the other conversions want an argument name, a position or a precision
     * before them, or no letter after: `100%free` holds no `%f`.
     */
    private const val PRINTF =
        """%(?:(?:\(\w+\)|\d+\$)[-+#]?\d*(?:\.\d+)?|[-+#]?\d*\.\d+)(?:ll|[hlqz])?[sdiufegxXoc@]""" +
            """|%[0-9]*\$?[sd@]""" +
            """|%[-+#]?\d*(?:ll|[hlqz])?[sdiufegxXoc](?!\p{IsLatin})"""

    /**
     * Laravel's `:name`: two characters or more, so that `:D` is a smiley, and nothing before the colon
     * that makes it punctuation (`Note:text`), a time, vue-i18n's `@:key` or a `{host}:port`.
     */
    private const val LARAVEL = """(?<![\p{L}\p{N}_:@)}\]]):[A-Za-z_]\w+"""

    /** The variables written without braces, as a pattern. */
    internal const val UNBRACED = "$SYMFONY|$PRINTF|$LARAVEL"

    /**
     * The `{{…}}` and `%{…}` alternatives come before the single-brace one on purpose: on
     * `{{count}}` or `%{count}` it would match `{count}` and report a variable no translator
     * ever typed.
     */
    private const val BRACED = """\{\{[^{}]+}}|%\{[^{}]+}|\{[^{}]+}"""

    private val VARIABLE_REGEX = Regex("$BRACED|$SYMFONY|$PRINTF")
    private val PROTECTED_REGEX = Regex("$BRACED|$UNBRACED")
    private val LARAVEL_REGEX = Regex(LARAVEL)

    /** The argument a printf variable names: `(count)` of `%(count)d`. */
    private val PRINTF_NAME = Regex("""\(\w+\)""")

    /**
     * Where each message variable sits inside [text]. Laravel's are left to [protectedRanges]: a word
     * after a stray colon has their shape, and what reads this warns about a variable that is lost.
     */
    fun variableRanges(text: String): List<IntRange> =
        VARIABLE_REGEX.findAll(text).map { it.range }.toList()

    /** Where each piece of [text] a translation must keep sits: its variables, Laravel's `:name` included. */
    fun protectedRanges(text: String): List<IntRange> =
        PROTECTED_REGEX.findAll(text).map { it.range }.toList()

    /** Whether each `{` of [text] closes, on any line, quoted or not. */
    internal fun bracesClose(text: String): Boolean {
        var depth = 0
        for (ch in text) {
            when (ch) {
                '{' -> depth++
                '}' -> if (--depth < 0) return false
            }
        }
        return depth == 0
    }

    /** Whether the apostrophes of [text] quote its braces, as in ICU: its braces do not close without them. Elsewhere one is an elision. */
    internal fun quotesBraces(text: String): Boolean = '\'' in text && !bracesClose(text)

    /**
     * The index of the `}` closing the `{` at [open], before [end]; -1 when it does not close. ICU's quotes
     * are read only when the braces of [text] do not close without them ([quotesBraces]).
     */
    internal fun matchingBrace(text: String, open: Int, end: Int): Int {
        if (quotesBraces(text)) IcuMessageRenderer.matchingBrace(text, open, end)?.let { return it }
        var depth = 0
        for (j in open until end) {
            when (text[j]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return j
            }
        }
        return -1
    }

    /** Whether [variable] is one of Laravel's. */
    fun isLaravel(variable: String): Boolean = variable.startsWith(":")

    /**
     * Whether [translation] holds each Laravel variable of [source] as many times, in any case —
     * Laravel reads `:name`, `:Name` and `:NAME`. They are looked for by name: Chinese or Japanese writes
     * `你好:name` without a space, and a colon only [translation] has says nothing.
     */
    fun keepsLaravelVariables(source: String, translation: String): Boolean =
        LARAVEL_REGEX.findAll(source).groupingBy { it.value.lowercase() }.eachCount().all { (variable, count) ->
            laravel(variable).findAll(translation).count() == count
        }

    /** [variable], one of Laravel's, wherever it stands and in any case. */
    private fun laravel(variable: String) = Regex(Regex.escape(variable) + """(?!\w)""", RegexOption.IGNORE_CASE)

    /**
     * The variables [source] writes without braces — `:name`, `%name%`, `%.2f` — that [translation] no longer holds.
     * What only [translation] has says nothing: a word after a colon looks like a variable. A printf variable may
     * change its precision or take a position, so an unnamed one is told by its conversion.
     */
    fun lostUnbraced(source: String, translation: String): Set<String> {
        val variables = unbracedIn(source)
        if (variables.isEmpty()) return emptySet()
        val held = unbracedIn(translation)
        return variables.filterTo(LinkedHashSet()) { variable ->
            when {
                isLaravel(variable) -> !laravel(variable).containsMatchIn(translation)
                variable.endsWith("%") -> variable !in translation
                else -> variable !in held && variables.count { printfKey(it) == printfKey(variable) } > held.count { printfKey(it) == printfKey(variable) }
            }
        }
    }

    private fun unbracedIn(text: String): Set<String> =
        protectedRanges(text).map { text.substring(it) }.filterNot { it.startsWith("{") || it.startsWith("%{") }.toSet()

    /** What tells a printf variable from another: the argument it names, else its conversion. */
    private fun printfKey(variable: String): String = PRINTF_NAME.find(variable)?.value ?: variable.takeLast(1)
}
