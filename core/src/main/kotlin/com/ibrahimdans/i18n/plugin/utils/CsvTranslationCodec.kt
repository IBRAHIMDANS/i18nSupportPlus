package com.ibrahimdans.i18n.plugin.utils

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets

/**
 * Pure CSV codec and import-plan computation for translation export/import.
 *
 * Format: first column is the full key ("ns:path.to.key" or "path.to.key"),
 * one column per locale. RFC 4180 escaping: fields containing commas, quotes
 * or newlines are quoted, embedded quotes are doubled. A file is written with
 * commas and read with commas, semicolons or tabs, whichever its header uses:
 * a spreadsheet in a French or German locale saves `;`.
 *
 * No IntelliJ dependency on purpose — everything here is unit-testable.
 */
object CsvTranslationCodec {

    const val KEY_COLUMN = "key"

    /** UTF-8 byte order mark as decoded into a string, written by Excel and Notepad. */
    private const val BOM = '\uFEFF'

    private const val SEPARATORS = ",;\t"

    /** What makes a spreadsheet run a cell as a formula. */
    private const val FORMULA_STARTS = "=+-@\t\r"

    /** One value to write during import: [key] in [locale] goes from [current], null when it has none, to [value]. */
    data class ImportEntry(val key: String, val locale: String, val value: String, val current: String?) {
        val isCreation: Boolean get() = current.isNullOrEmpty()
    }

    /**
     * What an import would do, computed by diffing the CSV against the project.
     * Unknown keys and unknown locale columns are reported, never written:
     * a translator's typo must not create keys silently.
     */
    data class ImportPlan(
        val entries: List<ImportEntry>,
        val ignoredKeys: List<String>,
        val ignoredColumns: List<String>,
    )

    // ── Encoding ──────────────────────────────────────────────────────────────

    /**
     * Encodes [translations] (key → locale → value) as CSV with the header
     * `key,<locales...>`. Rows are sorted by key for stable diffs.
     */
    fun encode(locales: List<String>, translations: Map<String, Map<String, String>>): String {
        val header = listOf(KEY_COLUMN) + locales
        val rows = translations.keys.sorted().map { key ->
            (listOf(key) + locales.map { locale -> translations[key]?.get(locale) ?: "" }).map(::guardFormula)
        }
        return encodeRows(listOf(header) + rows)
    }

    /** [rows] as CSV, each field quoted when it needs to be. */
    fun encodeRows(rows: List<List<String>>): String =
        rows.joinToString("\r\n") { row -> row.joinToString(",") { escape(it) } }

    /**
     * [text] kept a text by a spreadsheet: an apostrophe is put before what it would run as a formula.
     * A text already starting with apostrophes then such a character gets one more, so that
     * [unguardFormula] gives every text back as it was.
     */
    fun guardFormula(text: String): String = if (isFormulaLike(text)) "'$text" else text

    private fun unguardFormula(cell: String): String =
        if (cell.startsWith('\'') && isFormulaLike(cell)) cell.substring(1) else cell

    private fun isFormulaLike(text: String): Boolean =
        text.firstOrNull { it != '\'' }?.let { it in FORMULA_STARTS } == true

    private fun escape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' })
            "\"" + field.replace("\"", "\"\"") + "\""
        else field

    // ── Parsing ───────────────────────────────────────────────────────────────

    /**
     * The text of a CSV file.
     *
     * @throws IllegalArgumentException when it is not UTF-8: a spreadsheet's legacy encoding would
     *         otherwise import every accented letter as a replacement character.
     */
    fun decode(bytes: ByteArray): String =
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException(CoreMessages.message("csv.error.not.utf8"), e)
        }

    /**
     * Parses CSV [text] into records. Handles quoted fields containing commas,
     * doubled quotes and newlines. Accepts both \r\n and \n line endings. The separator is the first of `,`, `;`
     * and tab found in the header, and the apostrophe [guardFormula] added is removed.
     *
     * A leading byte order mark is dropped: Excel saves "CSV UTF-8" with one,
     * so a file the plugin exported and the translator edited came back with a
     * first cell of `\uFEFFkey` and was refused as an invalid header.
     *
     * @throws IllegalArgumentException on malformed input (unterminated quote,
     *         or a stray quote in the middle of an unquoted field).
     */
    fun parse(text: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        val record = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = if (text.startsWith(BOM)) 1 else 0
        val separator = separatorOf(text, i)

        fun endField() { record.add(unguardFormula(field.toString())); field.clear() }
        fun endRecord() { endField(); records.add(record.toList()); record.clear() }

        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes -> when {
                    c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                    c == '"' -> inQuotes = false
                    else -> field.append(c)
                }
                c == '"' -> {
                    require(field.isEmpty()) { CoreMessages.message("csv.error.quote.inside.field", i) }
                    inQuotes = true
                }
                c == separator -> endField()
                c == '\r' && i + 1 < text.length && text[i + 1] == '\n' -> { endRecord(); i++ }
                c == '\n' -> endRecord()
                else -> field.append(c)
            }
            i++
        }
        require(!inQuotes) { CoreMessages.message("csv.error.unterminated.quote") }
        if (field.isNotEmpty() || record.isNotEmpty()) endRecord()

        // Drop trailing fully-empty records (file ending with a newline).
        return records.filterNot { rec -> rec.all { it.isEmpty() } }
    }

    /** The first separator of the header line, outside quotes; a comma for a header of one column. */
    private fun separatorOf(text: String, start: Int): Char {
        var inQuotes = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                c == '"' -> inQuotes = !inQuotes
                inQuotes -> Unit
                c in SEPARATORS -> return c
                c == '\r' || c == '\n' -> break
            }
        }
        return ','
    }

    // ── Import plan ───────────────────────────────────────────────────────────

    /**
     * Diffs parsed CSV [records] against the project's [existing] translations
     * (key → locale → value) and [knownLocales].
     *
     * Rules:
     *  - header must start with the "key" column;
     *  - a column whose name is not a known locale is ignored and reported;
     *  - a row whose key does not exist in the project is ignored and reported;
     *  - an empty CSV cell means "no change" (never erases a translation);
     *  - a cell equal to the current value is a no-op;
     *  - otherwise the entry is planned, flagged as creation when the locale
     *    currently has no value for that key.
     *
     * @throws IllegalArgumentException when the header is missing or lacks the key column.
     */
    fun computeImportPlan(
        existing: Map<String, Map<String, String>>,
        knownLocales: List<String>,
        records: List<List<String>>,
    ): ImportPlan {
        require(records.isNotEmpty()) { CoreMessages.message("csv.error.no.header") }
        val header = records.first()
        require(header.firstOrNull() == KEY_COLUMN) {
            CoreMessages.message("csv.error.first.column", KEY_COLUMN, header.firstOrNull() ?: "")
        }

        val localeColumns = header.drop(1)
        val ignoredColumns = localeColumns.filterNot { it in knownLocales }

        val entries = mutableListOf<ImportEntry>()
        val ignoredKeys = mutableListOf<String>()

        for (record in records.drop(1)) {
            val key = record.firstOrNull().orEmpty()
            if (key.isEmpty()) continue
            val currentValues = existing[key]
            if (currentValues == null) {
                ignoredKeys.add(key)
                continue
            }
            localeColumns.forEachIndexed { idx, locale ->
                if (locale !in knownLocales) return@forEachIndexed
                val value = record.getOrNull(idx + 1).orEmpty()
                if (value.isEmpty()) return@forEachIndexed
                val current = currentValues[locale]
                if (value != current) {
                    entries.add(ImportEntry(key, locale, value, current))
                }
            }
        }
        return ImportPlan(entries, ignoredKeys, ignoredColumns)
    }
}
