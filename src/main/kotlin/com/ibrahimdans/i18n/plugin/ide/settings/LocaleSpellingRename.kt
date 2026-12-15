package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.refactoring.rename.RenameProcessor

/**
 * Renaming the files or folders of a locale spelled two ways (`zh_CN` beside `zh-CN`) to one spelling:
 * the one most files use, the column the table shows them under ([LocaleSpellings.columns]).
 *
 * Only offered when every rename is safe: a file or folder of the wanted name already there would mean
 * merging two sets of translations, which a rename cannot do; a locale not written in a file or folder
 * name (a vue-i18n `<i18n>` block, a module template's `{lang}`) has nothing to rename.
 */
internal object LocaleSpellingRename {

    /** [file] to be renamed [newName]: a locale-named file (`zh_CN.json`) or a locale folder (`zh_CN/`). */
    data class Rename(val file: VirtualFile, val newName: String)

    /** The spelling the locale is renamed to, and the renames that get it there. */
    data class Plan(val target: String, val renames: List<Rename>)

    /** For each locale [sources] spell several ways, by its [LocaleSpellings.normalize]d form: its plan, when it has a safe one. */
    fun plans(sources: List<LocalizationSource>): Map<String, Plan> {
        val columns = LocaleSpellings.columns(sources.map { it.localeLabel() })
        return sources.groupBy { LocaleSpellings.normalize(it.localeLabel()) }
            .filterValues { group -> group.map { it.localeLabel() }.toSet().size > 1 }
            .mapNotNull { (locale, group) -> planOf(group, columns.getValue(group.first().localeLabel()))?.let { locale to it } }
            .toMap()
    }

    private fun planOf(group: List<LocalizationSource>, target: String): Plan? {
        val renames = group.filter { it.localeLabel() != target }.map { renameOf(it, target) ?: return null }.distinct()
        val safe = renames.all { (file, newName) -> file.parent?.findChild(newName) == null } &&
            renames.map { it.file.parent to it.newName }.distinct().size == renames.size
        return if (safe) Plan(target, renames) else null
    }

    private fun renameOf(source: LocalizationSource, target: String): Rename? {
        if (source.host != null || source.locale != null) return null
        val file = source.tree?.value()?.containingFile?.virtualFile ?: return null
        val label = source.localeLabel()
        return when {
            file.nameWithoutExtension == label -> Rename(file, "$target.${file.extension}")
            file.parent?.name == label -> Rename(file.parent, target)
            else -> null
        }
    }

    /**
     * Applies [plan] through the IDE's rename refactoring, which updates what points at the files (an
     * `import zh from './zh_CN.json'`). On the event dispatch thread, outside a write action.
     */
    fun apply(project: Project, plan: Plan) {
        val psiManager = PsiManager.getInstance(project)
        plan.renames.forEach { (file, newName) ->
            if (!file.isValid) return@forEach
            val element = if (file.isDirectory) psiManager.findDirectory(file) else psiManager.findFile(file)
            element?.let { RenameProcessor(project, it, newName, false, false).run() }
        }
    }
}
