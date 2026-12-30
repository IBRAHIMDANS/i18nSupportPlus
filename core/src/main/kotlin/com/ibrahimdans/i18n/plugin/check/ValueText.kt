package com.ibrahimdans.i18n.plugin.check

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.lang.Character.UnicodeScript

/** What can be told of a value from its characters alone: its numbers, its alphabet, its damaged characters. */
object ValueText {

    /**
     * The numbers of [reference] that [value] lost, and those it has instead, or null when it kept them all: one it
     * has besides may be written out in the reference (`one of the two`).
     *
     * Only when both hold some: `1 item` translated `un article` is right, `30 days` translated `3 jours` is not.
     * Separators are ignored (`1,000.5` is `1 000,5`), the digits of every script are the same ones, and a time
     * written with AM or PM is left alone, since most languages write it on 24 hours.
     */
    fun differentNumbers(value: String, reference: String): Pair<List<String>, List<String>>? {
        val (ownText, referenceText) = prose(value) to prose(reference)
        if (TWELVE_HOURS.containsMatchIn(referenceText) || TWELVE_HOURS.containsMatchIn(ownText)) return null
        val own = numbers(ownText)
        val expected = numbers(referenceText)
        if (own.isEmpty() || own.keys.containsAll(expected.keys)) return null
        return (expected - own.keys).values.toList() to (own - expected.keys).values.toList()
    }

    /** The e-mail addresses of [reference] that [value] lost, and its links when none is left: one may lead to another page. */
    fun lostAddresses(value: String, reference: String): List<String> {
        val links = if (LINK.containsMatchIn(value)) emptySequence() else LINK.findAll(reference)
        return (EMAIL.findAll(reference) + links).map { it.value }.distinct().filter { it !in value }.toList()
    }

    /**
     * [value] without its damaged characters, or null when it has none: UTF-8 read as Windows-1252 (`rÃ©glages`),
     * and characters nobody sees (zero-width space, byte order mark, control characters). The joiners Persian and
     * Hindi write with, the soft hyphen, and the zero-width space telling Thai or Khmer words apart are left alone.
     */
    fun repaired(value: String): String? {
        val spaceless = value.any { UnicodeScript.of(it.code) in SPACELESS }
        val visible = value.filterNot { it == BYTE_ORDER_MARK || it == ZERO_WIDTH_SPACE && !spaceless || it.isISOControl() && it !in "\n\r\t" }
        val decoded = MOJIBAKE.replace(visible) { match ->
            if (isCapitalBeforePunctuation(visible, match.range)) match.value else decode(match.value) ?: match.value
        }
        return decoded.takeIf { it != value }
    }

    /** Whether the characters at [range] are a capital ending a word and its punctuation, `NIVÅ…`, which also read as damaged ones. */
    private fun isCapitalBeforePunctuation(text: String, range: IntRange): Boolean {
        if (text[range.last] !in PUNCTUATION || range.last - range.first > 1) return false
        val before = text.getOrNull(range.first - 1)
        return if (before?.isLetter() == true) before.isUpperCase() else text[range.first] in "ÅÄ"
    }

    /** Whether [value] holds the character standing for one that was lost (`�`): what it was, nobody can tell. */
    fun hasLostCharacter(value: String): Boolean = LOST in value

    /**
     * Whether [value] is a sentence in Latin letters where [locale] is written in another alphabet: three words at
     * least, and no letter of its own. A brand, a technical term or a date pattern (`yyyy/MM/dd`) is not reported.
     */
    fun isInAnotherScript(value: String, locale: String): Boolean {
        val expected = scriptsOf(locale) ?: return false
        val text = prose(value)
        if (text.any { it.isLetter() && UnicodeScript.of(it.code) in expected }) return false
        return LATIN_WORD.findAll(text).count { word -> word.value.any(Char::isLowerCase) && word.value.toSet().size > 1 } >= SENTENCE_WORDS
    }

    /** The first word of [value] mixing Latin letters with Cyrillic or Greek ones that look the same (`Сancel`), or null. */
    fun mixedWord(value: String): String? = WORD.findAll(prose(value)).map { it.value }.firstOrNull { word ->
        val scripts = word.map { UnicodeScript.of(it.code) }.toSet()
        UnicodeScript.LATIN in scripts && (looksLatin(word) || looksCyrillic(word)) &&
            (UnicodeScript.CYRILLIC in scripts || UnicodeScript.GREEK in scripts)
    }

    /** Whether every Cyrillic or Greek letter of [word] has a Latin twin: a slip of the keyboard, not `β-блокатор`. */
    private fun looksLatin(word: String): Boolean =
        word.filter { UnicodeScript.of(it.code) != UnicodeScript.LATIN }.all { it in TWINS }

    private fun looksCyrillic(word: String): Boolean =
        word.count { UnicodeScript.of(it.code) == UnicodeScript.LATIN } == 1 &&
            word.first { UnicodeScript.of(it.code) == UnicodeScript.LATIN } in LATIN_TWINS

    /** [text] without its variables, tags, entities, links and addresses. */
    private fun prose(text: String): String = NOT_PROSE.fold(withoutBraces(text)) { left, pattern -> pattern.replace(left, " ") }

    /** Without the braces and what they hold, nested ones included: an ICU message has none of its branches compared. */
    private fun withoutBraces(text: String): String = buildString {
        var depth = 0
        for (char in text) when {
            char == '{' -> { depth++; append(' ') }
            char == '}' && depth > 0 -> depth--
            depth == 0 -> append(char)
        }
    }

    /** The numbers of [text], by their digits alone, as written. */
    private fun numbers(text: String): Map<String, String> = NUMBER.findAll(text).associate { match ->
        match.value.filter(Char::isDigit).map { it.digitToInt() }.joinToString("") to match.value
    }

    private fun decode(text: String): String? = try {
        val bytes = WINDOWS_1252.newEncoder().onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text))
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.array(), 0, bytes.limit())).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    /** The scripts [locale] is written in when Latin is none of them; null for the others, and when its tag says `Latn`. */
    private fun scriptsOf(locale: String): Set<UnicodeScript>? {
        val subtags = locale.split('-', '_')
        if (subtags.any { it.equals("Latn", ignoreCase = true) }) return null
        return SCRIPTS[subtags.first().lowercase()]
    }

    private const val SENTENCE_WORDS = 3
    private const val LOST = '\uFFFD'
    private const val ZERO_WIDTH_SPACE = '\u200B'
    private const val BYTE_ORDER_MARK = '\uFEFF'

    /** The scripts written without spaces, where a zero-width one tells where a line may break. */
    private val SPACELESS = setOf(UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR)

    /** The marks that may follow a word, among the second halves of a damaged letter. */
    private const val PUNCTUATION = "\u00A0»«…–—’‘“”„‚‹›"
    private val WINDOWS_1252 = Charset.forName("windows-1252")

    /** Letters UTF-8 starts with, read as Windows-1252, then those it goes on with. */
    private val MOJIBAKE = Regex("[ÂÃÅÄ][\u0080-\u00BFŒœŠšŽžŸƒˆ˜–—‘’‚“”„†‡•…‰‹›€™]|â[€‚„][\u0080-\u00BFŒœŠšŽžŸƒˆ˜–—‘’‚“”„†‡•…‰‹›€™]")
    private val TWELVE_HOURS = Regex("\\d\\s?[ap]\\.?m\\b", RegexOption.IGNORE_CASE)
    // The patterns are bounded: a value may hold a whole image, and is read on every keystroke.
    private val NUMBER = Regex("\\p{Nd}+(?:[.,'’\\u00A0\\u202F ]\\p{Nd}+){0,9}")
    private val EMAIL = Regex("(?<![\\w.+-])[\\w.+-]++@[\\w-]+(?:\\.[\\w-]+){1,9}")
    private val LINK = Regex("https?://[^\\s\"'<>)]+")
    private val WORD = Regex("\\p{L}{3,}")
    private val LATIN_WORD = Regex("\\p{IsLatin}{2,}")
    private const val TWINS = "АВЕЅІЈКМНОРСТУХаеорсухіјѕΑΒΕΖΗΙΚΜΝΟΡΤΥΧο"
    private const val LATIN_TWINS = "ABCEHIJKMOPSTXYaceijopsxy"

    private val NOT_PROSE = listOf(
        EMAIL, LINK, Regex("<[^<>]*>"), Regex("&#?\\w+;"), Regex("%(?:\\d+\\$)?[-+ 0#]{0,5}[\\d.]{0,9}[a-zA-Z@]"),
        Regex("\\\$t\\([^)]{0,200}\\)"), Regex("(?<![\\w:]):[A-Za-z_]\\w*"),
    )

    private val CYRILLIC = setOf(UnicodeScript.CYRILLIC)
    private val ARABIC = setOf(UnicodeScript.ARABIC)
    private val SCRIPTS = mapOf(
        "ru" to CYRILLIC, "uk" to CYRILLIC, "bg" to CYRILLIC, "be" to CYRILLIC, "mk" to CYRILLIC,
        "ar" to ARABIC, "fa" to ARABIC, "ur" to ARABIC,
        "el" to setOf(UnicodeScript.GREEK), "he" to setOf(UnicodeScript.HEBREW), "iw" to setOf(UnicodeScript.HEBREW),
        "ja" to setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA),
        "zh" to setOf(UnicodeScript.HAN), "ko" to setOf(UnicodeScript.HANGUL, UnicodeScript.HAN),
        "th" to setOf(UnicodeScript.THAI), "hi" to setOf(UnicodeScript.DEVANAGARI), "ka" to setOf(UnicodeScript.GEORGIAN),
        "hy" to setOf(UnicodeScript.ARMENIAN), "bn" to setOf(UnicodeScript.BENGALI), "ta" to setOf(UnicodeScript.TAMIL),
    )
}
