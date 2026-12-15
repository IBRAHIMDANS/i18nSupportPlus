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

    /** The text of [path] at [commit]; null when the file did not exist then. */
    fun contentAt(root: Path, commit: String, path: String): String?
}
