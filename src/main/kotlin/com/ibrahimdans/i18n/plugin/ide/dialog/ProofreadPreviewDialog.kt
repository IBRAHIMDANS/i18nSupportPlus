package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.ide.actions.Proofreading
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent

/**
 * What the engines remarked when proofreading [target]: one row per translation, kept or not in its review
 * thread. One [approved] by a person comes unchecked: keeping its row asks for a new review. Under the table,
 * what was not proofread and why.
 */
internal class ProofreadPreviewDialog(
    project: Project,
    target: String,
    private val result: Proofreading.Result,
    approved: Set<String> = emptySet(),
) : DialogWrapper(project) {

    internal val rows = CheckedRows(
        listOf(
            PluginBundle.message("action.fill.column.key"),
            PluginBundle.message("action.fill.column.source"),
            PluginBundle.message("action.retranslate.column.current"),
            PluginBundle.message("action.proofread.column.problem"),
            PluginBundle.message("action.fill.column.proposal"),
            PluginBundle.message("action.fill.column.note"),
            PluginBundle.message("action.fill.column.engine"),
        ),
        result.found.map { (remark, engine) ->
            val applicable = remark.isApplicable(target)
            val notes = listOfNotNull(
                PluginBundle.message("action.proofread.note.approved").takeIf { remark.entry.key in approved },
                remark.proposal?.takeIf { !applicable }?.let { PluginBundle.message("action.proofread.note.rejected", it) },
            )
            listOf(
                remark.entry.key, remark.entry.source, remark.entry.translation, remark.problem,
                remark.proposal?.takeIf { applicable }.orEmpty(), notes.joinToString(" "), MachineTranslationPreviewDialog.engineLabel(engine)
            ).map(::asText)
        },
        accessibleName = PluginBundle.message("action.proofread.title"),
        headline = { checked, total -> PluginBundle.message("action.proofread.preview.selected", checked, total) },
        onChange = ::refresh,
    )

    init {
        title = PluginBundle.message("action.proofread.preview.title", target)
        init()
        result.found.forEachIndexed { index, found -> if (found.remark.entry.key in approved) rows.model.setValueAt(false, index, 0) }
        refresh()
    }

    /** The remarks still checked. */
    fun kept(): List<Proofreading.Found> = rows.checked().map(result.found::get)

    private fun refresh() {
        val checked = rows.checked().size
        setOKButtonText(PluginBundle.message("action.proofread.preview.ok", checked))
        isOKActionEnabled = checked > 0
    }

    /** Opens after a computation, over whatever is being typed: Enter in the table adds nothing. */
    override fun getPreferredFocusedComponent(): JComponent = rows.table

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row { cell(rows.scrollPane(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
        (Proofreading.notesOf(result) + PluginBundle.message("action.proofread.preview.note")).forEach { note ->
            row { text(StringUtil.escapeXmlEntities(note), NOTE_WIDTH) }
        }
    }

    internal companion object {
        private const val WIDTH = 900
        private const val HEIGHT = 320

        /** In characters. */
        private const val NOTE_WIDTH = 110

        /** [text] shown as written: a cell opening with `<html>` would be rendered, and an engine's words could load an image. */
        internal fun asText(text: String): String = if (text.startsWith("<html", ignoreCase = true)) " $text" else text
    }
}
