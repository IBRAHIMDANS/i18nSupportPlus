package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.computeImportPlan
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.encode
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.parse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CsvTranslationCodecTest {

    private val translations = mapOf(
        "common:menu.home" to mapOf("en" to "Home", "fr" to "Accueil"),
        "common:menu.exit" to mapOf("en" to "Exit, now", "fr" to ""),
        "profile:bio" to mapOf("en" to "He said \"hi\"", "fr" to "Ligne 1\nLigne 2"),
    )

    // ── Round-trip ────────────────────────────────────────────────────────────

    @Test
    fun exportThenParseRoundTripsWithoutLoss() {
        val csv = encode(listOf("en", "fr"), translations)
        val records = parse(csv)

        assertEquals(listOf("key", "en", "fr"), records.first())
        assertEquals(4, records.size)
        assertEquals(listOf("common:menu.exit", "Exit, now", ""), records[1])
        assertEquals(listOf("common:menu.home", "Home", "Accueil"), records[2])
        assertEquals(listOf("profile:bio", "He said \"hi\"", "Ligne 1\nLigne 2"), records[3])
    }

    @Test
    fun escapesCommaQuoteAndNewline() {
        val csv = encode(listOf("en"), mapOf("k" to mapOf("en" to "a,b\"c\nd")))
        assertTrue(csv.contains("\"a,b\"\"c\nd\""))
    }

    @Test
    fun parseAcceptsUnixLineEndings() {
        val records = parse("key,en\nk1,v1\nk2,v2\n")
        assertEquals(3, records.size)
        assertEquals(listOf("k2", "v2"), records.last())
    }

    @Test
    fun parseIgnoresALeadingByteOrderMark() {
        val csv = encode(listOf("en", "fr"), translations)

        assertEquals(parse(csv), parse("\uFEFF" + csv))
    }

    @Test
    fun parseRejectsMalformedInput() {
        assertThrows(IllegalArgumentException::class.java) { parse("key,en\nk1,\"unterminated") }
        assertThrows(IllegalArgumentException::class.java) { parse("key,en\nk1,val\"ue") }
    }

    // ── Separators ────────────────────────────────────────────────────────────

    @Test
    fun aSemicolonFileIsImported() {
        val records = parse("\uFEFFkey;en;fr\r\ncommon:menu.home;Home, sweet home;\"Accueil ; maison\"\r\n;;\r\n")

        assertEquals(listOf(listOf("key", "en", "fr"), listOf("common:menu.home", "Home, sweet home", "Accueil ; maison")), records)
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)
        assertEquals(listOf("Home, sweet home", "Accueil ; maison"), plan.entries.map { it.value })
    }

    @Test
    fun aTabSeparatedFileIsImported() {
        val records = parse("\"key\"\ten\ncommon:menu.home\tHome; still, one cell\n")

        assertEquals(listOf(listOf("key", "en"), listOf("common:menu.home", "Home; still, one cell")), records)
    }

    @Test
    fun aHeaderOfOneColumnIsReadWithCommas() {
        assertEquals(listOf(listOf("key"), listOf("a", "b;c")), parse("key\na,b;c"))
    }

    // ── Formula guard ─────────────────────────────────────────────────────────

    @Test
    fun aValueASpreadsheetWouldRunIsGuardedAndReadsBackAsItWas() {
        val values = listOf("=SUM(A1)", "-5 %", "+33", "@here", "'=quoted", "''-", "'plain", "'", "a=b")

        for (value in values) {
            val csv = encode(listOf("en"), mapOf("k" to mapOf("en" to value)))
            assertEquals(listOf("k", value), parse(csv)[1], value)
        }
        assertTrue(encode(listOf("en"), mapOf("k" to mapOf("en" to "=SUM(A1)"))).endsWith("k,'=SUM(A1)"))
        assertTrue(encode(listOf("en"), mapOf("k" to mapOf("en" to "-5 %"))).endsWith("k,'-5 %"))
    }

    // ── Decoding ──────────────────────────────────────────────────────────────

    @Test
    fun aFileThatIsNotUtf8IsRefused() {
        assertEquals("key,fr\nk,été", CsvTranslationCodec.decode("key,fr\nk,été".toByteArray(Charsets.UTF_8)))
        assertThrows(IllegalArgumentException::class.java) {
            CsvTranslationCodec.decode("key,fr\nk,été".toByteArray(Charsets.ISO_8859_1))
        }
    }

    // ── Import plan ───────────────────────────────────────────────────────────

    @Test
    fun plansUpdatesAndCreationsSeparately() {
        val records = listOf(
            listOf("key", "en", "fr"),
            listOf("common:menu.home", "Home v2", "Accueil"),
            listOf("common:menu.exit", "Exit, now", "Quitter"),
        )
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)

        assertEquals(2, plan.entries.size)
        val update = plan.entries.first { it.key == "common:menu.home" }
        assertEquals("Home v2", update.value)
        assertEquals(false, update.isCreation)
        val creation = plan.entries.first { it.key == "common:menu.exit" }
        assertEquals("fr", creation.locale)
        assertEquals(true, creation.isCreation)
    }

    @Test
    fun unknownKeysAreIgnoredAndReportedNeverCreated() {
        val records = listOf(
            listOf("key", "en"),
            listOf("typo:menu.hom", "Oops"),
        )
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("typo:menu.hom"), plan.ignoredKeys)
    }

    @Test
    fun unknownLocaleColumnsAreIgnoredAndReported()  {
        val records = listOf(
            listOf("key", "en", "klingon"),
            listOf("common:menu.home", "Home", "tlhIngan"),
        )
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("klingon"), plan.ignoredColumns)
    }

    @Test
    fun emptyCellsNeverEraseExistingTranslations() {
        val records = listOf(
            listOf("key", "en", "fr"),
            listOf("common:menu.home", "", ""),
        )
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)
        assertTrue(plan.entries.isEmpty())
    }

    @Test
    fun identicalValuesAreNoOps() {
        val records = listOf(
            listOf("key", "en", "fr"),
            listOf("common:menu.home", "Home", "Accueil"),
        )
        val plan = computeImportPlan(translations, listOf("en", "fr"), records)
        assertTrue(plan.entries.isEmpty())
    }

    @Test
    fun rejectsHeaderWithoutKeyColumn() {
        assertThrows(IllegalArgumentException::class.java) {
            computeImportPlan(translations, listOf("en"), listOf(listOf("clef", "en")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            computeImportPlan(translations, listOf("en"), emptyList())
        }
    }

    @Test
    fun headerErrorNamesTheColumnRead() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            computeImportPlan(translations, listOf("en"), listOf(listOf("clé", "en")))
        }

        assertTrue(error.message!!.contains("'clé'"), error.message)
        assertTrue(error.message!!.contains("'key'"), error.message)
    }
}
