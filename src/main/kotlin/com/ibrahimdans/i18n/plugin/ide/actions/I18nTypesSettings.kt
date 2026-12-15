package com.ibrahimdans.i18n.plugin.ide.actions

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project

/**
 * Whether a generated `i18next.d.ts` follows the reference locale when its file is saved
 * ([I18nTypesRegenerationListener]). On by default: it only ever applies to a file that already
 * exists and that the plugin generated. Kept in the workspace file, not shared with the team.
 */
@Service(Service.Level.PROJECT)
@State(name = "i18nTypes", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class I18nTypesSettings : PersistentStateComponent<I18nTypesSettings.State> {

    data class State(var autoRegenerate: Boolean = true)

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    var autoRegenerate: Boolean
        get() = state.autoRegenerate
        set(value) {
            state = state.copy(autoRegenerate = value)
        }

    companion object {
        fun getInstance(project: Project): I18nTypesSettings = project.getService(I18nTypesSettings::class.java)
    }
}
