package com.ibrahimdans.i18n.plugin.history

import com.ibrahimdans.i18n.ParsedFormat
import com.ibrahimdans.i18n.plugin.format.ParsedNode
import com.ibrahimdans.i18n.plugin.tree.Tree
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the git history of a translation file and of its reference file, parses each version with
 * the `core` parsers (JSON, YAML) and hands the two histories to [TranslationFreshness]. Files of
 * another format have no answer: an empty result.
 *
 * Both files are read at the same commits — those that touched either — so that a version of one is
 * comparable in time with a version of the other. A history cut by [limit] or by a shallow clone is
 * [FileHistory.truncated]. Results are kept by HEAD commit: the next commit recomputes, a repeated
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
     * Empty outside a repository, without commits, or for a format that is not JSON or YAML.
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
        val format = formatOf(reference)?.takeIf { it === formatOf(translation) } ?: return emptyMap()
        val newestFirst = reader.commits(root, listOf(reference, translation), limit)
        if (newestFirst.isEmpty()) return emptyMap()
        val commits = newestFirst.asReversed()
        val truncated = newestFirst.size >= limit || reader.isShallow(root)
        return TranslationFreshness.evaluate(
            history(root, reference, format, commits, truncated),
            history(root, translation, format, commits, truncated),
        )
    }

    private fun history(root: Path, path: String, format: ParsedFormat, commits: List<String>, truncated: Boolean): FileHistory {
        val extension = path.substringAfterLast('.', "")
        val versions = mutableListOf<TranslationVersion>()
        var previousText: String? = null
        var previousValues: Map<List<String>, String> = emptyMap()
        commits.forEachIndexed { order, commit ->
            checkCancelled()
            val text = reader.contentAt(root, commit, path)
            // A commit that left the file as it was: same values, no parse.
            if (text != previousText) {
                // A version that does not parse (a merge in progress committed by mistake) is skipped.
                val values = if (text == null) emptyMap() else format.parse(text, extension)?.let(::flatten) ?: return@forEachIndexed
                previousValues = values
                previousText = text
            }
            versions += TranslationVersion(commit, order, previousValues)
        }
        return FileHistory(versions, truncated)
    }

    private fun flatten(tree: Tree<ParsedNode>): Map<List<String>, String> {
        val result = linkedMapOf<List<String>, String>()
        fun walk(node: Tree<ParsedNode>, path: List<String>) {
            if (node.isTree()) node.entries().orEmpty().forEach { (name, child) -> walk(child, path + name) }
            else node.value().value?.let { if (path.isNotEmpty()) result[path] = it }
        }
        walk(tree, emptyList())
        return result
    }

    companion object {
        /** How many commits of a file's history are read. */
        const val DEFAULT_DEPTH = 500

        private fun formatOf(path: String): ParsedFormat? {
            val extension = path.substringAfterLast('.', "").lowercase()
            return ParsedFormat.entries.firstOrNull { extension in it.extensions }
        }
    }
}
