package com.ibrahimdans.i18n.plugin.history

import java.nio.file.Path

/**
 * The few git questions the stale-translation history asks, behind an interface so that nothing of
 * Git4Idea is loaded without the Git plugin: `GitCommandHistoryReader` answers them in
 * `gitConfig.xml` only. Every call may run `git`: off the EDT.
 */
interface GitHistoryReader {
    /** The root of the repository holding [file], or null outside a repository. */
    fun rootOf(file: Path): Path?

    /** The commit [root]'s HEAD points to; null in a repository without commit. */
    fun head(root: Path): String?

    /** Whether [root] is a shallow clone: its history stops before the first commit. */
    fun isShallow(root: Path): Boolean

    /** The commits that touched one of [paths] (relative to [root]), newest first, at most [limit]. */
    fun commits(root: Path, paths: List<String>, limit: Int): List<String>

    /** The names [path] had before it was moved or renamed, newest first; empty when it never was. At most [limit] commits are read. */
    fun previousPaths(root: Path, path: String, limit: Int): List<String>

    /** The text of [path] at [commit]; null when the file did not exist then. */
    fun contentAt(root: Path, commit: String, path: String): String?

    /** The last commit that touched [path] before [epochMillis]; null when none did. */
    fun commitBefore(root: Path, path: String, epochMillis: Long): String? = null
}

/** The `git` arguments of [GitHistoryReader.commitBefore]: the last commit touching [path] before [epochMillis]. */
internal fun commitBeforeArguments(path: String, epochMillis: Long): List<String> =
    listOf("log", "-n", "1", "--format=%H", "--before=@${epochMillis / 1000}", "--", path)

/** The text [file] had in its last commit before [epochMillis]; null outside a repository or when no commit held it then. */
fun GitHistoryReader.contentBefore(file: Path, epochMillis: Long): String? {
    val root = rootOf(file) ?: return null
    val relative = root.relativize(file).toString().replace('\\', '/')
    val commit = commitBefore(root, relative, epochMillis) ?: return null
    return contentAt(root, commit, relative)
}

/** Reads `git log --follow --name-status --format=` on one file. */
internal object RenameLog {

    /**
     * The earlier names of [path], newest first. A copy ends the search: a `fr.json` started as a copy
     * of `en.json`, which `--follow` would go on with, has no history of its own before it.
     */
    fun previousPaths(path: String, lines: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (line in lines) {
            val (status, from, to) = line.split('\t').takeIf { it.size == 3 } ?: continue
            if (to != (result.lastOrNull() ?: path)) continue
            if (!status.startsWith("R")) break
            result += from
        }
        return result
    }
}
