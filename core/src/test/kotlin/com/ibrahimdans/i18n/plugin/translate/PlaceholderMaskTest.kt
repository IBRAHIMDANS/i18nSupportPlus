package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.translate.PlaceholderMask.Kind
import com.ibrahimdans.i18n.plugin.translate.PlaceholderMask.Rejection
import com.ibrahimdans.i18n.plugin.translate.PlaceholderMask.Unmasked
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * What a translation engine must not touch is hidden behind `<x id="N"/>` and restored afterwards;
 * a translation that loses, duplicates or invents a tag, or breaks ICU or markup, is refused.
 */
class PlaceholderMaskTest {

    private fun roundTrip(text: String) = PlaceholderMask.mask(text).let { PlaceholderMask.unmask(it.text, it) }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Hello {{name}}!",
            "Hello {{ user.name }}, {{count}} new",
            "Hello {name}",
            "Hello %{name}",
            "%s of %d, %1\$s",
            "Hello :name, %name% owes %.2f",
            "Click <0>here</0> or <1>there</1>",
            "Some <b>bold</b> and a <br/> break",
            "You have {count, plural, =0 {no item} one {# item} other {# items}}",
            "{gender, select, male {He} female {She} other {They}} replied to {name}",
            "Nested {count, plural, one {{name} has # <b>item</b>} other {{name} has # items}}",
            "No placeholder at all",
            "",
        ]
    )
    fun `every syntax comes back unchanged`(text: String) {
        assertEquals(Unmasked.Restored(text), roundTrip(text))
    }

    @Test
    fun `nothing protected is left in the masked text`() {
        val masked = PlaceholderMask.mask("Hi {{name}}, <0>{count, plural, one {# item} other {# items}}</0> %s")

        listOf("{{name}}", "<0>", "</0>", "plural", "%s", "#").forEach { assertFalse(it in masked.text, "'$it' leaked: ${masked.text}") }
    }

    @Test
    fun `Laravel, Symfony and printf variables are masked, a time and a percentage are not`() {
        assertEquals("""Hello <x id="0"/>""", PlaceholderMask.mask("Hello :name").text)
        assertEquals("""Hello <x id="0"/>!""", PlaceholderMask.mask("Hello %name%!").text)
        assertEquals("""Total: <x id="0"/> €""", PlaceholderMask.mask("Total: %.2f €").text)
        assertEquals("<x id=\"0\"/>Hi <x id=\"1\"/><x id=\"2\"/>", PlaceholderMask.mask("<b>Hi :name</b>").text)
        listOf("Open at 10:30", "50 % off", "100% free and 50% off", "Note: text").forEach { assertEquals(it, PlaceholderMask.mask(it).text) }
    }

    @Test
    fun `the branch text of an ICU block stays translatable`() {
        val masked = PlaceholderMask.mask("{count, plural, one {# item} other {# items}}")

        assertEquals("""<x id="0"/><x id="1"/><x id="2"/> item<x id="3"/><x id="4"/><x id="5"/> items<x id="6"/><x id="7"/>""", masked.text)
        assertEquals(listOf(Kind.ICU, Kind.ICU, Kind.VARIABLE, Kind.ICU, Kind.ICU, Kind.VARIABLE, Kind.ICU, Kind.ICU), masked.tokens.map { it.kind })
    }

    @Test
    fun `an ICU block whose text quotes a brace is still masked`() {
        val text = "{count, plural, one {Press '{'} other {Press '{' # times}}"
        val masked = PlaceholderMask.mask(text)

        listOf("plural", "one", "other", "#").forEach { assertFalse(it in masked.text, "'$it' leaked: ${masked.text}") }
        assertTrue("times" in masked.text, masked.text)
        assertEquals(Unmasked.Restored(text), PlaceholderMask.unmask(masked.text, masked))
    }

    @Test
    fun `line breaks are masked only when asked, and come back exactly`() {
        val text = "Hello {{name}},\r\n\r\n  Your order\nis ready.\n"
        assertEquals("Hello <x id=\"0\"/>,\r\n\r\n  Your order\nis ready.\n", PlaceholderMask.mask(text).text)

        val masked = PlaceholderMask.mask(text, lineBreaks = true)
        assertEquals("Hello <x id=\"0\"/>, <x id=\"1\"/> Your order <x id=\"2\"/> is ready.\n", masked.text)
        assertEquals(Unmasked.Restored(text), PlaceholderMask.unmask(masked.text, masked))
        assertEquals(
            Unmasked.Restored("Bonjour {{name}},\r\n\r\n  Votre commande\nest prête."),
            PlaceholderMask.unmask("Bonjour <x id=\"0\"/>,<x id=\"1\"></x>  Votre commande <x id=\"2\"/>est prête.", masked)
        )
        assertEquals(Unmasked.Rejected(Rejection.MISSING), PlaceholderMask.unmask("Bonjour <x id=\"0\"/>, <x id=\"1\"/> prête", masked))
    }

    @Test
    fun `a translation that moves a variable is accepted`() {
        val masked = PlaceholderMask.mask("{{count}} messages from {{name}}")

        assertEquals(
            Unmasked.Restored("Messages de {{name}} : {{count}}"),
            PlaceholderMask.unmask("""Messages de <x id="1"/> : <x id="0"/>""", masked)
        )
    }

    @Test
    fun `a tag written another way by the engine is still read`() {
        val masked = PlaceholderMask.mask("Hello {{name}}")

        assertEquals(Unmasked.Restored("Bonjour {{name}}"), PlaceholderMask.unmask("Bonjour <x id='0' />", masked))
        assertEquals(Unmasked.Restored("Bonjour {{name}}"), PlaceholderMask.unmask("""Bonjour <x id="0"></x>""", masked))
    }

    @Test
    fun `a lost, duplicated or invented tag is refused`() {
        val masked = PlaceholderMask.mask("Hello {{name}}, you have {{count}}")

        assertEquals(Unmasked.Rejected(Rejection.MISSING), PlaceholderMask.unmask("""Bonjour <x id="0"/>""", masked))
        assertEquals(Unmasked.Rejected(Rejection.DUPLICATED), PlaceholderMask.unmask("""<x id="0"/> <x id="0"/> <x id="1"/>""", masked))
        assertEquals(Unmasked.Rejected(Rejection.UNKNOWN), PlaceholderMask.unmask("""<x id="0"/> <x id="1"/> <x id="2"/>""", masked))
    }

    @Test
    fun `ICU pieces moved out of order are refused`() {
        val masked = PlaceholderMask.mask("{count, plural, one {# item} other {# items}}")
        val swapped = masked.text.replace("""<x id="1"/>""", "@").replace("""<x id="4"/>""", """<x id="1"/>""").replace("@", """<x id="4"/>""")

        assertEquals(Unmasked.Rejected(Rejection.ICU_REORDERED), PlaceholderMask.unmask(swapped, masked))
    }

    @Test
    fun `markup that no longer nests is refused`() {
        val masked = PlaceholderMask.mask("<b>bold <i>both</i></b>")

        assertEquals(Unmasked.Rejected(Rejection.MARKUP_BROKEN), PlaceholderMask.unmask("""<x id="0"/>gras <x id="1"/>les deux<x id="3"/><x id="2"/>""", masked))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Hello {{name}}!|Bonjour {{name}} !",
            "{{count}} of {{total}}|{{total}} : {{count}}",
            "Save <0>now</0>|<0>Maintenant</0>, enregistrer",
            "%s files|%s fichiers",
            "Hello :name|你好:name",
            "Hello :name|:Name, bonjour",
            "Format: PDF|形式:PDF",
            "Hello %name%|Bonjour %name%",
            "Plain|Simple",
        ]
    )
    fun `a translation in clear keeping the same placeholders is accepted`(pair: String) {
        val (source, translation) = pair.split("|")
        assertTrue(PlaceholderMask.samePlaceholders(source, translation), translation)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Hello {{name}}!|Bonjour !",
            "Hello {{name}}!|Bonjour {{nom}} !",
            "Hello {{name}}!|Bonjour {{name}} {{name}} !",
            "Save <0>now</0>|Enregistrer maintenant</0>",
            "<b>bold <i>both</i></b>|<b>gras <i>les deux</b></i>",
            "Plain|Simple {{name}}",
            "Hello :name|Bonjour :nom",
            "Hello :name|Bonjour :name2",
            "Hello %name%|Bonjour %nom%",
            "Total %.2f|Total",
        ]
    )
    fun `a translation in clear losing, doubling, renaming or breaking a placeholder is refused`(pair: String) {
        val (source, translation) = pair.split("|")
        assertFalse(PlaceholderMask.samePlaceholders(source, translation), translation)
    }
}
