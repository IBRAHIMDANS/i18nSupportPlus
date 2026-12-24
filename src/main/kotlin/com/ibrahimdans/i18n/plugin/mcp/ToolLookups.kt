package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools.Refused
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile

/** The files an agent names, never outside the project's directory, and how the answers name them. */
internal class ProjectPaths(project: Project) {

    private val base: VirtualFile? = project.guessProjectDir()

    /**
     * The file or folder at [path], relative to the project or absolute inside it; the project's directory
     * when blank. A path leading outside it, through `..` or a symbolic link, is refused as a missing one is.
     */
    fun find(path: String?): VirtualFile {
        val asked = path.orEmpty().trim().replace('\\', '/')
        val root = base?.path?.trimEnd('/')
        val relative = if (asked == root) "" else asked.removePrefix("$root/")
        // findFileByRelativePath drops a leading slash: `/etc` would name the project's `etc`.
        val file = if (relative.startsWith("/")) null else base?.findFileByRelativePath(relative)
        return file?.takeIf(::holds) ?: throw Refused("No file or folder '$asked' in the project")
    }

    /** Whether [file] really lies in the project's directory, symbolic links followed. */
    fun holds(file: VirtualFile): Boolean =
        base != null && VfsUtilCore.isAncestor(realOf(base), realOf(file), false)

    /** [file] relative to the project's directory. */
    fun relative(file: VirtualFile): String = base?.let { VfsUtilCore.getRelativePath(file, it) } ?: file.path

    private fun realOf(file: VirtualFile): VirtualFile = file.canonicalFile ?: file
}

/** [key] when [translations] hold it, else the first form of the plural group it names (`item` for `item_one`); refused when there is none. */
internal fun heldKey(key: String, translations: Map<String, *>, pluralSeparator: String): String =
    if (key in translations) key
    else translations.keys.sorted().firstOrNull { it != key && PluralKey.stripSuffix(it, pluralSeparator) == key }
        ?: throw Refused("${KeyMaintenanceTools.UNKNOWN_KEY}: '$key'")
