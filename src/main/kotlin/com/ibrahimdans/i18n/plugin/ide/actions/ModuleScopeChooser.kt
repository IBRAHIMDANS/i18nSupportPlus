package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.dialog.ChoiceDialog
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.Project

/**
 * The module a project-wide action operates on. [config] is null when the project
 * has no module configuration, meaning "the whole project".
 */
internal data class ModuleScope(val config: ModuleConfig?)

/**
 * Asks which module a project-wide action should operate on, as soon as several are configured;
 * [note] says why under the list, when the action has a reason of its own ([csvModuleReason]).
 *
 * Returns null when the user cancels. Returns `ModuleScope(null)` (project-wide)
 * when fewer than two modules are configured, which is the pre-existing behaviour.
 */
internal fun chooseModuleScope(project: Project, title: String, note: String? = null): ModuleScope? {
    val modules = Settings.getInstance(project).config().modules.filter { it.rootDirectory.isNotBlank() }
    if (modules.size < 2) return ModuleScope(null)

    val names = moduleNames(modules)
    return ChoiceDialog(
        project, title, PluginBundle.message("action.module.scope.prompt"), modules, note = note, text = { names.getValue(it) }
    ).choose()?.let(::ModuleScope)
}

/**
 * Why a CSV export or import works on one module: a row is keyed by `ns:key` alone — it carries no module
 * column — so a file spanning several modules cannot round-trip. Two modules owning the same namespace and
 * locale would collapse onto the same row (export silently keeping one value, import writing back into
 * whichever file resolves first).
 */
internal fun csvModuleReason(): String = PluginBundle.message("action.module.scope.csv")

/** What each of [modules] is called in the list: its name, or its folder, and both when two share a name. */
internal fun moduleNames(modules: List<ModuleConfig>): Map<ModuleConfig, String> {
    val shared = modules.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    return modules.associateWith {
        when {
            it.name.isBlank() -> it.rootDirectory
            it.name in shared -> "${it.name} (${it.rootDirectory})"
            else -> it.name
        }
    }
}
