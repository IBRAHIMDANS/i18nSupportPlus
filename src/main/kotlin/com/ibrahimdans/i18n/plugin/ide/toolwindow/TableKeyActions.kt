package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.extensions.localization.properties.PropertiesBundleKeys
import com.ibrahimdans.i18n.extensions.technology.angulari18n.AngularI18nIdRename
import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.actions.ExistingKeyFinder
import com.ibrahimdans.i18n.plugin.ide.actions.KeyDuplication
import com.ibrahimdans.i18n.plugin.ide.actions.KeyLevelRename
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.RenameI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.ide.usages.usagePresentation
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.ui.awt.RelativePoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.datatransfer.StringSelection
import java.util.function.Supplier

/**
 * The editor's actions on a key — copy, rename, move, delete — on a row of the table or a node of the
 * tree, whose keys are spelled as the table spells them, in [module]: the same dialogs and the same
 * commands. [refresh] reloads the view after a change.
 */
internal class TableKeyActions(private val project: Project, private val module: ModuleConfig?, private val refresh: () -> Unit) {

    private val config get() = Settings.getInstance(project).config()

    /** Lists several [calls][SmartPsiElementPointer] in the platform's navigation popup; replaced by tests, which show none. */
    internal var listCalls: (List<SmartPsiElementPointer<PsiElement>>, String, RelativePoint) -> Unit = { calls, title, at ->
        PsiTargetNavigator(Supplier<Collection<PsiElement>> { calls.mapNotNull { it.element } })
            .presentationProvider { usagePresentation(it) }
            .createPopup(project, title)
            .show(at)
    }

    /**
     * Lists the code's calls of [key] at [at], in the platform's navigation popup; a single one is opened at once.
     * The search runs off the EDT under a progress the user can cancel.
     */
    fun showUsages(key: String, at: RelativePoint): Job = PluginCoroutineScope.of(project).launch {
        val title = PluginBundle.message("toolwindow.table.show.usages.title", key)
        val found = withBackgroundProgress(project, title, cancellable = true) {
            coroutineToIndicator {
                DumbService.getInstance(project).waitForSmartMode()
                usagesOf(key)
            }
        }
        withContext(Dispatchers.EDT) { present(found, title, at) }
    }

    /** The [calls] of a key, the [single] one's place when it has only one, and whether a runtime-built key reaches it. */
    private class Usages(val calls: List<SmartPsiElementPointer<PsiElement>>, val single: Pair<VirtualFile, Int>?, val dynamic: Boolean)

    /** What the *Usage* column counts for [key], as places. Off the EDT. */
    private fun usagesOf(key: String): Usages {
        val index = IdeKeyUsageIndex(project, module)
        val pointers = SmartPointerManager.getInstance(project)
        val indexed = index.readUsages(key) { pointers.createSmartPsiElementPointer(it) }
        // A resource bundle's key is read by calls the index does not see, see KeyUsageCounts.
        val referred = CodeUsageIndexService.readStep {
            PropertiesBundleKeys.usagesOf(project, key).map { pointers.createSmartPsiElementPointer(it) }
        }
        val calls = if (referred.size > indexed.size) referred else indexed
        val single = calls.singleOrNull()?.let { pointer -> CodeUsageIndexService.readStep { placeOf(pointer) } }
        val dynamic = calls.isEmpty() && key in index.dynamicallyReached(listOf(key))
        return Usages(calls, single, dynamic)
    }

    private fun placeOf(pointer: SmartPsiElementPointer<PsiElement>): Pair<VirtualFile, Int>? {
        val element = pointer.element ?: return null
        val injection = InjectedLanguageManager.getInstance(project)
        val file = injection.getTopLevelFile(element).virtualFile ?: return null
        return file to injection.injectedToHost(element, element.textRange).startOffset
    }

    private fun present(found: Usages, title: String, at: RelativePoint) {
        val single = found.single
        when {
            single != null -> OpenFileDescriptor(project, single.first, single.second).navigate(true)
            found.calls.isEmpty() -> Messages.showInfoMessage(
                project,
                PluginBundle.message(if (found.dynamic) "toolwindow.table.show.usages.dynamic" else "toolwindow.table.show.usages.none"),
                title,
            )
            else -> listCalls(found.calls, title, at)
        }
    }

    /** Puts [keys] in the clipboard, one per line, as the code writes them. */
    fun copy(keys: List<String>) {
        val config = config
        val spelled = keys.map { key ->
            ExistingKeyFinder.spell(KeySpelling.namespaceOf(key) ?: config.defaultNamespaces().first(), KeySpelling.segmentsOf(key, config), config)
        }
        CopyPasteManager.getInstance().setContents(StringSelection(spelled.joinToString("\n")))
    }

    /** Puts [rows] in the clipboard as a sheet, one column per locale of [locales]: it pastes into Excel or Google Sheets. */
    fun copyWithTranslations(rows: List<TranslationRow>, locales: List<String>) {
        val cells = listOf(listOf("key") + locales) + rows.map { row -> listOf(row.key) + locales.map { row.values[it].orEmpty() } }
        val sheet = cells.joinToString("\n") { line -> line.joinToString("\t", transform = ::sheetCell) }
        CopyPasteManager.getInstance().setContents(StringSelection(sheet))
    }

    /** [text] quoted when a tab, a line break or a quote would split its cell. */
    private fun sheetCell(text: String): String =
        if (text.any { it in "\t\n\r\"" }) "\"" + text.replace("\"", "\"\"") + "\"" else text

    /** Copies [key], or the group it is a plural form of, with its translations, under the name the user types. */
    fun duplicate(key: String) {
        val title = PluginBundle.message("action.duplicate.key.title")
        val duplication = reading(title) { KeyDuplication(project, module, key).also { it.refusal(it.name) } }
        val name = Messages.showInputDialog(
            project, PluginBundle.message("action.duplicate.key.prompt", duplication.name), title, null, duplication.name, duplication.validator()
        )?.trim() ?: return
        // A test dialog, or a paste, may skip the validator.
        duplication.refusal(name)?.let { return Messages.showErrorDialog(project, it, title) }
        val copies = reading(title) { duplication.copiesAs(name) }
        if (copies.isEmpty()) return notFound(key, title)
        duplication.write(copies)
        refresh()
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
        if (leaf && reading(title) { AngularI18nIdRename.isId(ModuleSources.sourcesOf(project, module), key, config) }) {
            AngularI18nIdRename.rename(project, KeySpelling.pathOf(key))
            return refresh()
        }
        val level = reading(title) { levelOf(key, leaf) } ?: return notFound(key, title)
        RenameI18nKeyHandler().renameLevel(project, level, leaf = leaf)
        refresh()
    }

    /** [key] as what a rename moves; null when no translation file writes it. Needs a read action. */
    private fun levelOf(key: String, leaf: Boolean): KeyLevelRename? =
        // A group named `step_one` is no plural form: its name is taken whole.
        KeyLevelRename.ofKey(project, ModuleSources.sourcesOf(project, module), key, plural = leaf && isPluralForm(key))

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
