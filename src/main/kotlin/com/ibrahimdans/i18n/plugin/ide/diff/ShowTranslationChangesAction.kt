package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vcs.changes.Change
import com.intellij.util.concurrency.AppExecutorUtil

/**
 * *Show Translation Changes*: the keys the working copy adds, removes or changes, per locale, and
 * the locales left behind the reference — what is about to be committed, in translations.
 */
class ShowTranslationChangesAction : AnAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val modality = ModalityState.defaultModalityState()
        ApplicationManager.getApplication().executeOnPooledThread { compare(project, LocalTranslationChanges.ofWorkingCopy(project), modality) }
    }

    private fun compare(project: Project, changes: List<Change>, modality: ModalityState) {
        ReadAction.nonBlocking<TranslationChanges> { LocalTranslationChanges.collect(project, changes) }
            .inSmartMode(project)
            .expireWith(project)
            .finishOnUiThread(modality) { found ->
                if (found.changes.isEmpty()) {
                    Messages.showInfoMessage(
                        project, PluginBundle.message("diff.translation.none"), PluginBundle.message("diff.translation.title")
                    )
                } else {
                    TranslationChangesDialog(project, found).show()
                }
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }
}
