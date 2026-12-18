package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching

/** What can be wrong with an exported translation, in the order a report lists it. */
enum class BundleProblemKind(private val messageKey: String) {
    MISSING("bundle.kind.missing"),
    VARIABLES("bundle.kind.variables"),
    PLURALS("bundle.kind.plurals"),
    UNKNOWN("bundle.kind.unknown"),
    UNTRANSLATED("bundle.kind.untranslated"),

    /** A single word left as the source: an oversight (`Save`) or the same word in both languages (`Email`). */
    TO_REVIEW("bundle.kind.toReview");

    val label: String get() = CoreMessages.message(messageKey)
}

/** One problem of [key] in [locales] — several only for an unknown key — with the [source] text and the [value] exported. */
data class BundleProblem(
    val kind: BundleProblemKind,
    val locales: List<String>,
    val key: String,
    val source: String = "",
    val value: String = "",
    val detail: String = "",
) {
    val locale: String get() = locales.joinToString(", ")
}

/** What an export gets wrong, compared to the project's [reference] locale. */
data class BundleReport(
    val reference: String,
    val locales: List<String>,
    val problems: List<BundleProblem>,
    val unread: List<String> = emptyList(),
) {
    /** The report as Markdown, a table per kind of problem: to paste in a ticket. */
    fun toMarkdown(): String = buildString {
        appendLine("# ${CoreMessages.message("bundle.report.title")}")
        appendLine()
        appendLine(CoreMessages.message("bundle.report.summary", reference, locales.joinToString(", "), problems.size.toString()))
        if (unread.isNotEmpty()) {
            appendLine()
            appendLine(CoreMessages.message("bundle.report.unread", unread.joinToString(", ")))
        }
        for ((kind, found) in problems.groupBy { it.kind }.toSortedMap()) {
            appendLine()
            appendLine("## ${kind.label} (${found.size})")
            appendLine()
            appendLine(COLUMNS.drop(1).joinToString(" | ", "| ", " |") { CoreMessages.message(it) })
            appendLine(COLUMNS.drop(1).joinToString(" | ", "| ", " |") { "---" })
            found.forEach { appendLine(cells(it).drop(1).joinToString(" | ", "| ", " |", transform = ::markdownCell)) }
        }
    }

    /** The report as CSV, a row per problem: for a spreadsheet. */
    fun toCsv(): String =
        CsvTranslationCodec.encodeRows(listOf(COLUMNS.map { CoreMessages.message(it) }) + problems.map { cells(it).map(::spreadsheetCell) })

    companion object {
        private val COLUMNS = listOf(
            "bundle.column.kind", "bundle.column.locale", "bundle.column.key", "bundle.column.source", "bundle.column.value", "bundle.column.detail",
        )

        /** The names of the columns of [cells]. */
        fun columns(): List<String> = COLUMNS.map { CoreMessages.message(it) }

        /** [problem] as a row: kind, locale, key, source, value, detail. */
        fun cells(problem: BundleProblem): List<String> =
            listOf(problem.kind.label, problem.locale, problem.key, problem.source, problem.value, problem.detail)

        /** Escaped so that a text holding `|`, a tag or a line break stays in its cell, as written. */
        private fun markdownCell(text: String): String =
            text.replace("\\", "\\\\").replace("|", "\\|").replace("<", "&lt;").replace(Regex("\\R"), "<br>")

        /** A text a spreadsheet would run as a formula is kept a text: the export comes from outside the project. */
        private fun spreadsheetCell(text: String): String = if (text.firstOrNull() in FORMULA_STARTS) "'$text" else text

        private val FORMULA_STARTS = setOf('=', '+', '-', '@', '\t', '\r')
    }
}

/**
 * Compares an export with the project before it is imported, on [LocaleCheck]'s and [ValueCheck]'s rules.
 * The source text is the project's reference value, or the export's for a key the project lacks.
 */
object TranslationBundleCheck {

    /** Stands for the project's reference: the export may hold a file of the same locale, checked like the others. */
    private const val REFERENCE = "\u0000reference"

    private val VARIABLE = Regex("""\{+[^{}]*\}+|%[0-9]*\$?[sd]""")

    /** The variables [text] holds, as written: `{{count}}`, `{name}`, `%s`. */
    fun variablesOf(text: String): Set<String> = VARIABLE.findAll(text).mapTo(LinkedHashSet()) { it.value }

    /**
     * [project] is the project's key -> locale -> value map and [reference] its reference locale.
     * [usedByCode] gives those of the keys it is asked that the code uses: a key neither in the project nor in the
     * code is unknown, and reported for that only. [pluralLocale] resolves an alias, as in [LocaleCheck].
     */
    fun run(
        bundle: TranslationBundle,
        project: Map<String, Map<String, String>>,
        reference: String,
        usedByCode: (Collection<String>) -> Set<String>,
        pluralLocale: (String) -> String = { it },
    ): BundleReport {
        val unknown = unknownKeys(bundle.translations.keys, project.keys, usedByCode)
        val bundleReference = LocaleMatching.pick(reference, bundle.locales)
        val compared = (project.keys + bundle.translations.keys - unknown).associateWith { key ->
            val exported = bundle.translations[key].orEmpty()
            val source = project[key]?.get(reference) ?: exported[bundleReference]
            if (source == null) exported else exported + (REFERENCE to source)
        }.filterValues { it.isNotEmpty() }
        fun source(key: String) = ValueCheck.referenceKeyOf(key) { compared[it]?.get(REFERENCE) != null }
            ?.let { compared[it]?.get(REFERENCE) }.orEmpty()
        fun problem(kind: BundleProblemKind, locale: String, key: String, detail: String = "") =
            BundleProblem(kind, listOf(locale), key, source(key), compared[key]?.get(locale).orEmpty(), detail)

        val problems = mutableListOf<BundleProblem>()
        for (locale in LocaleCheck.run(compared, REFERENCE, pluralLocale).filter { it.locale != REFERENCE }) {
            val held = compared.filterValues { locale.locale in it }.keys.mapNotNullTo(HashSet(), PluralKey::groupBase)
            locale.missing.mapTo(problems) { key ->
                // A form missing beside others is a plural to complete; without any, the key itself is missing.
                val kind = if (PluralKey.groupBase(key) in held) BundleProblemKind.PLURALS else BundleProblemKind.MISSING
                problem(kind, locale.locale, key)
            }
            locale.empty.mapTo(problems) { problem(BundleProblemKind.UNTRANSLATED, locale.locale, it, CoreMessages.message("bundle.detail.empty")) }
        }
        for ((locale, found) in ValueCheck.run(compared, REFERENCE)) {
            if (locale == REFERENCE) continue
            found.groupBy({ it.key }, { it.message }).mapTo(problems) { (key, messages) ->
                problem(BundleProblemKind.VARIABLES, locale, key, messages.joinToString("; "))
            }
        }
        for (locale in bundle.locales.filter { languageOf(it) != languageOf(reference) }) {
            for ((key, values) in compared) {
                val value = values[locale]?.takeIf { it.trim() == values[REFERENCE]?.trim() } ?: continue
                problems += problem(sameTextKind(value) ?: continue, locale, key)
            }
        }
        unknown.mapTo(problems) { key ->
            val exported = bundle.translations.getValue(key)
            BundleProblem(BundleProblemKind.UNKNOWN, exported.keys.sorted(), key, value = exported[bundleReference] ?: exported.values.first())
        }
        return BundleReport(reference, bundle.locales, problems.sortedWith(compareBy({ it.kind }, { it.locale }, { it.key })), bundle.unread)
    }

    /** The keys of [exported] that are neither in [project] — a form of one of its plurals is — nor used by the code. */
    private fun unknownKeys(exported: Set<String>, project: Set<String>, usedByCode: (Collection<String>) -> Set<String>): Set<String> {
        val bases = project.mapNotNullTo(HashSet(), PluralKey::groupBase)
        val candidates = exported.filter { key -> key !in project && PluralKey.groupBase(key)?.let { it in bases || it in project } != true }
        return if (candidates.isEmpty()) emptySet() else candidates.toSet() - usedByCode(candidates)
    }

    /** What a [value] left as the source is, or null without a word to translate: `{{name}}` or `12 %` is the same everywhere. */
    private fun sameTextKind(value: String): BundleProblemKind? {
        val text = value.replace(VARIABLE, " ")
        return when {
            isSentence(text) -> BundleProblemKind.UNTRANSLATED
            text.any { it.isLetter() } -> BundleProblemKind.TO_REVIEW
            else -> null
        }
    }

    private fun languageOf(locale: String): String = locale.substringBefore('-').substringBefore('_').lowercase()
}
