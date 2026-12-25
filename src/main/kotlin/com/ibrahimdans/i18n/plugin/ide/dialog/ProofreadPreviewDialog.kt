package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.ide.actions.Proofreading
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.JComponent

/**
 * What the engines remarked when proofreading the locales of [label]: one row per translation, kept or not in its
 * review thread. One [approved] by a person (`locale -> keys`) comes unchecked: keeping its row asks for a new
 * review. Under the table, what was not proofread and why.
 *
 * OK hands the remarks kept to [save] and closes only once they are recorded: they were paid for, and *Copy
 * Remarks* takes them out when they cannot be.
 */
internal class ProofreadPreviewDialog(
    project: Project,
    private val label: String,
    private val result: Proofreading.Result,
    approved: Map<String, Set<String>> = emptyMap(),
    private val save: (List<Proofreading.Found>) -> Boolean,
) : DialogWrapper(project) {

    private val severalLocales = result.found.distinctBy { it.locale }.size > 1

    internal val rows = CheckedRows(
        listOfNotNull(
            PluginBundle.message("action.fill.column.key"),
            PluginBundle.message("action.fill.column.locale").takeIf { severalLocales },
            PluginBundle.message("action.fill.column.source"),
            PluginBundle.message("action.retranslate.column.current"),
            PluginBundle.message("action.proofread.column.problem"),
            PluginBundle.message("action.fill.column.proposal"),
            PluginBundle.message("action.fill.column.note"),
            PluginBundle.message("action.fill.column.engine"),
        ),
        result.found.map { (remark, engine, locale) ->
            val applicable = remark.isApplicable(locale)
            val notes = listOfNotNull(
                PluginBundle.message("action.proofread.note.approved").takeIf { remark.entry.key in approved[locale].orEmpty() },
                remark.proposal?.takeIf { !applicable }?.let { PluginBundle.message("action.proofread.note.rejected", it) },
            )
            listOfNotNull(
                remark.entry.key, locale.takeIf { severalLocales }, remark.entry.source, remark.entry.translation, remark.problem,
                remark.proposal?.takeIf { applicable }.orEmpty(), notes.joinToString(" "), MachineTranslationPreviewDialog.engineLabel(engine)
            ).map(::asText)
        },
        accessibleName = PluginBundle.message("action.proofread.title"),
        headline = { checked, total -> PluginBundle.message("action.proofread.preview.selected", checked, total) },
        onChange = ::refresh,
    )

    init {
        title = PluginBundle.message("action.proofread.preview.title", label)
        init()
        result.found.forEachIndexed { index, found -> if (found.remark.entry.key in approved[found.locale].orEmpty()) rows.model.setValueAt(false, index, 0) }
        refresh()
    }

    /** The remarks still checked. */
    fun kept(): List<Proofreading.Found> = rows.checked().map(result.found::get)

    override fun doOKAction() {
        if (!isOKActionEnabled) return
        if (save(kept())) super.doOKAction() else setErrorText(PluginBundle.message("action.proofread.preview.unsaved", label))
    }

    /** OK, readable from tests, where a dialog has no buttons to find. */
    internal fun confirm() = doOKAction()

    override fun createLeftSideActions(): Array<Action> =
        arrayOf(object : DialogWrapperAction(PluginBundle.message("action.proofread.preview.copy")) {
            override fun doAction(e: ActionEvent?) = copy()
        })

    /** Copies the remarks checked, or all of them when none is. */
    internal fun copy() = CopyPasteManager.getInstance().setContents(StringSelection(Proofreading.textOf(kept().ifEmpty { result.found })))

    private fun refresh() {
        val checked = rows.checked().size
        setOKButtonText(PluginBundle.message("action.proofread.preview.ok", checked))
        isOKActionEnabled = checked > 0
    }

    /** Opens after a computation, over whatever is being typed: Enter in the table adds nothing. */
    override fun getPreferredFocusedComponent(): JComponent = rows.table

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row { cell(rows.withDetail(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
        (Proofreading.notesOf(result) + PluginBundle.message("action.proofread.preview.note")).forEach { note ->
            row { text(StringUtil.escapeXmlEntities(note), NOTE_WIDTH) }
        }
    }

    internal companion object {
        private const val WIDTH = 900
        private const val HEIGHT = 460

        /** In characters. */
        private const val NOTE_WIDTH = 110

        /** [text] shown as written: a cell opening with `<html>` would be rendered, and an engine's words could load an image. */
        internal fun asText(text: String): String = if (text.startsWith("<html", ignoreCase = true)) " $text" else text
    }
}
