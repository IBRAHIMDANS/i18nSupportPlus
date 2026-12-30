package com.ibrahimdans.i18n.plugin.check

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ValueTextTest {

    @Test
    fun `a number changed by the translation is found`() {
        assertEquals(listOf("30") to listOf("3"), ValueText.differentNumbers("Essai de 3 jours", "30 days trial"))
        assertEquals(listOf("5") to emptyList<String>(), ValueText.differentNumbers("2 à la fois", "2 of 5"))
    }

    @Test
    fun `the same number written another way is not`() {
        listOf(
            "1 000,50 €" to "€1,000.50", "1\u202F000" to "1,000", "٣٠ يوما" to "30 days", "Un article" to "1 item", "1 des 2 options, 3 max" to "One of the two options, 3 at most",
            "À partir de 17 h" to "From 5 PM", "{{count}} jours" to "30 days", "{0} sur 5" to "{1} of 5",
            "<0>5</0> restants" to "<1>5</1> left", "%1\$s sur 10" to "%2\$s of 10",
            "{n, plural, =1 {1 jour} other {# jours}}" to "{n, plural, =0 {0 days} other {# days}}",
        ).forEach { (value, reference) ->
            assertNull(ValueText.differentNumbers(value, reference), value)
        }
    }

    @Test
    fun `a lost address is found, a kept one is not`() {
        assertEquals(listOf("help@acme.io"), ValueText.lostAddresses("Écrivez à aide@acme.io", "Write to help@acme.io"))
        assertEquals(emptyList<String>(), ValueText.lostAddresses("Écrivez à help@acme.io.", "Write to help@acme.io."))
        assertEquals(listOf("https://acme.io/en"), ValueText.lostAddresses("Voir le site", "See https://acme.io/en"))
        assertEquals(emptyList<String>(), ValueText.lostAddresses("Voir https://acme.io/fr", "See https://acme.io/en"))
    }

    @Test
    fun `text read in the wrong encoding is repaired`() {
        assertEquals("Réglages", ValueText.repaired("RÃ©glages"))
        assertEquals("L’été", ValueText.repaired("Lâ€™Ã©tÃ©"))
        assertEquals("Größe", ValueText.repaired("GrÃ¶ÃŸe"))
    }

    @Test
    fun `characters nobody sees are removed`() {
        assertEquals("Save", ValueText.repaired("Sa\u200Bve\uFEFF"))
        listOf("NÃO", "SÃO PAULO", "Âge", "می\u200Cخواهم", "a\nb\tc", "Nom\u00A0:", "co\u00ADop", "Älä", "Ångström").forEach {
            assertNull(ValueText.repaired(it), it)
        }
        assertTrue(ValueText.hasLostCharacter("R\uFFFDglages"))
    }

    @Test
    fun `a Latin sentence in a language of another alphabet is found`() {
        assertTrue(ValueText.isInAnotherScript("Save your changes", "ja"))
        assertTrue(ValueText.isInAnotherScript("Please try again {{name}}", "ru-RU"))
        listOf("GitHub Actions" to "ja", "OK" to "ru", "API を使用 of the day" to "ja", "Save your changes" to "fr",
            "Sačuvaj sve svoje izmene" to "sr", "Sacuvaj sve svoje izmene" to "ru-Latn", "<b class=\"one two three\">" to "ja",
        ).forEach { (value, locale) -> assertFalse(ValueText.isInAnotherScript(value, locale), "$value in $locale") }
    }

    @Test
    fun `a letter of another alphabet inside a word is found`() {
        assertEquals("Сancel", ValueText.mixedWord("Сancel the order"), "a Cyrillic С")
        assertEquals("Отменa", ValueText.mixedWord("Отменa"), "a Latin a")
        listOf("Cancel", "Отмена", "API Отмена", "VIP-клиент", "SMSка").forEach { assertNull(ValueText.mixedWord(it), it) }
    }

    @Test
    fun `capitals before a punctuation mark are not damaged text`() {
        listOf("VELG NIVÅ…", "«GÅ»", "NIVÅ – 2", "MANHÃ”", "NÅ\u00A05", "NIVÅ’", "Å…", "HYVÄ»", "AMANHÃ…").forEach { assertNull(ValueText.repaired(it), it) }
        assertEquals("są", ValueText.repaired("sÄ…"))
        assertEquals("à la carte", ValueText.repaired("Ã\u00A0 la carte"))
        assertEquals("RÉGLAGES", ValueText.repaired("RÃ‰GLAGES"))
    }

    @Test
    fun `the space nobody sees belongs to the scripts written without spaces`() {
        listOf("ការ\u200Bកំណត់", "การ\u200Bตั้งค่า", "ການ\u200Bຕັ້ງຄ່າ", "ဆက်\u200Bတင်").forEach { assertNull(ValueText.repaired(it), it) }
    }

    @Test
    fun `a date pattern is not a sentence`() {
        listOf("yyyy/MM/dd HH:mm:ss", "hh:mm:ss a", "dd mm yyyy").forEach { assertFalse(ValueText.isInAnotherScript(it, "ja"), it) }
    }

    /** A value may hold an image or a key: read on every keystroke, it must not take more than its length. */
    @Test
    fun `a very long value is read at once`() {
        val long = listOf("a", "a.", " ", "<", "{", "%", "é", "1 ", "Ã", "&", "\n ", "@a", ":a").map { it.repeat(200_000 / it.length) }
        long.forEach { text ->
            val start = System.nanoTime()
            readAll(text, "en 1 $text")
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue(millis < 5_000, "${text.take(4)}: $millis ms")
        }
    }

    /** No text, however broken, may raise: an inspection that does is an IDE error. */
    @Test
    fun `any text is read without an error`() {
        val pieces = listOf(
            "\uD83D", "\uDE00", "\u0000", "\uFFFD", "\uFEFF", "𝟙", "٣", "Ã", "©", "{", "}", "{{", "%", "%1\$", "$", "\$t(", "(", "<", ">", "&", ";",
            "@", ".", "a", "С", "Ω", "1", ",", " ", "\n", "\\", "\"", "https://", ":", "é", "日本", "\u200B", "\u202E",
        )
        val random = kotlin.random.Random(1)
        repeat(40_000) {
            val (value, reference) = List(2) { List(random.nextInt(12)) { pieces.random(random) }.joinToString("") }
            readAll(value, reference)
        }
    }

    private fun readAll(value: String, reference: String) {
        ValueText.differentNumbers(value, reference)
        ValueText.lostAddresses(value, reference)
        ValueText.repaired(value)
        ValueText.hasLostCharacter(value)
        ValueText.mixedWord(value)
        listOf("ja", "", "-", "ru_RU").forEach { ValueText.isInAnotherScript(value, it) }
    }
}
