package com.ibrahimdans.i18n.plugin.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MessagePlaceholdersTest {

    private fun variables(text: String): List<String> =
        MessagePlaceholders.variableRanges(text).map { text.substring(it) }

    @Test
    fun `reads an i18next variable whole`() {
        assertEquals(listOf("{{count}}"), variables("{{count}} items"))
    }

    @Test
    fun `reads an i18n-js variable whole, not as a single-brace one`() {
        assertEquals(listOf("%{count}"), variables("%{count} boxes"))
    }

    @Test
    fun `reads an ICU argument`() {
        assertEquals(listOf("{name}"), variables("Hi {name}"))
    }

    @Test
    fun `reads printf variables`() {
        assertEquals(listOf("%s", "%1\$s", "%d"), variables("%s of %1\$s, %d left"))
    }

    @Test
    fun `reads printf variables with a precision, a width, a name or a length`() {
        val text = "%.2f %5.1f %1\$.2f %-10s %05d %+d %@ %1\$@ %(count)d %lu %i %x"
        assertEquals(text.split(" "), variables(text))
        assertEquals(listOf("%.2f"), variables("%.2fkm"), "a unit may follow")
        assertEquals(listOf("%d", "%d"), variables("%dx%d pixels"))
        assertEquals(listOf("%d"), variables("%d% complete"))
    }

    @Test
    fun `reads Symfony variables`() {
        assertEquals(listOf("%name%", "%item_count%"), variables("Hello %name%, %item_count% new"))
        assertEquals(listOf("%first%", "%last%"), variables("%first%%last%"))
        assertEquals(listOf("%version%"), variables("v%version%"))
    }

    @Test
    fun `reads Laravel variables where a translation must keep them, and only there`() {
        val text = "Hello :name, page :current/:total (:Unit) \":file\""
        assertEquals(
            listOf(":name", ":current", ":total", ":Unit", ":file"),
            MessagePlaceholders.protectedRanges(text).map { text.substring(it) }
        )
        assertEquals(emptyList<String>(), variables(text))
    }

    @Test
    fun `a time, a percentage, a link and punctuation are no variable`() {
        listOf(
            "10:30", "Open 10:30-18:00", "Note: text", "Note:text", "Note : texte", "http://host", "http://localhost:8080/a", "mailto:me",
            "50 %", "50%", "100% sure", "5% de remise", "100% free and 50% off", "100%free", "20%-off", "10 % d'intérêt",
            "Welcome :D", "std::vector", "See @:common.save",
        ).forEach { text ->
            assertEquals(emptyList<IntRange>(), MessagePlaceholders.protectedRanges(text), text)
        }
        assertEquals(listOf(0..7), MessagePlaceholders.protectedRanges("{{host}}:port"))
    }

    @Test
    fun `a variable without braces is lost when the translation no longer holds it`() {
        fun lost(source: String, translation: String) = MessagePlaceholders.lostUnbraced(source, translation)

        assertEquals(setOf(":name"), lost("Hello :name", "Bonjour"))
        assertEquals(setOf(":name"), lost("Hello :name", "Bonjour :names"))
        assertEquals(setOf("%name%"), lost("Hello %name%", "Bonjour %nom%"))
        assertEquals(setOf("%.2f"), lost("Total: %.2f €", "Total : 12 €"))
        assertEquals(setOf("%(count)d"), lost("%(count)d of %(total)d", "sur %(total)d"))
        assertEquals(setOf("%2\$.2f"), lost("%1\$.2f to %2\$.2f", "%1\$.2f"))
    }

    @Test
    fun `a variable written another way, or only in the translation, is not lost`() {
        listOf(
            "Hello :name" to "你好:NAME",
            "Total: %.2f" to "Total : %1\$.1f",
            "%1\$.2f to %2\$.2f" to "%2\$.2f, %1\$.2f",
            "Hello" to "Voir :ici",
            "Hello {{name}} at 10:30" to "Bonjour",
        ).forEach { (source, translation) ->
            assertEquals(emptySet<String>(), MessagePlaceholders.lostUnbraced(source, translation), translation)
        }
    }

    @Test
    fun `ranges point at the variables in place`() {
        val text = "Hi {name}, {{count}} new"
        assertEquals(listOf(3..8, 11..19), MessagePlaceholders.variableRanges(text))
    }

    @Test
    fun `an ICU plural block is not one variable`() {
        // Only the innermost braces hold no brace: the block itself is left to PlaceholderMask.
        assertEquals(listOf("{# item}", "{# items}"), variables("{count, plural, one {# item} other {# items}}"))
    }

    @Test
    fun `plain text has no variable`() {
        assertEquals(emptyList<IntRange>(), MessagePlaceholders.variableRanges("Hello world"))
    }
}
