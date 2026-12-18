package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.ParsedFormat
import com.ibrahimdans.i18n.plugin.check.BundleImportPlan
import com.ibrahimdans.i18n.plugin.format.ParsedNode
import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.readableFile
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * The values an import would overwrite though the project changed them after the export: the export was made
 * from what the platform held then, so it carries the earlier text back. Told by git: a value that differs from
 * the one its file held in its last commit before the export changed since. Without git, or without the
 * export's date, nothing is found.
 */
internal object BundleConflicts {

    /** `(key, locale)` of [plan]'s values -> why each is one. Off the EDT: runs `git`. */
    fun find(project: Project, module: ModuleConfig?, plan: BundleImportPlan, exportedAt: Long?): Map<Pair<String, String>, String> {
        exportedAt ?: return emptyMap()
        val git = GitStaleTranslations.of(project) ?: return emptyMap()
        val config = Settings.getInstance(project).config()
        // The value replaced, under the name the project knows it by: a renamed key's is its old one.
        val replaced = (plan.updates + plan.sourceChanges).filter { it.current != null }.map { Triple(it.key, it, it.key) } +
            plan.renames.flatMap { rename -> rename.values.filter { it.current != null }.map { Triple(it.key, it, rename.from) } }
        if (replaced.isEmpty()) return emptyMap()

        val sources = ReadAction.compute<List<com.ibrahimdans.i18n.LocalizationSource>, RuntimeException> { TranslationDataLoader.findSources(project, module) }
        val earlier = HashMap<VirtualFile, Map<List<String>, String>?>()
        val reason = PluginBundle.message("action.bundle.import.conflict")
        val found = mutableMapOf<Pair<String, String>, String>()
        for ((key, entry, projectKey) in replaced) {
            val file = ReadAction.compute<VirtualFile?, RuntimeException> {
                translationFileFor(projectKey, entry.locale, sources, config)?.let { ModuleSources.readableFile(it)?.virtualFile }
            } ?: continue
            val then = earlier.getOrPut(file) { git.contentBefore(file, exportedAt)?.let { parse(it, file.extension.orEmpty()) } } ?: continue
            if (then[KeySpelling.segmentsOf(projectKey, config)] != entry.current) found[key to entry.locale] = reason
        }
        return found
    }

    /** The texts of a file's earlier version by key path; null when it does not parse. */
    private fun parse(text: String, extension: String): Map<List<String>, String>? {
        val format = ParsedFormat.entries.firstOrNull { extension.lowercase() in it.extensions } ?: return null
        val tree = format.parse(text.removePrefix("\uFEFF"), extension.lowercase()) ?: return null
        val result = HashMap<List<String>, String>()
        fun walk(node: Tree<ParsedNode>, path: List<String>) {
            if (node.isTree()) node.entries().orEmpty().forEach { (name, child) -> walk(child, path + name) }
            else node.value().value?.let { if (path.isNotEmpty()) result[path] = it }
        }
        walk(tree, emptyList())
        return result
    }
}
