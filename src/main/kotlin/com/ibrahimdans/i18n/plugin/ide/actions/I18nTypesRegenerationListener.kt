package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.hasRecognizedLocale
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.readableFile
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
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
        val changes = changesOf(events)
        if (changes.isEmpty()) return
        PluginCoroutineScope.of(project).launch {
            val declarations = smartReadAction(project) {
                if (project.isDisposed) emptyList() else {
                    val targets = GenerateI18nTypesAction.targetsOf(project)
                    val paths = relevantPaths(project, targets, changes)
                    if (paths.isEmpty()) emptyList() else GenerateI18nTypesAction.outdatedDeclarations(project, targets, paths)
                }
            }
            if (declarations.isNotEmpty()) writeAction { GenerateI18nTypesAction.writeDeclarations(declarations) }
        }
    }

    companion object {
        private val EXTENSIONS = setOf("json", "yaml", "yml")

        /** What happened to JSON and YAML files: [present] ones were written, created or moved to; [gone] ones deleted or moved from. */
        internal data class Changes(val present: List<String>, val gone: List<String>) {
            fun isEmpty() = present.isEmpty() && gone.isEmpty()
        }

        internal fun changesOf(events: List<VFileEvent>): Changes {
            val present = mutableListOf<String>()
            val gone = mutableListOf<String>()
            for (event in events) {
                when {
                    event is VFileContentChangeEvent || event is VFileCreateEvent -> present += event.path
                    event is VFileDeleteEvent -> gone += event.path
                    event is VFileMoveEvent -> { gone += event.oldPath; present += event.newPath }
                    event is VFilePropertyChangeEvent && event.isRename -> { gone += event.oldPath; present += event.newPath }
                }
            }
            fun List<String>.translationLike() = filter { it.substringAfterLast('.', "").lowercase() in EXTENSIONS }.distinct()
            return Changes(present.translationLike(), gone.translationLike())
        }

        /**
         * The paths worth a look: written files that are translation files of a target's reference
         * locale, and every deleted or moved-away one (it is no source any more, so only its
         * absence tells). A `package.json` or an other locale never gets here. Needs a read action.
         */
        internal fun relevantPaths(project: Project, targets: List<GenerateI18nTypesAction.Target>, changes: Changes): List<String> {
            if (changes.present.isEmpty()) return changes.gone
            val references = targets.flatMapTo(mutableSetOf()) { referencePathsOf(project, it) }
            return changes.present.filter { it in references } + changes.gone
        }

        private fun referencePathsOf(project: Project, target: GenerateI18nTypesAction.Target): List<String> {
            val config = Settings.getInstance(project).config()
            val sources = ModuleSources.sourcesOf(project, target.module).filter { it.hasRecognizedLocale() }
            val locale = ReferenceLocale.of(target.module, config, sources.map { it.localeLabel() }.distinct()) ?: return emptyList()
            return sources.filter { LocaleSpellings.same(it.localeLabel(), locale) }
                .mapNotNull { ModuleSources.readableFile(it)?.virtualFile?.path }
        }
    }
}
