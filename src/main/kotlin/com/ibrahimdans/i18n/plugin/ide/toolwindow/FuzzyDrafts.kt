package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.extensions.localization.plain.`object`.PoTranslationPsi
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ReadOnlyModificationException
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/** Accepts the fuzzy PO drafts of the table's cells, in the files [viewModel] reads them from. */
internal class FuzzyDrafts(private val viewModel: TableViewModel) : CompositeKeyResolver<PsiElement> {

    /**
     * Takes the fuzzy PO draft of each of [cells] (`key to locale`) as it is, in one command: one Ctrl+Z
     * gives them all their flag back. Returns the cells left as they were. Must be called on the EDT.
     */
    fun accept(
        project: Project, cells: List<Pair<String, String>>, moduleConfig: ModuleConfig? = null,
    ): List<Pair<String, String>> {
        val config = Settings.getInstance(project).config()
        val files = cells.map { it to viewModel.findSourceFor(project, it.first, it.second, moduleConfig) }
        var left = emptyList<Pair<String, String>>()
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("toolwindow.table.accept.draft.command"))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                left = files.filterNot { (cell, source) ->
                    source != null && accept(source, KeysSynchronizer().buildFullKey(cell.first, config))
                }.map { it.first }
            }
        return left
    }

    private fun accept(source: LocalizationSource, fullKey: FullKey): Boolean = try {
        val ref = resolveCompositeKey(fullKey.compositeKey, source)
        val node = if (ref != null && ref.unresolved.isEmpty()) ref.element else null
        val element = node?.takeUnless { it.isTree() }?.value()
        element != null && PoTranslationPsi.isPo(element) && PoTranslationPsi.acceptDraft(element)
    } catch (_: ReadOnlyModificationException) {
        // A read-only file, as for an edit of the cell.
        false
    }
}
