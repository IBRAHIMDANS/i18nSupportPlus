package com.ibrahimdans.i18n.plugin.key

import com.ibrahimdans.i18n.plugin.key.RenderedText.Match
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

class RenderedTextTest {

    private fun shows(value: String, text: String) = RenderedText(text).shownBy(value) == Match.WHOLE

    private fun showsPart(value: String, text: String) = RenderedText(text).shownBy(value) == Match.PART

    @ParameterizedTest
    @ValueSource(strings = ["Hello {{name}}", "Hello {name}", "Hello %{name}", "Hello %s", "Hello %name%", "Hello :name"])
    fun `reads the variables of every framework`(value: String) {
        assertTrue(shows(value, "Hello Mary"))
        assertFalse(shows(value, "Goodbye Mary"))
    }

    @Test
    fun `finds a variable at the start, in the middle and at the end`() {
        assertTrue(shows("{{name}} left", "Mary left"))
        assertTrue(shows("Invite {{name}} to the team", "Invite Mary Ann to the team"))
        assertTrue(shows("Signed by {{name}}", "signed by mary"))
    }

    @Test
    fun `finds several variables, side by side too`() {
        assertTrue(shows("{{count}} of {{total}} files", "3 of 12 files"))
        assertTrue(shows("Total {{amount}}{{currency}}", "Total 12€"))
        assertFalse(shows("Total {{amount}}{{currency}}", "Total 1"))
        assertFalse(shows("{{count}} of {{total}} files", "3 files"))
    }

    @Test
    fun `a variable stands for one character at least`() {
        assertFalse(shows("Hello {{name}}", "Hello"))
        assertFalse(shows("Hello {{name}}!", "Hello !"))
    }

    @Test
    fun `the same words cannot serve twice`() {
        assertFalse(shows("on {{day}} on", "on"))
        assertTrue(shows("{{a}} and {{b}} and {{c}}", "x and y and z"))
    }

    @Test
    fun `leaves out a value that would show any text`() {
        assertFalse(shows("{{name}}", "Hello Mary"))
        assertFalse(shows("{{a}} - {{b}}", "Hello - Mary"))
        assertFalse(shows("{{count}}s", "Settings"))
        assertTrue(shows("你{name}", "你世界"))
    }

    @Test
    fun `a value without a variable shows its own text`() {
        assertTrue(shows("Hello Mary", "hello mary"))
        assertTrue(showsPart("Note: 50 % off", "50 %"))
        assertNull(RenderedText("  ").shownBy("Hello {{name}}"))
        assertNull(RenderedText("Goodbye").shownBy("Hello"))
    }

    @Test
    fun `typography, invisible characters and line breaks do not count`() {
        assertTrue(shows("Bonjour {{name}}\u00A0!", "Bonjour Marie !"))
        assertTrue(shows("Bonjour {{name}} !", "Bonjour Marie\u202F!"))
        assertTrue(shows("L\u2019article est supprimé", "L'article est supprimé"))
        assertTrue(shows("L'article est supprimé", "L\u2019article est supprimé"))
        assertTrue(showsPart("L\u2019article {{name}} est supprimé", "L'article"))
        assertTrue(shows("Loading\u2026", "Loading..."))
        assertTrue(shows("First line\n  second line", "First line second line"))
        assertTrue(shows("Donau\u00ADdampf", "Donaudampf"))
        assertTrue(shows("Terms &amp; conditions", "Terms & conditions"))
    }

    @Test
    fun `tags do not count, nor the variables they hold`() {
        assertTrue(shows("Read the <1>terms</1>", "Read the terms"))
        assertTrue(shows("Read the <a href=\"{{url}}\">terms</a>, {{name}}", "Read the terms, Mary"))
        assertTrue(shows("One<br/>two", "One two"))
        assertTrue(shows("{n, plural, one {<b>#</b> file} other {<b>#</b> files}}", "3 files"))
        assertTrue(shows("if a < b then {{c}} > d", "if a < b then 1 > d"))
    }

    @Test
    fun `finds a part of a value, starting or ending in a variable too`() {
        val value = "Hello {{name}}, welcome back to {{place}}!"
        assertTrue(showsPart(value, "Hello Mary"))
        assertTrue(showsPart(value, "Hello Mary Ann, wel"))
        assertTrue(showsPart(value, "Mary, welcome back"))
        assertTrue(showsPart(value, "welcome back to Paris"))
        assertTrue(showsPart(value, "back to Paris!"))
        assertTrue(shows(value, "Hello Mary, welcome back to Paris!"))
        assertTrue(showsPart("欢迎{name}回来", "欢迎小明"))
    }

    @Test
    fun `a part mostly made of variables says nothing`() {
        assertNull(RenderedText("Delete the whole project now").shownBy("Do {{action}} now or later"))
        assertNull(RenderedText("le panier").shownBy("Supprimer le {{objet}} maintenant"))
        assertNull(RenderedText("Mary").shownBy("Hello {{name}}, welcome"))
        assertNull(RenderedText("low Mary").shownBy("Yellow {{name}}, welcome"))
        assertNull(RenderedText("Hello Mary, goodbye now my friend").shownBy("Hello {{name}}, welcome"))
    }

    @Test
    fun `reads each branch of an ICU plural or select`() {
        val cart = "You have {count, plural, =0 {nothing} one {1 item} other {# items}} in your cart"
        assertTrue(shows(cart, "You have 3 items in your cart"))
        assertTrue(shows(cart, "You have 1 item in your cart"))
        assertTrue(shows(cart, "you have nothing in your cart"))
        assertTrue(showsPart(cart, "3 items in your cart"))
        assertFalse(shows(cart, "You have 3 items in your bag"))
        val invited = "{gender, select, female {She invited {name}} other {They invited {name}}} to {n, plural, one {# team} other {# teams}}"
        assertTrue(shows(invited, "She invited Bob to 2 teams"))
        assertTrue(shows(invited, "They invited Ann Lee to 1 team"))
    }

    @Test
    fun `answers at once on a long value that almost matches`() {
        val value = "{{a}} ab ".repeat(300) + "end"
        val text = "x ab ".repeat(3000)
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { assertFalse(shows(value, text)) }
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { RenderedText("x ab ".repeat(55) + "zz").shownBy(value) }
    }
}
