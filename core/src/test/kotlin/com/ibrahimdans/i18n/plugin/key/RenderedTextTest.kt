package com.ibrahimdans.i18n.plugin.key

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

class RenderedTextTest {

    private fun shows(value: String, text: String) = RenderedText(text).isShownBy(value)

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
    fun `a value without a variable is left to the plain search`() {
        assertFalse(shows("Hello Mary", "Hello Mary"))
        assertFalse(shows("Note: 50 %", "Note: 50 %"))
        assertFalse(shows("Hello {{name}}", "  "))
    }

    @Test
    fun `answers at once on a long value that almost matches`() {
        val value = "{{a}} ab ".repeat(300) + "end"
        val text = "x ab ".repeat(3000)
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { assertFalse(shows(value, text)) }
    }
}
