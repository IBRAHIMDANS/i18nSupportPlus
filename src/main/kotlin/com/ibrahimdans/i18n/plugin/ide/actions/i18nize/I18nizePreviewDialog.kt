package com.ibrahimdans.i18n.plugin.ide.actions.i18nize

import com.ibrahimdans.i18n.plugin.ide.actions.ExistingKeyFinder
import com.ibrahimdans.i18n.plugin.ide.actions.ExtractKeyModel
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.dialog.KeyCheck
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.key.parser.KeyParserBuilder
import com.ibrahimdans.i18n.plugin.parser.RawKey
import com.ibrahimdans.i18n.plugin.utils.KeyElement
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

/**
 * What the preview of *Internationalize…* holds, apart from its widgets: one [Row] per text of the
 * plan, checked or not, with its key as typed — and what that key would do ([status]).
 *
 * [existing] gives, for each planned file, the keys its module holds in the reference locale with
 * their value, spelled like [I18nizePlan.Entry.key]: a key typed over one of them reuses it when it
 * holds the same text, and keeps its value — the text then shows another one — when it does not.
 */
internal class I18nizePreviewModel(
    val plan: I18nizePlan,
    private val existing: Map<PsiFile, Map<String, String>>,
    private val config: Config
) {

    inner class Row(val file: PsiFile, val entry: I18nizePlan.Entry) {
        /** Data the plan flags (a URL, an identifier, a date…) starts unchecked. */
        var selected: Boolean = entry.checkedByDefault

        /** A text the plan refuses ([I18nizePlan.Entry.refusal]) cannot be checked. */
        val selectable: Boolean get() = entry.refusal == null
        var key: String = entry.key
            set(value) {
                field = value
                spelled = spelledKey(value.trim(), entry.namespace)
            }

        /** [key] as the keys of [existing] are spelled, whichever way it was typed: compared on every keystroke, hence kept. */
        internal var spelled: String = spelledKey(key.trim(), entry.namespace)
            private set

        val text: String get() = entry.candidate.originalText

        /** The namespace [key] goes to: the one it writes, else the text's own. */
        fun namespace(): String = namespaceOf(key.trim(), entry.namespace)

        /** The value [key] holds in the reference locale already, if any. */
        fun existingValue(): String? = existing[file]?.get(spelled)

        /** The value the reference locale will hold under [key]: the one there, kept, else the text. */
        fun value(): String = existingValue() ?: text

        fun status(): Status = statusOf(this)

        /** The key [key] cannot live with, among those of its module and of the other checked texts; null when none. */
        fun conflict(): ExtractKeyModel.Conflict? {
            if (existingValue() != null) return null
            val module = existing[file]
            ExtractKeyModel.conflict(module.orEmpty().keys, spelled, keySeparator)?.let { return it }
            if (!selected) return null
            val others = rows.filter { it !== this && it.selected && existing[it.file] === module }.mapTo(mutableSetOf()) { it.spelled }
            return ExtractKeyModel.conflict(others, spelled, keySeparator)
        }
    }

    /** What a row's key would do; [isError] blocks the extraction. */
    enum class Status(val isError: Boolean) {
        /** A new key, holding the text. */
        NEW(false),
        /** An existing key holding the same text: nothing to write in the translations. */
        REUSED(false),
        /** An existing key holding another text: its value is kept, the text would show it. */
        TAKEN(false),
        EMPTY(true),
        INVALID(true),
        /** Another checked text of another value gets the same key: one of them would be lost. */
        CLASH(true),
        /** The key goes under a translation, or already holds keys: it cannot be written. See [Row.conflict]. */
        CONFLICT(true)
    }

    /** The keys, as [KeyCheck] tells them apart: flat keys have no separator to split on. */
    private val keySeparator = if (config.usesFlatKeys()) "" else config.keySeparator

    val files: List<Pair<PsiFile, List<Row>>> = plan.files.map { file -> file.file to file.entries.map { Row(file.file, it) } }

    val rows: List<Row> = files.flatMap { it.second }

    private fun statusOf(row: Row): Status {
        val key = row.key.trim()
        val namespace = row.namespace()
        when (DialogViewModel.checkKey(pathOf(key, namespace), keySeparator, emptySet())) {
            KeyCheck.EMPTY -> return Status.EMPTY
            KeyCheck.INVALID_SEGMENT -> return Status.INVALID
            KeyCheck.TAKEN, KeyCheck.AVAILABLE -> Unit
        }
        if (row.selected && rows.any { it !== row && it.selected && it.key.trim() == key && it.namespace() == namespace && it.text != row.text }) {
            return Status.CLASH
        }
        if (row.conflict() != null) return Status.CONFLICT
        val value = row.existingValue() ?: return Status.NEW
        return if (value.trim() == row.text.trim()) Status.REUSED else Status.TAKEN
    }

    /** [key] without the [namespace] it may write. */
    private fun pathOf(key: String, namespace: String): String =
        if (config.nsSeparator.isNotEmpty()) key.removePrefix("$namespace${config.nsSeparator}") else key

    /** [key] as [ExistingKeyFinder.spell] spells it: a flat key, or one whose first component is its namespace, already is. */
    private fun spelledKey(key: String, fallback: String): String {
        if (config.usesFlatKeys() || config.firstComponentNs) return key
        val namespace = namespaceOf(key, fallback)
        return ExistingKeyFinder.spell(namespace, listOf(pathOf(key, namespace)), config)
    }

    /** The first checked row whose key blocks the extraction. */
    fun firstError(): Row? = rows.firstOrNull { it.selected && it.status().isError }

    /** How many keys the accepted plan creates: two texts sharing one count once, an existing one not at all. */
    fun newKeys(): Int = rows.filter { it.selected && it.selectable && it.status() == Status.NEW }
        .distinctBy { it.namespace() to it.key.trim() }.size

    /** The plan as accepted: the checked texts only, each with its key as typed. */
    fun accepted(): I18nizePlan = I18nizePlan(files.mapNotNull { (file, rows) ->
        val entries = rows.filter { it.selected && it.selectable }.map { row ->
            val key = row.key.trim()
            if (key == row.entry.key) row.entry
            else row.entry.copy(key = key, namespace = row.namespace(), reused = row.status() == Status.REUSED)
        }
        if (entries.isEmpty()) null else I18nizePlan.FilePlan(file, entries)
    })

    /**
     * The namespace [key] writes, parsed the way [I18nizeApply] parses it; [fallback] when it writes
     * none — the text's own, which its component's hook declares — or when the first component
     * stands for the namespace, which every key then writes.
     */
    private fun namespaceOf(key: String, fallback: String): String {
        if (config.usesFlatKeys() || config.firstComponentNs || key.isEmpty()) return fallback
        val parsed = KeyParserBuilder.withSeparators(config.nsSeparator, config.keySeparator).build()
            .parse(RawKey(listOf(KeyElement.literal(key))), emptyNamespace = false, firstComponentNamespace = false)
        return parsed?.ns?.text?.takeIf { it.isNotBlank() } ?: fallback
    }
}

/**
 * The preview of *Internationalize…* and, over a single file, of *Batch Extract*: one collapsible
 * group per file, and in it a row per text under the same three columns — the text with its check box, its key (editable, checked while typed, as
 * in the *Create key* dialog) and what extracting it does (new key, reused, or why it is skipped).
 * The box above checks or unchecks every text, a file's own box those of the file.
 *
 * [translatable] — the project has opted in to machine translation — adds a check box, checked, to
 * translate the new keys into the other locales once the texts are extracted.
 */
internal class I18nizePreviewDialog(
    project: Project,
    private val model: I18nizePreviewModel,
    translatable: Boolean = false,
    title: String = PluginBundle.message("action.i18nize.title")
) : DialogWrapper(project) {

    /** *Translate the other locales*, there only when the project has opted in to machine translation. */
    internal val translateBox: JBCheckBox? =
        if (translatable) JBCheckBox(PluginBundle.message("action.i18nize.preview.translate"), true) else null

    /** Every text at once; its text says how many are checked. */
    internal val selectAll = JBCheckBox()

    /** What the button will add. */
    internal val consequence = JBLabel()

    private val fields = mutableMapOf<I18nizePreviewModel.Row, JBTextField>()
    private val statuses = mutableMapOf<I18nizePreviewModel.Row, JBLabel>()
    private val rowBoxes = mutableMapOf<I18nizePreviewModel.Row, JBCheckBox>()
    private val fileBoxes = mutableMapOf<PsiFile, JBCheckBox>()

    init {
        this.title = title
        init()
        initValidation()
        refresh()
    }

    /** The plan as accepted, once the dialog closed with its button. */
    fun accepted(): I18nizePlan = model.accepted()

    /** Whether the new keys are to be machine-translated into the other locales. */
    fun translateOthers(): Boolean = translateBox?.isSelected == true

    /** Opens after a computation, over whatever is being typed: not on the button that writes. */
    override fun getPreferredFocusedComponent(): JComponent = selectAll

    override fun createCenterPanel(): JComponent {
        selectAll.addActionListener { check(model.rows, selectAll.isSelected) }
        val content = panel {
            model.files.forEach { (file, rows) ->
                collapsibleGroup(PluginBundle.message("action.i18nize.preview.file", file.name, rows.size)) {
                    row {
                        val all = JBCheckBox(PluginBundle.message("action.i18nize.preview.column.text"))
                        all.toolTipText = PluginBundle.message("action.i18nize.preview.all")
                        all.accessibleContext.accessibleName = PluginBundle.message("action.i18nize.preview.all")
                        all.addActionListener { check(rows, all.isSelected) }
                        fileBoxes[file] = all
                        cell(all)
                        cell(header(PluginBundle.message("action.i18nize.preview.column.key")))
                        cell(header(PluginBundle.message("action.i18nize.preview.column.result")))
                    }.layout(RowLayout.PARENT_GRID)
                    rows.forEach { row -> textRow(row) }
                }.expanded = model.files.size <= EXPANDED_FILES
            }
        }
        val scroll = JBScrollPane(content).apply {
            border = JBUI.Borders.empty()
            preferredSize = JBUI.size(WIDTH, HEIGHT)
        }
        return panel {
            row { cell(selectAll) }
            row { cell(scroll).align(Align.FILL) }.resizableRow()
            row { cell(consequence) }
            translateBox?.let { box -> row { cell(box) } }
        }
    }

    private fun header(text: String) = JBLabel(text).apply { foreground = UIUtil.getContextHelpForeground() }

    private fun check(rows: List<I18nizePreviewModel.Row>, checked: Boolean) {
        rows.filter { it.selectable }.forEach { row ->
            row.selected = checked
            rowBoxes[row]?.isSelected = checked
        }
        refresh()
    }

    private fun Panel.textRow(row: I18nizePreviewModel.Row) {
        row {
            val shown = StringUtil.shortenTextWithEllipsis(row.text, TEXT_WIDTH, 0)
            val box = JBCheckBox(shown, row.selected).apply {
                toolTipText = row.text
                isEnabled = row.selectable
                addActionListener {
                    row.selected = isSelected
                    refresh()
                }
            }
            rowBoxes[row] = box
            cell(box)
            val field = JBTextField(row.key, KEY_COLUMNS).apply {
                accessibleContext.accessibleName = PluginBundle.message("action.i18nize.preview.key.name", shown)
                document.addDocumentListener(object : DocumentAdapter() {
                    override fun textChanged(e: DocumentEvent) {
                        row.key = text
                        refresh()
                    }
                })
            }
            fields[row] = field
            cell(field).align(AlignX.FILL).resizableColumn()
            statuses[row] = JBLabel().also { cell(it) }
        }.layout(RowLayout.PARENT_GRID)
    }

    /**
     * Says, next to every key, what it does now — a key typed in one row can clash with another —
     * and keeps the boxes, the count and the button in step with the texts.
     */
    private fun refresh() {
        model.rows.forEach { row ->
            val status = row.status()
            statuses[row]?.apply {
                text = reasonText(row) ?: statusText(row, status)
                // Several keys hold the text: the one proposed is only the first.
                val holders = row.entry.candidate.existingKeys
                toolTipText = if (holders.size > 1) holders.joinToString("<br>", "<html>", "</html>") { StringUtil.escapeXmlEntities(it) } else text
                icon = when {
                    !row.selected -> null
                    status.isError -> AllIcons.General.Error
                    status == I18nizePreviewModel.Status.TAKEN -> AllIcons.General.Warning
                    else -> null
                }
                isEnabled = row.selected
            }
            fields[row]?.isEnabled = row.selected
        }
        model.files.forEach { (file, rows) ->
            fileBoxes[file]?.isSelected = allChecked(rows)
            fileBoxes[file]?.isEnabled = rows.any { it.selectable }
        }
        val selected = model.rows.count { it.selected && it.selectable }
        selectAll.isSelected = allChecked(model.rows)
        selectAll.text = PluginBundle.message("action.i18nize.preview.selected", selected, model.rows.size)
        consequence.text = PluginBundle.message("action.i18nize.preview.consequence", model.newKeys())
        setOKButtonText(PluginBundle.message("action.i18nize.preview.ok", selected))
        isOKActionEnabled = selected > 0
    }

    /** Whether every text that can be checked is: the next click on the box unchecks them. */
    private fun allChecked(rows: List<I18nizePreviewModel.Row>): Boolean =
        rows.filter { it.selectable }.let { selectable -> selectable.isNotEmpty() && selectable.all { it.selected } }

    private fun statusText(row: I18nizePreviewModel.Row, status: I18nizePreviewModel.Status): String = when (status) {
        I18nizePreviewModel.Status.NEW -> PluginBundle.message("action.i18nize.status.new")
        I18nizePreviewModel.Status.REUSED -> PluginBundle.message("action.i18nize.status.reused")
        I18nizePreviewModel.Status.TAKEN -> PluginBundle.message(
            "action.i18nize.status.taken", StringUtil.shortenTextWithEllipsis(row.value(), TEXT_WIDTH, 0)
        )
        I18nizePreviewModel.Status.EMPTY -> PluginBundle.message("dialog.translation.error.key.empty")
        I18nizePreviewModel.Status.INVALID -> PluginBundle.message("dialog.translation.key.status.invalid")
        I18nizePreviewModel.Status.CLASH -> PluginBundle.message(
            "action.i18nize.status.clash",
            model.rows.firstOrNull { it !== row && it.selected && it.key.trim() == row.key.trim() && it.text != row.text }?.text.orEmpty()
        )
        I18nizePreviewModel.Status.CONFLICT -> row.conflict()?.message().orEmpty()
    }

    /** Why an unchecked text was offered unchecked, or cannot be extracted: shown instead of what its key would do. */
    private fun reasonText(row: I18nizePreviewModel.Row): String? =
        row.entry.refusal ?: row.entry.uncheckedReason?.takeIf { !row.selected }?.message()

    override fun doValidate(): ValidationInfo? {
        val row = model.firstError() ?: return null
        return ValidationInfo(statusText(row, row.status()), fields[row])
    }

    private companion object {
        const val WIDTH = 860
        const val HEIGHT = 440
        const val KEY_COLUMNS = 28
        const val TEXT_WIDTH = 40
        /** Up to this many files, every group opens expanded; past it, the list of files comes first. */
        const val EXPANDED_FILES = 5
    }
}
