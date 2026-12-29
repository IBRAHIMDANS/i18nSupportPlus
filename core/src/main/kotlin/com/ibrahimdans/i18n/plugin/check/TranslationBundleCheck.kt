package com.ibrahimdans.i18n.plugin.check

import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.MessagePlaceholders

/**
 * What an export says about a key, in the order a report lists it: first what is wrong with a translation
 * ([isProblem]), then what the translators changed on the platform, which the import can bring in.
 */
enum class BundleProblemKind(private val messageKey: String, val isProblem: Boolean = true) {
    MISSING("bundle.kind.missing"),
    VARIABLES("bundle.kind.variables"),
    PLURALS("bundle.kind.plurals"),

    /** A text the export, or a spreadsheet on the way, damaged: see [ValueText.repaired]. */
    DAMAGED("bundle.kind.damaged"),
    UNTRANSLATED("bundle.kind.untranslated"),

    /** A single word left as the source: an oversight (`Save`) or the same word in both languages (`Email`). */
    TO_REVIEW("bundle.kind.toReview"),

    /** The reference text was edited on the platform: the project still holds the earlier one. */
    SOURCE_CHANGED("bundle.kind.sourceChanged", isProblem = false),

    /** A key of the project the export holds under another name, with the same reference text. */
    RENAMED("bundle.kind.renamed", isProblem = false),

    /** A key the project does not have yet: added on the platform. */
    NEW("bundle.kind.new", isProblem = false);

    val label: String get() = CoreMessages.message(messageKey)
}

/**
 * One finding on [key] in [locales] — several for a new or renamed key — with the [source] text and the [value]
 * exported. [previousKey] is the project's name of a [BundleProblemKind.RENAMED] key.
 */
data class BundleProblem(
    val kind: BundleProblemKind,
    val locales: List<String>,
    val key: String,
    val source: String = "",
    val value: String = "",
    val detail: String = "",
    val previousKey: String? = null,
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
        appendLine(CoreMessages.message("bundle.report.summary", reference, locales.joinToString(", "), problems.count { it.kind.isProblem }.toString()))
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
        CsvTranslationCodec.encodeRows(listOf(COLUMNS.map { CoreMessages.message(it) }) + problems.map { cells(it).map(CsvTranslationCodec::guardFormula) })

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
    }
}

/**
 * Compares an export with the project before it is imported, on [LocaleCheck]'s and [ValueCheck]'s rules.
 * The source text is the project's reference value, or the export's for a key the project lacks.
 */
object TranslationBundleCheck {

    /** Stands for the project's reference: the export may hold a file of the same locale, checked like the others. */
    private const val REFERENCE = "\u0000reference"

    // `%date%` before `%d`, which would be read in it.
    private val VARIABLE = Regex("""\{+[^{}]*\}+|${MessagePlaceholders.SYMFONY}|%[0-9]*\$?[sd]""")

    /** What holds no word to translate: a variable, `:name` and `%name%` included. */
    private val WORDLESS = Regex("""\{+[^{}]*\}+|""" + MessagePlaceholders.UNBRACED)

    /** The variables [text] holds, as written: `{{count}}`, `{name}`, `%name%`, `%s`. */
    fun variablesOf(text: String): Set<String> = VARIABLE.findAll(text).mapTo(LinkedHashSet()) { it.value }

    /**
     * [project] is the project's key -> locale -> value map and [reference] its reference locale.
     * [usedByCode] gives those of the keys it is asked that the code uses: a new key nothing uses yet says so.
     * [pluralLocale] resolves an alias, as in [LocaleCheck].
     *
     * The export is taken as the platform's word: a key the project lacks is new, a project key it lacks
     * whose reference text a new key holds was renamed, a reference text that differs was edited. A project
     * key the export lacks otherwise is missing from it: never deleted on the strength of an export.
     */
    fun run(
        bundle: TranslationBundle,
        project: Map<String, Map<String, String>>,
        reference: String,
        usedByCode: (Collection<String>) -> Set<String>,
        pluralLocale: (String) -> String = { it },
    ): BundleReport {
        val bundleReference = LocaleMatching.pick(reference, bundle.locales)
        val newKeys = newKeys(bundle.translations.keys, project.keys)
        val renames = renames(newKeys, bundle, project, reference, bundleReference)
        val compared = (project.keys - renames.values.toSet() + bundle.translations.keys).associateWith { key ->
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
        for ((locale, found) in ValueCheck.run(compared, REFERENCE, unbraced = true)) {
            if (locale == REFERENCE) continue
            found.groupBy({ it.key }, { it.message }).mapTo(problems) { (key, messages) ->
                problem(BundleProblemKind.VARIABLES, locale, key, messages.joinToString("; "))
            }
        }
        for ((key, values) in bundle.translations) {
            values.filterValues { ValueText.hasLostCharacter(it) || ValueText.repaired(it) != null }.mapTo(problems) { (locale, value) ->
                val detail = ValueText.repaired(value)?.let { CoreMessages.message("bundle.detail.shouldRead", it) }.orEmpty()
                problem(BundleProblemKind.DAMAGED, locale, key, detail)
            }
        }
        for (locale in bundle.locales.filter { languageOf(it) != languageOf(reference) }) {
            for ((key, values) in compared) {
                val value = values[locale]?.takeIf { it.trim() == values[REFERENCE]?.trim() } ?: continue
                problems += problem(sameTextKind(value) ?: continue, locale, key)
            }
        }
        if (bundleReference != null) {
            for (key in project.keys.filter { it in bundle.translations }) {
                val edited = bundle.translations.getValue(key)[bundleReference]?.takeIf { it.isNotBlank() } ?: continue
                val current = project.getValue(key)[reference] ?: continue
                if (edited.trim() != current.trim()) problems += BundleProblem(BundleProblemKind.SOURCE_CHANGED, listOf(bundleReference), key, current, edited)
            }
        }
        for ((key, previous) in renames) {
            val exported = bundle.translations.getValue(key)
            problems += BundleProblem(
                BundleProblemKind.RENAMED, exported.keys.sorted(), key, project.getValue(previous)[reference].orEmpty(),
                exported[bundleReference].orEmpty(), CoreMessages.message("bundle.detail.renamedFrom", previous), previous,
            )
        }
        val added = newKeys - renames.keys
        val used = if (added.isEmpty()) emptySet() else usedByCode(added)
        added.mapTo(problems) { key ->
            val exported = bundle.translations.getValue(key)
            BundleProblem(
                BundleProblemKind.NEW, exported.keys.sorted(), key, value = exported[bundleReference] ?: exported.values.first(),
                detail = if (key in used) "" else CoreMessages.message("bundle.detail.notUsed"),
            )
        }
        return BundleReport(reference, bundle.locales, problems.sortedWith(compareBy({ it.kind }, { it.locale }, { it.key })), bundle.unread)
    }

    /** The keys of [exported] the project lacks: a form of one of its plurals is not one. */
    private fun newKeys(exported: Set<String>, project: Set<String>): Set<String> {
        val bases = project.mapNotNullTo(HashSet(), PluralKey::groupBase)
        return exported.filterTo(sortedSetOf()) { key -> key !in project && PluralKey.groupBase(key)?.let { it in bases || it in project } != true }
    }

    /**
     * New key -> the project key it renames: a project key the export lacks, holding the very reference text
     * the new key holds, when that text names one key on each side. Plural forms are left out: a group is
     * more than one text.
     */
    private fun renames(
        newKeys: Set<String>,
        bundle: TranslationBundle,
        project: Map<String, Map<String, String>>,
        reference: String,
        bundleReference: String?,
    ): Map<String, String> {
        if (bundleReference == null) return emptyMap()
        val exportedBases = bundle.translations.keys.mapNotNullTo(HashSet(), PluralKey::groupBase)
        val removed = project.keys.filter { it !in bundle.translations && it !in exportedBases && PluralKey.groupBase(it) == null }
            .groupBy { project.getValue(it)[reference]?.trim().orEmpty() }
        return newKeys.filter { PluralKey.groupBase(it) == null }
            .groupBy { bundle.translations.getValue(it)[bundleReference]?.trim().orEmpty() }
            .filterKeys { it.isNotEmpty() }
            .mapNotNull { (text, added) -> removed[text]?.singleOrNull()?.takeIf { added.size == 1 }?.let { added.single() to it } }
            .toMap()
    }

    /** What a [value] left as the source is, or null without a word to translate: `{{name}}`, `:name` or `12 %` is the same everywhere. */
    private fun sameTextKind(value: String): BundleProblemKind? {
        val text = value.replace(WORDLESS, " ")
        return when {
            isSentence(text) -> BundleProblemKind.UNTRANSLATED
            text.any { it.isLetter() } -> BundleProblemKind.TO_REVIEW
            else -> null
        }
    }

    private fun languageOf(locale: String): String = locale.substringBefore('-').substringBefore('_').lowercase()
}
