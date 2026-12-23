package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.translate.TranslatedBy
import com.ibrahimdans.i18n.plugin.translate.Translation
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import javax.swing.JComponent
import javax.swing.table.DefaultTableModel

/**
 * The preview of *Fill Missing Translations*: one row per key — keep it or not, key, source text,
 * proposal, note, engine — local or not. A proposal the engine got wrong, or a key not sent, shows its reason in the note,
 * unchecked and locked. A plural form translated from `other` comes unchecked, noted for review.
 * Filling several locales at once adds a *Locale* column after the key. Retranslating values already
 * there — *Retranslate Stale Translations* — adds a *Current value* column before the proposal: the
 * value each one replaces.
 *
 * A value taken from the module's own translations ([MachineFill.Proposal.memory]) reads *Project
 * memory* as its engine. It comes checked when every key translating the text agrees, unchecked with a
 * note when they do not: the most frequent translation is proposed, the choice left to the user.
 *
 * Under the table, *Mark written values for review* when the values land under [reviewRoots] — the
 * roots of the modules they belong to: checked when reviews are already on in all of them (their
 * `.i18n-reviews` folder exists), unchecked otherwise. Checking it turns them on there when writing.
 * A retranslation where reviews are on always marks what it writes: the box stays checked, locked —
 * unmarked, a value would no longer say which source it was translated from. Where they are off — values
 * stale in git history, lagging locales — the box is hidden: correcting values already there is no
 * reason to turn reviews on.
 */
internal class MachineTranslationPreviewDialog(
    project: Project,
    target: String,
    private val proposals: List<MachineFill.Proposal>,
    reviewRoots: Collection<VirtualFile> = emptyList(),
) : DialogWrapper(project) {

    /** Several target locales in one preview: each row says which one it fills. */
    private val severalLocales = proposals.map { it.locale }.distinct().size > 1

    /** The proposals replace values already there: each row shows the one it replaces. */
    private val replacing = proposals.any { it.item.current != null }

    internal val model = object : DefaultTableModel(
        listOfNotNull(
            "",
            PluginBundle.message("action.fill.column.key"),
            PluginBundle.message("action.fill.column.locale").takeIf { severalLocales },
            PluginBundle.message("action.fill.column.source"),
            PluginBundle.message("action.retranslate.column.current").takeIf { replacing },
            PluginBundle.message("action.fill.column.proposal"),
            PluginBundle.message("action.fill.column.note"),
            PluginBundle.message("action.fill.column.engine")
        ).toTypedArray(),
        0
    ) {
        override fun getColumnClass(column: Int): Class<*> = if (column == 0) java.lang.Boolean::class.java else String::class.java
        override fun isCellEditable(row: Int, column: Int) = column == 0 && proposals[row].result is Translation.Done
    }

    /** Whether the values written are marked to review; hidden when no root is known to keep the marks, or when replacing values where reviews are off. */
    internal val markForReview = JBCheckBox(PluginBundle.message("action.fill.preview.markReview")).apply {
        val store = ReviewStore.getInstance(project)
        val enabled = reviewRoots.isNotEmpty() && reviewRoots.all { store.isEnabled(it) }
        isSelected = enabled
        isVisible = reviewRoots.isNotEmpty() && (enabled || !replacing)
        if (replacing && enabled) {
            isEnabled = false
            toolTipText = PluginBundle.message("action.retranslate.preview.markReview")
        } else if (!enabled) {
            toolTipText = PluginBundle.message("action.fill.preview.markReview.enable")
        }
    }

    private val table = JBTable(model)

    init {
        proposals.forEach { proposal ->
            val memory = proposal.memory
            val row = when (val result = proposal.result) {
                is Translation.Done -> when {
                    proposal.item.needsReview -> Triple(false, result.text, proposal.item.reviewNote ?: PluginBundle.message("action.fill.review"))
                    memory != null && !memory.unanimous -> Triple(false, result.text, PluginBundle.message("action.fill.memory.divergent"))
                    else -> Triple(true, result.text, "")
                }
                is Translation.Failed -> Triple(false, "", PluginBundle.message("action.fill.rejected", result.reason))
            }
            val engine = if (memory != null) PluginBundle.message("action.fill.engine.memory")
            else (proposal.result as? Translation.Done)?.engine?.let { engineLabel(it) }.orEmpty()
            model.addRow(listOfNotNull<Any>(
                row.first, proposal.item.key, proposal.locale.takeIf { severalLocales }, proposal.item.source,
                proposal.item.current.orEmpty().takeIf { replacing }, row.second, row.third, engine
            ).toTypedArray())
        }
        title = PluginBundle.message(if (replacing) "action.retranslate.preview.title" else "action.fill.preview.title", target, proposals.size)
        init()
        model.addTableModelListener { refresh() }
        refresh()
    }

    /** The button says how many values it writes, and writes none when none is checked. */
    private fun refresh() {
        val checked = proposals.indices.count { model.getValueAt(it, 0) == true }
        setOKButtonText(PluginBundle.message("action.fill.preview.ok", checked))
        isOKActionEnabled = checked > 0
    }

    /** What did not translate, by reason, in full: the note of a row cuts it short. */
    internal fun failureNotes(): List<String> = proposals
        .mapNotNull { (it.result as? Translation.Failed)?.reason }
        .groupingBy { it }.eachCount()
        .map { (reason, count) ->
            if (reason.isBlank()) PluginBundle.message("action.fill.preview.failed", count)
            else PluginBundle.message("action.fill.preview.failed.reason", count, StringUtil.escapeXmlEntities(reason))
        }

    /** Opens after a computation, over whatever is being typed: Enter in the table writes nothing. */
    override fun getPreferredFocusedComponent(): JComponent = table

    /** The checked proposals, `key -> translation`, of a single target locale. */
    fun accepted(): Map<String, String> = acceptedByLocale().values.fold(emptyMap()) { all, keys -> all + keys }

    /** The checked proposals, `locale -> key -> translation`. */
    fun acceptedByLocale(): Map<String, Map<String, String>> =
        proposals.indices
            .filter { model.getValueAt(it, 0) == true }
            .mapNotNull { row -> (proposals[row].result as? Translation.Done)?.let { proposals[row] to it.text } }
            .groupBy({ it.first.locale }, { it.first.item.key to it.second })
            .mapValues { it.value.toMap() }

    /**
     * Where each checked proposal comes from, `locale -> key -> machine:<engine>`, when the values
     * written are to be marked for review; null when they are not.
     */
    fun reviewOrigins(): Map<String, Map<String, String>>? {
        if (!markForReview.isVisible || !markForReview.isSelected) return null
        return proposals.indices
            .filter { model.getValueAt(it, 0) == true }
            .mapNotNull { row -> (proposals[row].result as? Translation.Done)?.let { proposals[row] to MachineFill.originOf(it) } }
            .groupBy({ it.first.locale }, { it.first.item.key to it.second })
            .mapValues { it.value.toMap() }
    }

    override fun createCenterPanel(): JComponent {
        table.setShowGrid(false)
        table.accessibleContext.accessibleName = title
        table.columnModel.getColumn(0).maxWidth = JBUI.scale(32)
        fitColumns(table, first = 1)
        val review = proposals.count { it.item.needsReview && it.result is Translation.Done }
        val remembered = proposals.count { it.memory != null }
        val notes = failureNotes() + listOfNotNull(
            PluginBundle.message("action.fill.preview.review", review).takeIf { review > 0 },
            PluginBundle.message("action.fill.preview.memory", remembered).takeIf { remembered > 0 }
        )
        return panel {
            row { cell(JBScrollPane(table).apply { preferredSize = JBUI.size(WIDTH, HEIGHT) }).align(Align.FILL) }.resizableRow()
            notes.forEach { note -> row { text(note, NOTE_WIDTH) } }
            row { cell(markForReview) }.visible(markForReview.isVisible)
        }
    }

    internal companion object {
        private const val WIDTH = 820
        private const val HEIGHT = 320

        /** In characters: a long reason wraps instead of setting the width of the dialog. */
        private const val NOTE_WIDTH = 110

        /** `DeepL`, or `Ollama (local)` for an engine on the user's machine: after a fallback, where each text went. */
        fun engineLabel(engine: TranslatedBy): String =
            if (engine.local) PluginBundle.message("action.fill.engine.local", engine.name) else engine.name
    }
}
