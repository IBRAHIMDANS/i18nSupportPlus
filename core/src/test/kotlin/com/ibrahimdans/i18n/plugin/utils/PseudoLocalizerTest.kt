package com.ibrahimdans.i18n.plugin.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PseudoLocalizerTest {

    @Test
    fun `letters are accented, the text bracketed and lengthened`() {
        // 8 letters: 3 padding dots (30 %, rounded up).
        assertEquals("[Šéţţîñĝš ···]", PseudoLocalizer.localize("Settings"))
    }

    @Test
    fun `an empty or blank value is left as is`() {
        assertEquals("", PseudoLocalizer.localize(""))
        assertEquals("  ", PseudoLocalizer.localize("  "))
    }

    @Test
    fun `variables of every syntax are kept`() {
        val pseudo = PseudoLocalizer.localize("Hi {{name}}, {{- raw}} %{count} {user} %s %1\$s {amount, number}")
        listOf("{{name}}", "{{- raw}}", "%{count}", "{user}", "%s", "%1\$s", "{amount, number}").forEach {
            assertTrue(it in pseudo, "$it lost in $pseudo")
        }
    }

    @Test
    fun `Laravel, Symfony and printf variables are kept, a colon and a percentage are text`() {
        assertEquals("[Ĥéļļö :name ··]", PseudoLocalizer.localize("Hello :name"))
        assertEquals("[Ĥéļļö %name%! ··]", PseudoLocalizer.localize("Hello %name%!"))
        assertEquals("[%.2f €, %(count)d ·]", PseudoLocalizer.localize("%.2f €, %(count)d"))
        assertEquals("[10:30 ·]", PseudoLocalizer.localize("10:30"))
        assertEquals("[Ñöţé: 50 % öƒƒ ···]", PseudoLocalizer.localize("Note: 50 % off"))
        assertEquals("[{host}:þöŕţ ··]", PseudoLocalizer.localize("{host}:port"))
        assertEquals("[%sáéɱ%{x} ·]", PseudoLocalizer.localize("%saem%{x}"))
    }

    @Test
    fun `tags and entities are kept`() {
        val pseudo = PseudoLocalizer.localize("See <1>the terms</1><br/>&nbsp;<a href='/x'>link</a>")
        listOf("<1>", "</1>", "<br/>", "&nbsp;", "<a href='/x'>", "</a>").forEach {
            assertTrue(it in pseudo, "$it lost in $pseudo")
        }
        assertTrue("ţĥé ţéŕɱš" in pseudo, pseudo)
    }

    @Test
    fun `an ICU block keeps its syntax and accents its branches`() {
        assertEquals(
            "[{count, plural, one {# îţéɱ} other {# îţéɱš}} ···]",
            PseudoLocalizer.localize("{count, plural, one {# item} other {# items}}")
        )
    }

    @Test
    fun `the text after a quoted brace is accented too`() {
        assertEquals("[Ţýþé '{' ţö ··]", PseudoLocalizer.localize("Type '{' to"))
        assertEquals("[Ĥî {name}, ļ'éñđ: '}' ··]", PseudoLocalizer.localize("Hi {name}, l'end: '}'"))
        assertEquals(
            "{n, plural, one {${rtl("Type")} '{' ${rtl("once")}} other {${rtl("Type")} '{' # ${rtl("times")}}}",
            mirrored("{n, plural, one {Type '{' once} other {Type '{' # times}}")
        )
    }

    @Test
    fun `an i18next nested key is kept, options included`() {
        assertEquals("[Šéé \$t(common:save) ·]", PseudoLocalizer.localize("See \$t(common:save)"))
        assertEquals(
            "[\$t(girls, {\"count\": {{girls}} }) áñđ \$t(boys, {\"count\": \"(2)\"}) ·]",
            PseudoLocalizer.localize("\$t(girls, {\"count\": {{girls}} }) and \$t(boys, {\"count\": \"(2)\"})")
        )
    }

    @Test
    fun `an i18next nesting never closed is text`() {
        assertEquals("[\$ţ(ķéý ··]", PseudoLocalizer.localize("\$t(key"))
    }

    @Test
    fun `a vue-i18n linked message is kept`() {
        assertEquals("[Šéé @:common.save ·]", PseudoLocalizer.localize("See @:common.save"))
        assertEquals("[Þļéášé @.lower:message.homeAddress ··]", PseudoLocalizer.localize("Please @.lower:message.homeAddress"))
        assertEquals("[Ĥî @.upper:{'name'}! ·]", PseudoLocalizer.localize("Hi @.upper:{'name'}!"))
        assertEquals("[@:(a key) ţéẋţ ··]", PseudoLocalizer.localize("@:(a key) text"))
    }

    @Test
    fun `an at sign of plain text is accented as text`() {
        assertEquals("[ûšéŕ@éẋáɱþļé.çöɱ ·····]", PseudoLocalizer.localize("user@example.com"))
    }

    @Test
    fun `the same message always gives the same result`() {
        val message = "Hello {{name}}, <b>welcome</b>"
        assertEquals(PseudoLocalizer.localize(message), PseudoLocalizer.localize(message))
    }

    private fun mirrored(message: String) = PseudoLocalizer.localize(message, PseudoLocalizer.Style.RIGHT_TO_LEFT)

    /** A word between right-to-left marks. */
    private fun rtl(word: String) = "\u200F\u202E$word\u202C\u200F"

    @Test
    fun `a right-to-left locale turns each word around, its length unchanged`() {
        assertEquals("${rtl("Save")} ${rtl("changes")}?", mirrored("Save changes?"))
        assertEquals("", mirrored(""))
    }

    @Test
    fun `variables, tags and ICU blocks are kept from right to left too`() {
        assertEquals("${rtl("Hi")} {{name}} <b>${rtl("now")}</b>", mirrored("Hi {{name}} <b>now</b>"))
        assertEquals("{n, plural, one {# ${rtl("file")}} other {# ${rtl("files")}}}", mirrored("{n, plural, one {# file} other {# files}}"))
    }

    @Test
    fun `the language of the locale picks the style`() {
        listOf("ar-XB", "ar_XB", "he", "fa-IR").forEach { assertEquals(PseudoLocalizer.Style.RIGHT_TO_LEFT, PseudoLocalizer.styleOf(it), it) }
        listOf("en-XA", "qps", "arn").forEach { assertEquals(PseudoLocalizer.Style.ACCENTED, PseudoLocalizer.styleOf(it), it) }
    }

    @Test
    fun `neither pseudo-locale is taken for a locale`() {
        listOf("en-XA", "ar-XB").forEach { assertTrue(!LocaleNames.looksLikeLocale(it), it) }
    }
}
