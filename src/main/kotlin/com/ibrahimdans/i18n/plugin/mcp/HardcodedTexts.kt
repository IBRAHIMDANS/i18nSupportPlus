package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.ide.actions.ExistingKeyFinder
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizeAction
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizePlan
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools.Refused
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager

/**
 * The hard-coded texts of the code, for an agent internationalizing an application: what *Internationalize…*
 * would extract, with the key it proposes ([I18nizePlan]). Only read.
 *
 * Names the JavaScript plugin's classes through the plan, so only [I18nHardcodedTextToolset], loaded with
 * that plugin, may reach it.
 */
internal class HardcodedTexts(private val project: Project) {

    /**
     * [text] at the 1-based [line] of [file], and the [key] proposed, as the code writes it; [reused] when a
     * translation holds the same text under it already. [createAs] is the key as the other tools spell it,
     * when that differs. [module] is said when the project has several, [refused] when no call can be written there.
     */
    data class Item(
        val file: String,
        val line: Int,
        val text: String,
        val key: String,
        val reused: Boolean,
        val createAs: String? = null,
        val module: String? = null,
        val refused: String? = null,
    )

    /** [items] from the [offset]th of [total]; [notText] counts the strings left out for looking like data. */
    data class Page(val total: Int, val offset: Int, val notText: Int, val items: List<Item>)

    /** At most [limit] texts of the file or folder [path], the whole project when blank. Needs a read action, off the EDT. */
    fun list(path: String?, limit: Int, offset: Int): Page {
        if (DumbService.isDumb(project)) throw Refused(KeyMaintenanceTools.INDEXING)
        val paths = ProjectPaths(project)
        val psiManager = PsiManager.getInstance(project)
        val files = I18nizeAction.sourceFiles(project, listOf(paths.find(path)), EmptyProgressIndicator())
            // A symbolic link in the folder may lead out of the project.
            .filter(paths::holds)
            .mapNotNull { psiManager.findFile(it) }
        val found = I18nizePlan.of(files).files.flatMap { plan -> plan.entries.map { plan to it } }
        val texts = found.filter { (_, entry) -> entry.uncheckedReason == null }
        val start = offset.coerceAtLeast(0)
        val page = texts.drop(start).take(limit.coerceAtLeast(1)).map { (plan, entry) -> itemOf(plan, entry, paths) }
        return Page(texts.size, start, found.size - texts.size, page)
    }

    private fun itemOf(plan: I18nizePlan.FilePlan, entry: I18nizePlan.Entry, paths: ProjectPaths): Item {
        val file = plan.file.virtualFile
        val document = PsiDocumentManager.getInstance(project).getDocument(plan.file)
        val line = document?.getLineNumber(entry.candidate.literal.textRange.startOffset) ?: 0
        return Item(
            paths.relative(file), line + 1, entry.candidate.originalText, entry.key, entry.reused,
            createAs = if (entry.reused) null else toolKeyOf(entry, Settings.getInstance(project).config()).takeIf { it != entry.key },
            module = if (ModuleScopes(project).all().size < 2) null
                else ModuleSources.ownerOf(project, file)?.let { it.name.ifBlank { it.rootDirectory } },
            refused = entry.refusal,
        )
    }

    /** The key [entry] proposes as the tools spell it, `ns:key`, whatever separator the code writes, or none for a flat key. */
    private fun toolKeyOf(entry: I18nizePlan.Entry, config: Config): String {
        val written = ExistingKeyFinder.spell(entry.namespace, emptyList(), config)
        return ReviewKey(entry.namespace, entry.key.removePrefix(written)).spelling(config.defaultNamespaces())
    }
}
