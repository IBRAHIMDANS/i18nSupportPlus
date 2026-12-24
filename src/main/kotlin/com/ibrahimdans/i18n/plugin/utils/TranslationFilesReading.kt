package com.ibrahimdans.i18n.plugin.utils

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project

/**
 * [read] in a read action off the EDT, under a progress shown past a moment: finding a project's translation
 * files parses them all when nothing is cached, which takes seconds in a large project. Called from the EDT
 * by what opens a dialog on them; off it, or inside a write action, [read] simply runs.
 */
internal fun <T> readTranslationFiles(project: Project, read: () -> T): T {
    val application = ApplicationManager.getApplication()
    if (!application.isDispatchThread || application.isWriteAccessAllowed) return ReadAction.compute<T, RuntimeException> { read() }
    return ProgressManager.getInstance().runProcessWithProgressSynchronously<T, RuntimeException>(
        { ReadAction.compute<T, RuntimeException> { read() } }, PluginBundle.message("action.add.language.progress"), false, project
    )
}
