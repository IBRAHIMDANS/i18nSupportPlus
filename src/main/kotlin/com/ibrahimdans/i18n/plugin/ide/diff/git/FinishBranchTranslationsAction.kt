package com.ibrahimdans.i18n.plugin.ide.diff.git

import com.ibrahimdans.i18n.plugin.ide.actions.FillMissingTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.diff.LaggingRetranslation
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChanges
import com.ibrahimdans.i18n.plugin.translate.TranslationProvider
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.platform.ide.progress.withBackgroundProgress
import git4idea.repo.GitRepositoryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * *Finish This Branch's Translations*: the keys the branch added or changed in the reference locale
 * and the other locales did not follow, machine-translated, previewed, then written
 * ([LaggingRetranslation]) — before opening a pull request, without choosing a module, a locale or
 * a key. The base is the one *Compare Translations with Branch* offers first.
 */
class FinishBranchTranslationsAction : AnAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && GitRepositoryManager.getInstance(project).repositories.isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: run {
            Messages.showInfoMessage(project, PluginBundle.message("action.fill.disabled"), PluginBundle.message("diff.finish.title"))
            return
        }
        val base = BranchTranslationChanges.defaultBase(
            BranchTranslationChanges.branchNames(project), BranchTranslationChanges.trackedBranch(project)
        ) ?: return
        run(project, base, provider)
    }

    internal companion object {

        /** Collects what the branch changed since it left [base], in the background, then translates what lags behind. */
        fun run(
            project: Project,
            base: String,
            provider: TranslationProvider,
            collect: (Project, String) -> TranslationChanges = BranchTranslationChanges::collect,
            translate: (Project, TranslationChanges, TranslationProvider) -> Unit = { p, found, engine -> LaggingRetranslation.run(p, found, engine) },
        ): Job = PluginCoroutineScope.of(project).launch {
            val found = withBackgroundProgress(project, PluginBundle.message("diff.branch.progress", base), cancellable = true) {
                coroutineToIndicator { collect(project, base) }
            }
            withContext(Dispatchers.EDT) {
                if (found.lagging.isEmpty()) {
                    PluginNotifications.notify(project, PluginBundle.message("diff.finish.nothing", base), title = PluginBundle.message("diff.finish.title"))
                } else {
                    translate(project, found, provider)
                }
            }
        }
    }
}
