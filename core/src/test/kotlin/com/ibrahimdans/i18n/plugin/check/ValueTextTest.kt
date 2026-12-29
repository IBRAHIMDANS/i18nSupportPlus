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
}
