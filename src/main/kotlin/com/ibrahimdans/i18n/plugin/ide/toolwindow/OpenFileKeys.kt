package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The keys the code file open in the editor uses, for the *Open file* filter of the Table View.
 *
 * The file is the last code file selected: opening a translation file from the table leaves the
 * filter on the code it was read for. The keys are read off the EDT, from the index behind the
 * *Usage* column; [onChanged] runs on the EDT when a reading starts and once it is done. Everything else is called on the EDT.
 */
internal class OpenFileKeys(
    private val project: Project,
    private val module: ModuleConfig?,
    private val rows: () -> List<TranslationRow>,
    private val onChanged: () -> Unit,
) {

    /** The code file the keys are read for; null when none was open. */
    var file: VirtualFile? = null
        private set

    /** The keys [file] uses; null until they are read. */
    var keys: Set<String>? = null
        private set

    private var reading: Job? = null

    /** Reads the keys of the code file selected now. The read before, if any still runs, is dropped. */
    fun read() {
        // Not getInstance: compiled as a call to a Companion that 2025.2 does not have.
        val selected = project.service<FileEditorManager>().selectedFiles.firstOrNull { CodeUsageIndexService.isCodeType(it.fileType) }
        val target = selected ?: file?.takeIf { it.isValid }
        if (target != file) keys = null
        file = target
        reading?.cancel(null)
        reading = null
        onChanged()
        if (target == null) return
        val asked = rows().map { it.key }
        reading = PluginCoroutineScope.of(project).launch {
            val found = keysOf(target, asked)
            withContext(Dispatchers.EDT) {
                keys = found
                onChanged()
            }
        }
    }

    /** Waits for the IDE's own indexing, and starts over when it begins again or a write action interrupts the reading. */
    @Suppress("SwallowedException")
    private suspend fun keysOf(file: VirtualFile, asked: List<String>): Set<String> {
        while (true) {
            smartReadAction(project) { }
            try {
                return withContext(Dispatchers.Default) { coroutineToIndicator { IdeKeyUsageIndex(project, module).usedIn(file, asked) } }
            } catch (_: IndexNotReadyException) {
                continue
            } catch (_: ProcessCanceledException) {
                // Thrown for good when the reading was dropped or the project closed.
                currentCoroutineContext().ensureActive()
            }
        }
    }
}
