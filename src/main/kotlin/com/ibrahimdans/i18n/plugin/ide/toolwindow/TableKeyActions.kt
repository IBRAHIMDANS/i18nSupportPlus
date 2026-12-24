package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.actions.ExistingKeyFinder
import com.ibrahimdans.i18n.plugin.ide.actions.KeyLevelRename
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.RenameI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.TranslationKeyDeletion
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection

/**
 * The editor's actions on a key — copy, rename, move, delete — on a row of the table or a node of the
 * tree, whose keys are spelled as the table spells them, in [module]: the same dialogs and the same
 * commands. [refresh] reloads the view after a change.
 */
internal class TableKeyActions(private val project: Project, private val module: ModuleConfig?, private val refresh: () -> Unit) {

    private val config get() = Settings.getInstance(project).config()

    /** Puts [keys] in the clipboard, one per line, as the code writes them. */
    fun copy(keys: List<String>) {
        val config = config
        val spelled = keys.map { key ->
            ExistingKeyFinder.spell(KeySpelling.namespaceOf(key) ?: config.defaultNamespaces().first(), KeySpelling.segmentsOf(key, config), config)
        }
        CopyPasteManager.getInstance().setContents(StringSelection(spelled.joinToString("\n")))
    }

    /** Whether [key] is a form of a plural, `item_one`, which the calls name by its group. */
    private fun isPluralForm(key: String): Boolean = PluralKey.stripSuffix(key, config.pluralSeparator) != key

    /** Renames [key], or the group it is a plural form of, in every locale and call. */
    fun rename(key: String) {
        renameAs(key, leaf = true)
    }

    /** Renames the level [key], a group of keys, in every locale and call. */
    fun renameGroup(key: String) {
        renameAs(key, leaf = false)
    }

    private fun renameAs(key: String, leaf: Boolean) {
        val title = PluginBundle.message(if (leaf) "action.rename.title" else "action.rename.level.title")
        val level = reading(title) { levelOf(key, leaf) } ?: return notFound(key, title)
        RenameI18nKeyHandler().renameLevel(project, level, leaf = leaf)
        refresh()
    }

    /** [key] as what a rename moves; null when no translation file of a format it writes holds it. Needs a read action. */
    private fun levelOf(key: String, leaf: Boolean): KeyLevelRename? =
        TranslationKeyDeletion.leafProperties(ModuleSources.sourcesOf(project, module), key, config).firstOrNull()
            // A group named `step_one` is no plural form: its name is taken whole.
            ?.let { KeyLevelRename.inTranslationFile(it, plural = leaf && isPluralForm(key)) }

    /** Moves [key], or the group it is a plural form of, to the namespace the user chooses, in every locale and call. */
    fun move(key: String) {
        val title = PluginBundle.message("action.move.title")
        val handler = MoveI18nKeyHandler()
        val resolved = reading(title) { handler.resolveKey(project, key, module) } ?: return notFound(key, title)
        handler.move(project, resolved, refresh)
    }

    /** Deletes [key], its plural's other forms with it, once the user has seen where the code uses it. */
    fun delete(key: String) {
        val title = PluginBundle.message("action.delete.key.title")
        val plan = reading(title) { DeleteI18nKeyAction.planOf(project, key, module) }
        DeleteI18nKeyAction.confirmAndDelete(project, plan, title, refresh)
    }

    /** Says why [key] cannot be renamed or moved: a file has it written under another key, or none holds it. */
    private fun notFound(key: String, title: String) {
        val inheriting = reading(title) { MoveI18nKeyHandler().inheritingFiles(project, key, module) }
        val reason = if (inheriting.isEmpty()) PluginBundle.message("toolwindow.table.key.unavailable", key)
            else PluginBundle.message("action.key.inherited", key, inheriting.joinToString())
        Messages.showInfoMessage(project, reason, title)
    }

    /** [read] off the EDT, in a read action: finding a key reads every translation file. */
    private fun <T> reading(title: String, read: () -> T): T =
        ProgressManager.getInstance().runProcessWithProgressSynchronously<T, RuntimeException>(
            { ReadAction.compute<T, RuntimeException> { read() } }, title, true, project
        )
}
