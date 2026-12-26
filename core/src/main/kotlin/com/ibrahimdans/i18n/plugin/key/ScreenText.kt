package com.ibrahimdans.i18n.plugin.key

/**
 * A translation as a screen shows it, for a text copied from there to be compared with: without its tags, its
 * entities read, and with the plain character where typography or a line break puts another one that looks the same.
 */
internal object ScreenText {

    /** `<b>`, `</1>`, `<br/>`, `<a href="…">`; `a < b` and `<3 >` are text. */
    private val TAG = Regex("""</?[A-Za-z][^<>]*>|</?\d+\s*/?>""")
    private val LINE_BREAK = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""[\s\u00A0\u2000-\u200A\u202F\u3000]+""")

    /** Written, never seen: soft hyphen, zero-width characters, byte order mark. */
    private val INVISIBLE = Regex("""[\u00AD\u200B-\u200F\u2060\uFEFF]""")

    private val ENTITIES = mapOf("&nbsp;" to " ", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&lt;" to "<", "&gt;" to ">", "&amp;" to "&")

    /** Whether [text] holds what [withoutTags] or [plain] may change: most values do not, and are compared as they are. */
    fun needsReading(text: String): Boolean =
        text.indices.any { at -> text[at] in "<&\n\r\t\u00A0\u00AD\uFEFF\u3000" || text[at] in '\u2000'..'\u206F' || text[at] == ' ' && text.getOrNull(at + 1) == ' ' }

    /** To be read before the variables of [text]: a tag may hold some, which the screen does not show. */
    fun withoutTags(text: String): String =
        if ('<' in text) text.replace(LINE_BREAK, " ").replace(TAG, "") else text

    /** To be read after ICU's quotes, which a curly apostrophe is not. */
    fun plain(text: String): String {
        val decoded = if ('&' in text) ENTITIES.entries.fold(text) { read, (entity, char) -> read.replace(entity, char) } else text
        return decoded.replace(INVISIBLE, "").replace(SPACES, " ").trim()
            .replace('\u2018', '\'').replace('\u2019', '\'')
            .replace('\u201C', '"').replace('\u201D', '"')
            .replace('\u2010', '-').replace('\u2011', '-')
            .replace("\u2026", "...")
    }
}
