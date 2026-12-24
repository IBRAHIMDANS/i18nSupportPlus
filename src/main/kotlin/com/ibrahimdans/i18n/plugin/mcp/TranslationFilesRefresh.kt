package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.psi.PsiDocumentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Brings the IDE's view of the files up to date with the disk before an MCP tool reads them.
 *
 * An agent often writes the files itself (an edit, a script, a `git checkout`) and then asks a tool. The IDE
 * only sees such a change once its file watcher or a refresh catches it, so the tool answered from the old
 * content: 92 keys still missing right after the agent wrote them all, or none missing after a reset.
 */
internal object TranslationFilesRefresh {

    /** Refreshes, synchronously, the folders holding [project]'s translation files; call it outside a read action. */
    suspend fun refresh(project: Project) {
        val files = readAction {
            TranslationDataLoader.findSources(project).mapNotNull { it.tree?.value()?.containingFile?.virtualFile }
        }
        val (folders, parents) = foldersOf(files)
        if (folders.isNotEmpty()) VfsUtil.markDirtyAndRefresh(false, true, true, *folders.toTypedArray())
        if (parents.isNotEmpty()) VfsUtil.markDirtyAndRefresh(false, false, true, *parents.toTypedArray())
    }

    /**
     * Refreshes, synchronously, the code of [project] and waits until a usage search reads it: a key whose
     * only call was just written would else be counted as unused. Call it outside a read action.
     */
    suspend fun refreshCode(project: Project) {
        // While the IDE indexes, the tools refuse or leave usages out: waiting here would only hold the call.
        if (DumbService.isDumb(project)) return
        val files = readAction { contentOf(project) }
        if (files.isEmpty()) return
        VfsUtil.markDirtyAndRefresh(false, false, false, *files.toTypedArray())
        // A reloaded document whose PSI is not committed yet would be read as it was.
        withContext(Dispatchers.EDT) { PsiDocumentManager.getInstance(project).commitAllDocuments() }
        smartReadAction(project) {}
    }

    /**
     * The files and folders of the project's content, `node_modules` and excluded folders left out. Each
     * is refreshed alone: a folder tells the files added to it, a file its new text.
     */
    private fun contentOf(project: Project): List<VirtualFile> {
        val index = ProjectFileIndex.getInstance(project)
        val found = mutableListOf<VirtualFile>()
        for (root in ProjectRootManager.getInstance(project).contentRoots) {
            VfsUtilCore.visitChildrenRecursively(root, object : VirtualFileVisitor<Unit>() {
                override fun visitFile(file: VirtualFile): Boolean {
                    ProgressManager.checkCanceled()
                    if (file.name == "node_modules" || !index.isInContent(file)) return false
                    found += file
                    return true
                }
            })
        }
        return found
    }

    /**
     * The folders of [files], refreshed with their content, and the folders above them, refreshed alone.
     *
     * The folder above catches a locale the agent added (`it/` next to `en/`) without walking the whole
     * project when the files sit at its root, as `locales/en.json` next to `node_modules` would.
     */
    internal fun foldersOf(files: Collection<VirtualFile>): Pair<List<VirtualFile>, List<VirtualFile>> {
        val folders = files.mapNotNull { it.parent }.distinct()
        val parents = folders.mapNotNull { it.parent }.distinct() - folders.toSet()
        return folders to parents
    }
}
