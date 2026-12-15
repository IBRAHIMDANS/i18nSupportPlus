package com.ibrahimdans.i18n.plugin.ide.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction

/** Switches [I18nTypesSettings.autoRegenerate]; offered where *Generate i18next Types* is. */
class ToggleI18nTypesRegenerationAction : ToggleAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && GenerateI18nTypesAction.targetsOf(project).isNotEmpty()
    }

    override fun isSelected(e: AnActionEvent): Boolean =
        e.project?.let { I18nTypesSettings.getInstance(it).autoRegenerate } ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val project = e.project ?: return
        I18nTypesSettings.getInstance(project).autoRegenerate = state
    }
}
