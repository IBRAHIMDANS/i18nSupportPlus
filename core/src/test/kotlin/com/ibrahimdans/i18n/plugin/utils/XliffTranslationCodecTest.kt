package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.plugin.utils.XliffTranslationCodec.encode
import com.ibrahimdans.i18n.plugin.utils.XliffTranslationCodec.parse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class XliffTranslationCodecTest {

    private val translations = mapOf(
        "common:menu.home" to mapOf("en" to "Home", "fr" to "Accueil"),
        "common:menu.exit" to mapOf("en" to "Exit", "fr" to ""),
        "common:terms" to mapOf("en" to "See <b>the terms</b> & conditions", "fr" to "Voir <b>les CGU</b> & co"),
        "common:item_one" to mapOf("en" to "{{count}} item", "fr" to "{{count}} article"),
        "common:item_other" to mapOf("en" to "{{count}} items", "fr" to "{{count}} articles"),
        "common:only_fr" to mapOf("fr" to "Seulement"),
    )

    @Test
    fun exportThenParseRoundTripsWithoutLoss() {
        val records = parse(encode("en", "fr", translations))

        assertEquals(listOf("key", "fr"), records.first())
        val rows = records.drop(1).associate { it[0] to it[1] }
        assertEquals("Accueil", rows["common:menu.home"])
        assertEquals("Voir <b>les CGU</b> & co", rows["common:terms"])
        assertEquals("{{count}} article", rows["common:item_one"], "a plural form is a unit of its own")
        assertEquals("{{count}} articles", rows["common:item_other"])
        assertEquals("", rows["common:menu.exit"])
    }

    @Test
    fun markupInAValueIsEscapedText() {
        val xliff = encode("en", "fr", translations)
        assertTrue(xliff.contains("See &lt;b&gt;the terms&lt;/b&gt; &amp; conditions"), xliff)
        assertFalse(xliff.contains("<b>"), "a value's tags must never become XML markup")
    }

    @Test
    fun anEmptyTargetNeedsTranslation() {
        val xliff = encode("en", "fr", translations)
        val unit = xliff.substringAfter("""id="common:menu.exit">""").substringBefore("</trans-unit>")
        assertTrue(unit.contains("""state="needs-translation""""), unit)
    }

    @Test
    fun aKeyWithoutReferenceValueIsLeftOut() {
        assertFalse(encode("en", "fr", translations).contains("common:only_fr"))
    }

    /** What a CAT tool sends back: extra attributes, notes, inline markup inside the target. */
    @Test
    fun carriageReturnsSurviveTheRoundTrip() {
        val windows = mapOf("common:note" to mapOf("en" to "a\r\nb", "fr" to "x\r\ny\rz"))
        val xliff = encode("en", "fr", windows)

        assertTrue("x&#13;\ny&#13;z" in xliff, xliff)
        assertEquals(listOf(listOf("key", "fr"), listOf("common:note", "x\r\ny\rz")), parse(xliff))
    }

    @Test
    fun aMultilineKeyAndSpacedValuesSurviveTheRoundTrip() {
        val spaced = mapOf("Two\nlines\tof a key" to mapOf("en" to " a  b\n c ", "fr" to " x  y\n\tz "))
        val xliff = encode("en", "fr", spaced)

        assertTrue("""xml:space="preserve"""" in xliff, xliff)
        assertEquals(listOf(listOf("key", "fr"), listOf("Two\nlines\tof a key", " x  y\n\tz ")), parse(xliff))
    }

    @Test
    fun controlCharactersSurviveTheRoundTrip() {
        val controls = mapOf("common:ansi" to mapOf("en" to "a\u001B[1mb\u0000", "fr" to "\u000Bx\u001B😀\uFFFF"))
        val xliff = encode("en", "fr", controls)

        assertTrue("""<x id="1" ctype="x-cp-b"/>x""" in xliff, xliff)
        assertEquals(listOf(listOf("key", "fr"), listOf("common:ansi", "\u000Bx\u001B😀\uFFFF")), parse(xliff))
    }

    @Test
    fun aKeyXmlCannotHoldIsRefused() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            encode("en", "fr", mapOf("bad\u0001key" to mapOf("en" to "a")))
        }

        assertTrue("bad?key" in error.message!!, error.message)
    }

    @Test
    fun anExportWithRawCarriageReturnsStillImports() {
        val older = "<xliff version=\"1.2\"><file target-language=\"fr\"><body>" +
            "<trans-unit id=\"k\"><source>a</source><target>x\r\ny</target></trans-unit></body></file></xliff>"

        assertEquals(listOf(listOf("key", "fr"), listOf("k", "x\ny")), parse(older), "XML reads a raw \\r\\n as \\n")
    }

    @Test
    fun aForeignXliffIsRead() {
        val foreign = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2" xmlns:sdl="http://sdl.com/FileTypes/SdlXliff/1.0">
              <file original="x" source-language="en" target-language="de" datatype="plaintext" sdl:tool="Trados">
                <header><note>exported by a tool</note></header>
                <body>
                  <trans-unit id="common:menu.home" approved="yes" sdl:locked="false">
                    <source>Home</source>
                    <target state="translated">Start<g id="1">seite</g></target>
                    <note>reviewed</note>
                  </trans-unit>
                  <trans-unit id="common:menu.exit"><source>Exit</source></trans-unit>
                </body>
              </file>
            </xliff>
        """.trimIndent()

        val records = parse(foreign)
        assertEquals(listOf("key", "de"), records.first())
        assertEquals(listOf("common:menu.home", "Startseite"), records[1])
        assertEquals(listOf("common:menu.exit", ""), records[2])
    }

    /** What a CAT tool saving XLIFF 2.0 sends back. */
    private fun version2(units: String) =
        """<?xml version="1.0" encoding="UTF-8"?><xliff version="2.0" xmlns="urn:oasis:names:tc:xliff:document:2.0" """ +
            """srcLang="en" trgLang="fr"><file id="f1"><group id="g1">$units</group></file></xliff>"""

    @Test
    fun anXliff2FileIsRead() {
        val xliff = version2(
            """
            <unit id="common:menu.home">
              <segment state="translated"><source>Home</source><target>Accueil</target></segment>
            </unit>
            <unit id="common:two">
              <segment><source>One.</source><target>Un.</target></segment>
              <ignorable><source> </source></ignorable>
              <segment><source>Two.</source><target>Deux.</target></segment>
            </unit>
            <unit id="common:moved">
              <segment><source>A.</source><target order="3">A2.</target></segment>
              <ignorable><source> </source></ignorable>
              <segment><source>B.</source><target order="1">B2.</target></segment>
            </unit>
            """,
        )

        assertEquals(
            listOf(
                listOf("key", "fr"),
                listOf("common:menu.home", "Accueil"),
                listOf("common:two", "Un. Deux."),
                listOf("common:moved", "B2. A2."),
            ),
            parse(xliff),
        )
    }

    @Test
    fun anXliff2CodeIsPutBack() {
        val xliff = version2(
            """
            <unit id="k">
              <originalData><data id="d1">{{count}}</data><data id="d2">&lt;b&gt;</data><data id="d3">&lt;/b&gt;</data></originalData>
              <segment><source><ph id="1" dataRef="d1"/></source><target><pc id="2" dataRefStart="d2" dataRefEnd="d3"><ph id="1" dataRef="d1"/></pc> <mrk id="m">objets</mrk><cp hex="001B"/></target></segment>
            </unit>
            """,
        )

        assertEquals(listOf("k", "<b>{{count}}</b> objets\u001B"), parse(xliff)[1])
    }

    @Test
    fun anXliff2UnitThatCannotBeReadWholeStaysEmpty() {
        val xliff = version2(
            """
            <unit id="half">
              <segment><source>One.</source><target>Un.</target></segment>
              <segment><source>Two.</source></segment>
            </unit>
            <unit id="code"><segment><source>a</source><target>x<ph id="1"/></target></segment></unit>
            """,
        )

        assertEquals(listOf(listOf("key", "fr"), listOf("half", ""), listOf("code", "")), parse(xliff))
    }

    @Test
    fun aFileIsReadInTheEncodingItDeclares() {
        val xliff = """<?xml version="1.0" encoding="ISO-8859-1"?><xliff version="1.2"><file target-language="fr"><body>""" +
            """<trans-unit id="k"><source>summer</source><target>été</target></trans-unit></body></file></xliff>"""

        assertEquals(listOf("k", "été"), parse(xliff.toByteArray(Charsets.ISO_8859_1))[1])
    }

    @Test
    fun externalEntitiesAreRefused() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE xliff [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
            <xliff version="1.2"><file target-language="fr"><body>
              <trans-unit id="k"><source>a</source><target>&secret;</target></trans-unit>
            </body></file></xliff>
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) { parse(xxe) }
    }

    @Test
    fun malformedXmlOrNoUnitIsAnError() {
        assertThrows(IllegalArgumentException::class.java) { parse("<xliff><file") }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""<xliff version="1.2"><file target-language="fr"><body/></file></xliff>""")
        }
    }
}
