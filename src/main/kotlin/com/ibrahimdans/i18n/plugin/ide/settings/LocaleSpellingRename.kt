package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.refactoring.rename.RenameProcessor

/**
 * Bringing a locale spelled two ways (`zh_CN` beside `zh-CN`) to one spelling: the one most files use,
 * the column the table shows them under ([LocaleSpellings.columns]).
 *
 * Each file of the other spelling is, by what stands at its new place:
 *  - nothing: **renamed** — the locale-named file (`zh_CN.json`) or the locale folder (`zh_CN/`) — through
 *    the IDE's rename refactoring, which updates what points at it;
 *  - the target folder, without a file of that name: **moved** into it (`zh_CN/auth.json` → `zh-CN/`);
 *  - a translation file of the target spelling: **merged** into it — its keys added, then the file deleted.
 *
 * Nothing is offered when a step could lose a translation: a key both files hold with two values, a key
 * one holds as a text and the other as a parent, a value that is not a text (a number, an array), a file
 * at the target place that holds no translations, or a locale not written in a file or folder name (a
 * vue-i18n `<i18n>` block, a module template's `{lang}`).
 */
internal object LocaleSpellingRename {

    sealed interface Step

    /** [file] renamed [newName]: a locale-named file or a locale folder. */
    data class Rename(val file: VirtualFile, val newName: String) : Step

    /** [file] moved into [folder], the target spelling's folder. */
    data class Move(val file: VirtualFile, val folder: VirtualFile) : Step

    /** [values] (path → value) added to [into], then [from] deleted. */
    data class Merge(val from: VirtualFile, val into: LocalizationSource, val values: Map<List<String>, String>) : Step

    /** The spelling the locale gets, and the steps that get it there. */
    data class Plan(val target: String, val steps: List<Step>) {
        /** Whether a file's keys go into another file, which the banner names differently from a rename. */
        val merges: Boolean get() = steps.any { it !is Rename }
    }

    /** For each locale [sources] spell several ways, by its [LocaleSpellings.normalize]d form: its plan, when it has a safe one. In a read action. */
    fun plans(sources: List<LocalizationSource>): Map<String, Plan> {
        val columns = LocaleSpellings.columns(sources.map { it.localeLabel() })
        return sources.groupBy { LocaleSpellings.normalize(it.localeLabel()) }
            .filterValues { group -> group.map { it.localeLabel() }.toSet().size > 1 }
            .mapNotNull { (locale, group) -> planOf(group, columns.getValue(group.first().localeLabel()))?.let { locale to it } }
            .toMap()
    }

    private fun planOf(group: List<LocalizationSource>, target: String): Plan? {
        val targets = group.filter { it.localeLabel() == target }
        val steps = group.filter { it.localeLabel() != target }.map { stepOf(it, target, targets) ?: return null }.distinct()
        val renamed = steps.filterIsInstance<Rename>().map { it.file.parent to it.newName }
        val moved = steps.filterIsInstance<Move>().map { it.folder to it.file.name }
        return if ((renamed + moved).let { it.distinct().size == it.size }) Plan(target, steps) else null
    }

    private fun stepOf(source: LocalizationSource, target: String, targets: List<LocalizationSource>): Step? {
        if (source.host != null || source.locale != null) return null
        val file = fileOf(source) ?: return null
        val parent = file.parent ?: return null
        val label = source.localeLabel()
        return when {
            file.nameWithoutExtension == label -> {
                val newName = "$target.${file.extension}"
                val there = parent.findChild(newName) ?: return Rename(file, newName)
                mergeOf(source, file, there, targets)
            }
            parent.name == label -> {
                val folder = parent.parent?.findChild(target) ?: return Rename(parent, target)
                if (!folder.isDirectory) return null
                val there = folder.findChild(file.name) ?: return Move(file, folder)
                mergeOf(source, file, there, targets)
            }
            else -> null
        }
    }

    /** [file] merged into [there], when [there] is a translation file of the target spelling and no value is lost. */
    private fun mergeOf(source: LocalizationSource, file: VirtualFile, there: VirtualFile, targets: List<LocalizationSource>): Step? {
        val into = targets.firstOrNull { fileOf(it) == there } ?: return null
        val psiFrom = source.tree?.value()?.containingFile ?: return null
        val psiInto = into.tree?.value()?.containingFile ?: return null
        val from = TranslationFileKeys.translationLeaves(psiFrom)
        val held = TranslationFileKeys.translationLeaves(psiInto)
        // A value the leaves skip (a number, an array) would be deleted with the file.
        if (source.tree?.let(::leafCount) != from.size) return null
        val added = from.filterKeys { it !in held }
        val clash = from.any { (path, value) -> held[path]?.let { it != value } ?: false } ||
            added.keys.any { path -> held.keys.any { it.isPrefixOf(path) || path.isPrefixOf(it) } }
        return if (clash) null else Merge(file, into, added)
    }

    private fun List<String>.isPrefixOf(other: List<String>) = size < other.size && other.subList(0, size) == this

    private fun leafCount(tree: Tree<PsiElement>): Int =
        if (tree.isLeaf()) 1 else tree.findChildren("").sumOf(::leafCount)

    private fun fileOf(source: LocalizationSource): VirtualFile? = source.tree?.value()?.containingFile?.virtualFile

    /**
     * Applies [plan]: the renames through the IDE's rename refactoring, which updates what points at the
     * files (an `import zh from './zh_CN.json'`), then the moves and merges in one command, one Ctrl+Z.
     * On the event dispatch thread, outside a write action. A file one of whose values the other refused is
     * kept, and a notification names it.
     */
    fun apply(project: Project, plan: Plan) {
        val psiManager = PsiManager.getInstance(project)
        plan.steps.filterIsInstance<Rename>().forEach { (file, newName) ->
            if (!file.isValid) return@forEach
            val element = if (file.isDirectory) psiManager.findDirectory(file) else psiManager.findFile(file)
            element?.let { RenameProcessor(project, it, newName, false, false).run() }
        }
        val others = plan.steps.filter { it !is Rename }
        if (others.isEmpty()) return
        val viewModel = DialogViewModel(project)
        val written = mutableListOf<Pair<String, WriteResult>>()
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("settings.diagnostics.command.mergeLocale", plan.target))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                val emptied = mutableSetOf<VirtualFile>()
                others.forEach { step ->
                    when (step) {
                        is Move -> if (step.file.isValid) {
                            step.file.parent?.let(emptied::add)
                            step.file.move(this, step.folder)
                        }
                        is Merge -> if (step.from.isValid) {
                            val results = step.values.map { (path, value) ->
                                val key = FullKey(path.joinToString("."), null, path.map { Literal(it) })
                                viewModel.saveTranslation(step.into, key, value, overwrite = false)
                            }
                            results.mapTo(written) { step.into.displayPath to it }
                            // A value the other file did not take is only left here.
                            if (results.none { it.refused }) {
                                step.from.parent?.let(emptied::add)
                                step.from.delete(this)
                            }
                        }
                        is Rename -> Unit
                    }
                }
                emptied.filter { it.isValid && it.isDirectory && it.children.isEmpty() }.forEach { it.delete(this) }
            }
        PluginNotifications.notifyRefused(project, written)
    }
}
