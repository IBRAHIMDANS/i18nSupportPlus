package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import kotlinx.coroutines.launch

/**
 * Brings a generated `i18next.d.ts` up to date when a translation file is saved, so that a key
 * added to the reference locale does not fail `tsc` until someone remembers to run
 * *Generate i18next Types*. Registered in plugin.xml as a project listener of [BulkFileListener].
 *
 * Only the events are looked at on the EDT; the reading and the write happen in the background.
 * Switched off by [I18nTypesSettings]; a project with no generated file is left alone.
 */
class I18nTypesRegenerationListener(private val project: Project) : BulkFileListener {

    override fun after(events: List<VFileEvent>) {
        if (project.isDisposed || ApplicationManager.getApplication().isUnitTestMode) return
        if (!I18nTypesSettings.getInstance(project).autoRegenerate) return
        val paths = changedPathsOf(events)
        if (paths.isEmpty()) return
        PluginCoroutineScope.of(project).launch {
            val declarations = smartReadAction(project) {
                if (project.isDisposed) emptyList() else GenerateI18nTypesAction.outdatedDeclarations(project, GenerateI18nTypesAction.targetsOf(project), paths)
            }
            if (declarations.isNotEmpty()) writeAction { GenerateI18nTypesAction.writeDeclarations(declarations) }
        }
    }

    companion object {
        private val EXTENSIONS = setOf("json", "yaml", "yml")

        /** The paths of the JSON and YAML files [events] wrote or created. */
        internal fun changedPathsOf(events: List<VFileEvent>): List<String> =
            events.filter { it is VFileContentChangeEvent || it is VFileCreateEvent }
                .map { it.path }
                .filter { it.substringAfterLast('.', "").lowercase() in EXTENSIONS }
                .distinct()
    }
}
