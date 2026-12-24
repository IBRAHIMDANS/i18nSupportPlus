package com.ibrahimdans.i18n.plugin.history

import com.ibrahimdans.i18n.ParsedFormat
import com.ibrahimdans.i18n.plugin.format.ParsedNode
import com.ibrahimdans.i18n.plugin.format.SymfonyCatalogue
import com.ibrahimdans.i18n.plugin.tree.Tree
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the git history of a translation file and of its reference file, parses each version with
 * the `core` parsers and hands the two histories to [TranslationFreshness]. Files of a format `core`
 * does not parse (TypeScript and JavaScript catalogues) have no answer: an empty result.
 *
 * Both files are read at the same commits — those that touched either — so that a version of one is
 * comparable in time with a version of the other. A history cut by [limit] or by a shallow clone is
 * [FileHistory.truncated]. A file moved or renamed is followed under its earlier names. Results are kept by HEAD commit: the next commit recomputes, a repeated
 * question on the same HEAD costs nothing. [checkCancelled] is called between commits.
 */
class TranslationHistoryLoader(
    private val reader: GitHistoryReader,
    private val limit: Int = DEFAULT_DEPTH,
    private val checkCancelled: () -> Unit = {},
) {
    private class Entry(val head: String, val result: Map<List<String>, KeyFreshness>)

    private val cache = ConcurrentHashMap<Triple<Path, String, String>, Entry>()

    /**
     * The result kept for these files on the current HEAD, without reading anything but HEAD; null when none.
     * Empty without a HEAD, as [freshness] would answer: a read would keep nothing and be asked again forever.
     */
    fun cached(root: Path, reference: String, translation: String): Map<List<String>, KeyFreshness>? {
        val head = reader.head(root) ?: return emptyMap()
        return cache[Triple(root, reference, translation)]?.takeIf { it.head == head }?.result
    }

    /**
     * The freshness of each key of [translation] against [reference], both paths relative to [root].
     * Empty outside a repository, without commits, or for a format `core` does not parse.
     */
    fun freshness(root: Path, reference: String, translation: String): Map<List<String>, KeyFreshness> {
        val head = reader.head(root) ?: return emptyMap()
        val key = Triple(root, reference, translation)
        cache[key]?.takeIf { it.head == head }?.let { return it.result }
        val result = compute(root, reference, translation)
        cache[key] = Entry(head, result)
        return result
    }

    private fun compute(root: Path, reference: String, translation: String): Map<List<String>, KeyFreshness> {
        val (referenceFormat, translationFormat) = formatsOf(reference, translation) ?: return emptyMap()
        val referenceNames = namesOf(root, reference)
        val translationNames = namesOf(root, translation)
        val newestFirst = reader.commits(root, (referenceNames + translationNames).distinct(), limit)
        if (newestFirst.isEmpty()) return emptyMap()
        val commits = newestFirst.asReversed()
        val truncated = newestFirst.size >= limit || reader.isShallow(root)
        return TranslationFreshness.evaluate(
            history(root, referenceNames, referenceFormat, commits, truncated),
            history(root, translationNames, translationFormat, commits, truncated),
        )
    }

    /** [path] and its earlier names, newest first, as far as they are of the same extension. */
    private fun namesOf(root: Path, path: String): List<String> =
        listOf(path) + reader.previousPaths(root, path, limit).takeWhile { extensionOf(it) == extensionOf(path) }

    private fun history(root: Path, names: List<String>, format: ParsedFormat, commits: List<String>, truncated: Boolean): FileHistory {
        val extension = extensionOf(names.first())
        val versions = mutableListOf<TranslationVersion>()
        var previousText: String? = null
        var previousValues: Map<List<String>, String> = emptyMap()
        commits.forEachIndexed { order, commit ->
            checkCancelled()
            val text = names.firstNotNullOfOrNull { reader.contentAt(root, commit, it) }
            // A commit that left the file as it was: same values, no parse.
            if (text != previousText) {
                // A version that does not parse (a merge in progress committed by mistake) is skipped.
                val values = if (text == null) emptyMap() else format.parse(text, extension)?.let { flatten(it, extension) } ?: return@forEachIndexed
                previousValues = values
                previousText = text
            }
            versions += TranslationVersion(commit, order, previousValues)
        }
        return FileHistory(versions, truncated)
    }

    /** The texts of [tree] by key path. A blank one or a `null` is no value yet: filling it is no change of the source. */
    private fun flatten(tree: Tree<ParsedNode>, extension: String): Map<List<String>, String> {
        val result = linkedMapOf<List<String>, String>()
        fun walk(node: Tree<ParsedNode>, path: List<String>) {
            if (node.isTree()) node.entries().orEmpty().forEach { (name, child) -> walk(child, path + name) }
            else node.value().takeUnless { extension in WITH_NULL && isNull(it) }?.value?.let { if (path.isNotEmpty() && it.isNotBlank()) result[path] = it }
        }
        walk(tree, emptyList())
        return result
    }

    /** Whether [node] is a `null`, which the trees read as that word: a quoted "null" is longer than its text. */
    private fun isNull(node: ParsedNode): Boolean =
        node.value?.lowercase() in NULLS && node.valueSpan.end - node.valueSpan.start == node.value?.length

    companion object {
        /** How many commits of a file's history are read. */
        const val DEFAULT_DEPTH = 500

        private val FORMATS = ParsedFormat.entries +
            listOf(ParsedFormat.PO, ParsedFormat.PHP, ParsedFormat.ARB, ParsedFormat.PROPERTIES, ParsedFormat.XLIFF)

        /** The formats with a `null`; elsewhere, `null` written plainly is a text. */
        private val WITH_NULL = setOf("json", "json5", "yml", "yaml", "php")
        private val NULLS = setOf("null", "~")

        private fun extensionOf(path: String): String = path.substringAfterLast('.', "").lowercase()

        /**
         * How to read [reference] and [translation]; null when they are not of one format read here.
         * Symfony names both its XLIFF files after their locale (`messages.en.xlf`); Angular's source
         * file names none (`messages.xlf`), and the two are then read by unit id.
         */
        private fun formatsOf(reference: String, translation: String): Pair<ParsedFormat, ParsedFormat>? {
            val format = FORMATS.firstOrNull { extensionOf(reference) in it.extensions && extensionOf(translation) in it.extensions } ?: return null
            if (format === ParsedFormat.XLIFF && SymfonyCatalogue.parse(reference.substringAfterLast('/')) == null) {
                return ParsedFormat.ANGULAR_XLIFF_SOURCE to ParsedFormat.ANGULAR_XLIFF
            }
            return format to format
        }
    }
}
