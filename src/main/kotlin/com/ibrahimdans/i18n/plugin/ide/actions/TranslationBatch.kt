package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.tree.ReferenceKeyOrder
import com.ibrahimdans.i18n.plugin.utils.hostVirtualFile
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile

/** Many values written in one go, by the import and by *Sync Keys*. */
internal object TranslationBatch {

    /** [value] for [fullKey] into [source], placed by [order] when the file lacks the key. */
    class Entry(val source: LocalizationSource, val fullKey: FullKey, val value: String, val order: ReferenceKeyOrder? = null)

    /**
     * Writes [entries] in one command named [command], and returns what became of each, in their order.
     * Global: one Ctrl+Z takes every file back, from whichever editor it is asked.
     *
     * The files are made writable first, checked out where a VCS keeps them read-only: one left read-only
     * takes none of its values, where the first write into it used to stop the others halfway. On the EDT.
     */
    fun write(project: Project, entries: List<Entry>, command: String): List<WriteResult> {
        val files = ReadAction.compute<Map<LocalizationSource, VirtualFile?>, RuntimeException> {
            entries.map { it.source }.distinct().associateWith { (it.tree?.value() ?: it.host)?.hostVirtualFile() }
        }
        val status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(files.values.filterNotNull().distinct())
        val readOnly = status.readonlyFiles.toSet()
        val viewModel = DialogViewModel(project)
        var results = emptyList<WriteResult>()
        WriteCommandAction.writeCommandAction(project)
            .withName(command)
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                results = entries.map { entry ->
                    if (files[entry.source] in readOnly) WriteResult.READ_ONLY
                    else viewModel.saveTranslation(entry.source, entry.fullKey, entry.value, order = entry.order)
                }
            }
        return results
    }
}
