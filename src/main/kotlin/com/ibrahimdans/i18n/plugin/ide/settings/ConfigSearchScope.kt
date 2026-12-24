package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.utils.ProjectFileLookup
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope

/**
 * Gets project's search scope
 *
 * An extension rather than a member, so that [Config] itself stays free of the IntelliJ Platform.
 */
fun Config.searchScope(project: Project): GlobalSearchScope =
    if (this.searchInProjectOnly) GlobalSearchScope.projectScope(project)
    else GlobalSearchScope.allScope(project)

/**
 * Whether the project's files are listed by [ProjectFileLookup], which never goes into the installed
 * packages: when the search is limited to the project, unless the translations root the user set lies in
 * such a folder. The file index, asked otherwise, loads every file of a type before it tests the scope.
 */
internal fun Config.walksContent(): Boolean =
    searchInProjectOnly && normalizedTranslationsRoot().split('/').none { it == "node_modules" || it == "vendor" }

/** The files of [types] in the [searchScope]. Needs a read action. */
internal fun Config.filesOfTypes(project: Project, types: Collection<FileType>): Collection<VirtualFile> =
    if (walksContent()) ProjectFileLookup.ofTypes(project, types)
    else searchScope(project).let { scope -> types.flatMap { FileTypeIndex.getFiles(it, scope) }.distinct() }
