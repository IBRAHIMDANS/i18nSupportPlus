package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.extensions.lang.js.HardcodedJsxTextInspection
import com.ibrahimdans.i18n.plugin.factory.CallTemplate
import com.ibrahimdans.i18n.plugin.factory.TranslationExtractor
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.TranslatableText
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.parser.KeyParserBuilder
import com.ibrahimdans.i18n.plugin.parser.RawKey
import com.ibrahimdans.i18n.plugin.utils.KeyElement
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlTag
import com.intellij.psi.xml.XmlText
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

private val JS_EXTENSIONS = setOf("js", "jsx", "ts", "tsx")

class BatchExtractI18nAction : AnAction() {

    private val keyCreator = KeyCreator()

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = file?.extension?.lowercase() in JS_EXTENSIONS
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return

        val candidates = collectCandidates(psiFile)
        if (candidates.isEmpty()) return

        // [ExistingKeyFinder] walks the file-type index, which the platform forbids on the EDT.
        ReadAction.nonBlocking<List<Candidate>> { withExistingKeys(candidates, psiFile) }
            .inSmartMode(project)
            .expireWith(project)
            .expireWhen { editor.isDisposed || !psiFile.isValid }
            .finishOnUiThread(ModalityState.defaultModalityState()) { found ->
                val dialog = BatchExtractDialog(project, found)
                if (dialog.showAndGet()) extract(project, editor, dialog.getSelectedCandidates())
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** [ExtractionCandidates.withExistingKeys]. */
    internal fun withExistingKeys(candidates: List<Candidate>, caller: PsiElement): List<Candidate> =
        ExtractionCandidates.withExistingKeys(candidates, caller)

    /**
     * [ExtractionCandidates.collect], without the strings that are code by their place — a hook's
     * namespace (`useTranslation('account')`), `{ ns: 'x' }`, an import ([TranslatableText.isNeverProposed]).
     * Filtered here and not in [ExtractionCandidates.collect], which *Internationalize…* filters itself.
     */
    internal fun collectCandidates(psiFile: PsiFile): List<Candidate> =
        ExtractionCandidates.collect(psiFile).filterNot { TranslatableText.isNeverProposed(it.literal) }

    /**
     * Replaces each of [selected] with its key, creating only the keys that do not exist yet.
     *
     * - A key the candidate already holds ([Candidate.existingKeys]) is reused: the literal is
     *   replaced and nothing is written to the translation files.
     * - The literals sharing a key — the same text twice in a file gets the same proposed key —
     *   create it once, with the first one's text, and are all replaced when it exists.
     *
     * Each replacement happens later, when its key creation completes, and every earlier one
     * shifts the text after it. The ranges are therefore tracked by [RangeMarker]s taken now,
     * before any write, rather than as offsets: an offset computed up front pointed at the wrong
     * text as soon as a preceding literal was replaced by a key of a different length.
     */
    internal fun extract(project: Project, editor: Editor, selected: List<Pair<Candidate, String>>) {
        val extractors = Extensions.LANG.extensionList.map { it.translationExtractor() }
        val config = Settings.getInstance(project).config()
        val parser = if (config.usesFlatKeys()) KeyParserBuilder.withoutTokenizer()
                     else KeyParserBuilder.withSeparators(config.nsSeparator, config.keySeparator)
        val replacements = selected.filter { (candidate, _) -> candidate.refusal == null }.map { (candidate, key) ->
            val extractor = extractors.first { it.canExtract(candidate.literal) }
            Replacement(candidate, key, extractor, editor.document.createRangeMarker(extractor.textRange(candidate.literal)))
        }
        val (reused, created) = replacements.partition { it.key in it.candidate.existingKeys }

        if (reused.isNotEmpty()) {
            WriteCommandAction.runWriteCommandAction(project, PluginBundle.message("action.batch.extract.title"), null, {
                reused.forEach { it.apply(editor, it.key) }
            })
        }
        for ((key, group) in created.groupBy { it.key }) {
            val fullKey = parser.build().parse(
                RawKey(listOf(KeyElement.literal(key))),
                emptyNamespace = config.usesFlatKeys(),
                firstComponentNamespace = config.firstComponentNs
            )
            if (fullKey == null) {
                group.forEach { it.marker.dispose() }
                continue
            }
            keyCreator.createKey(project, fullKey, group.first().candidate.originalText, editor) {
                group.forEach { it.apply(editor, fullKey.source) }
            }
        }
        editor.caretModel.primaryCaret.removeSelection()
    }

    /** A literal to replace by [key], at [marker], through its [extractor]'s template. */
    private class Replacement(
        val candidate: Candidate,
        val key: String,
        val extractor: TranslationExtractor,
        val marker: RangeMarker
    ) {
        private val template = CallTemplate.template(extractor, candidate.literal, candidate.originalText)

        fun apply(editor: Editor, source: String) {
            if (marker.isValid) {
                editor.document.replaceString(marker.startOffset, marker.endOffset, template("'$source'"))
                extractor.postProcess(editor, marker.startOffset)
            }
            marker.dispose()
        }
    }

}

/**
 * The hard-coded texts of a file, as *Batch Extract* offers them and *Internationalize…* plans them.
 */
internal object ExtractionCandidates {

    /**
     * [candidates] with the keys already holding their text, the first one proposed instead of a
     * key derived from the text. Looked up in a single pass; needs a read action, off the EDT.
     */
    fun withExistingKeys(candidates: List<Candidate>, caller: PsiElement): List<Candidate> {
        val found = ExistingKeyFinder.findAll(candidates.map { it.originalText }, caller)
        return candidates.map { candidate ->
            val keys = found[candidate.originalText].orEmpty()
            candidate.copy(existingKeys = keys, proposedKey = keys.firstOrNull() ?: candidate.proposedKey)
        }
    }

    /**
     * Every string literal of [psiFile] an extractor accepts and has not extracted yet, and every
     * JSX text *Hardcoded text in JSX* reports — `<p>Save</p>`, `title="Home"` — in file order.
     *
     * The candidate is the literal's string *token*, not the [JSLiteralExpression] around it:
     * that is the element extractors are written for — `JsTranslationExtractor.canExtract` only
     * accepts `JS:STRING_LITERAL`, and its `textRange` is the token's parent. Handing them the
     * expression made the action find nothing in a JS or TS file, and would have replaced the
     * whole enclosing statement had it found something.
     *
     * A JSX text is taken by the inspection's rules ([HardcodedJsxTextInspection.hardcodedText]):
     * once per tag, with its variables (`Hello {name}` becomes `Hello {{name}}`), visible attributes
     * only. A tag's text used to come up through the tag itself — a JSX tag is a literal expression
     * — without those rules (`<code>`, `<Trans>`, punctuation alone) and without its attributes.
     */
    fun collect(psiFile: PsiFile): List<Candidate> {
        val extractors = Extensions.LANG.extensionList.map { it.translationExtractor() }
        val literals = PsiTreeUtil.findChildrenOfType(psiFile, JSLiteralExpression::class.java)
            // A JSX tag is a literal expression too: taken through its `<`, its text skipped the
            // inspection's rules. JSX comes from the inspection below instead.
            .filterNot { it is XmlTag }
            .mapNotNull { it.firstChild }
            .filter { literal ->
                extractors.any { it.canExtract(literal) && !it.isExtracted(literal) }
            }
        val jsxTexts = PsiTreeUtil.collectElements(psiFile) { it is XmlText || it is XmlAttributeValue }
            .mapNotNull { HardcodedJsxTextInspection.hardcodedText(it)?.leaf }
        return (literals + jsxTexts)
            .sortedBy { it.textRange.startOffset }
            // The literals of one concatenation (`'Hello ' + name + '!'`) are one message: replaced once.
            .distinctBy { literal -> extractors.first { it.canExtract(literal) }.textRange(literal) }
            .map { literal ->
                val extractor = extractors.first { it.canExtract(literal) }
                val text = extractor.text(literal).trim()
                Candidate(literal = literal, originalText = text, proposedKey = ExtractKeyModel.proposeKey(text), refusal = extractor.refusal(literal))
            }
            .filter { it.originalText.isNotEmpty() }
    }
}

internal data class Candidate(
    val literal: PsiElement,
    val originalText: String,
    val proposedKey: String,
    /** The keys already holding [originalText] in the reference locale; none when not looked up. */
    val existingKeys: List<String> = emptyList(),
    /**
     * Why the call to write is missing something the code lacks — react-intl's `useIntl()` — as
     * [TranslationExtractor.refusal] says: such a text is shown, but cannot be extracted.
     */
    val refusal: String? = null
)

/**
 * Whether *Batch Extract* checks [candidate] at first: only a text reading as a message is — a URL,
 * an identifier, a colour is offered unchecked ([TranslatableText.uncheckedReason]).
 */
internal fun isCheckedByDefault(candidate: Candidate): Boolean =
    candidate.refusal == null && TranslatableText.uncheckedReason(candidate.originalText) == null

/** Why [candidate] is offered unchecked, as the dialog shows it; null for a message. */
internal fun uncheckedReasonText(candidate: Candidate): String? =
    candidate.refusal ?: TranslatableText.uncheckedReason(candidate.originalText)?.message()

private class BatchExtractDialog(
    project: Project,
    private val candidates: List<Candidate>
) : DialogWrapper(project) {

    private val rows: List<Row> = candidates.map { Row(it) }

    private val selectAll = JBCheckBox().apply {
        addActionListener {
            rows.filter { it.checkBox.isEnabled }.forEach { it.checkBox.isSelected = isSelected }
            refresh()
        }
    }

    init {
        title = PluginBundle.message("action.batch.extract.title")
        init()
        rows.forEach { row ->
            row.checkBox.addItemListener { refresh() }
            row.keyField.document.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = refresh()
            })
        }
        refresh()
    }

    override fun createCenterPanel(): JComponent {
        val content = panel {
            row {
                cell(selectAll)
                label(PluginBundle.message("action.i18nize.preview.column.key"))
                label(PluginBundle.message("action.i18nize.preview.column.result"))
            }.layout(RowLayout.PARENT_GRID)
            rows.forEach { row ->
                row {
                    cell(row.checkBox)
                    cell(row.keyField).align(AlignX.FILL).resizableColumn()
                    cell(row.resultLabel)
                }.layout(RowLayout.PARENT_GRID)
            }
        }
        return JBScrollPane(content).apply {
            border = JBUI.Borders.empty()
            preferredSize = Dimension(JBUI.scale(WIDTH), minOf(JBUI.scale(MAX_HEIGHT), content.preferredSize.height + JBUI.scale(20)))
        }
    }

    /** The button says how many texts it extracts, and extracts none when none is checked. */
    private fun refresh() {
        val selectable = rows.filter { it.checkBox.isEnabled }
        val selected = getSelectedCandidates().size
        selectAll.isEnabled = selectable.isNotEmpty()
        selectAll.isSelected = selectable.isNotEmpty() && selectable.all { it.checkBox.isSelected }
        selectAll.text = PluginBundle.message("action.i18nize.preview.selected", rows.count { it.checkBox.isSelected }, rows.size)
        setOKButtonText(PluginBundle.message("action.i18nize.preview.ok", selected))
        isOKActionEnabled = selected > 0
    }

    fun getSelectedCandidates(): List<Pair<Candidate, String>> =
        rows.filter { it.checkBox.isSelected }
            .map { it.candidate to it.keyField.text.trim() }
            .filter { (_, key) -> key.isNotEmpty() }

    private inner class Row(val candidate: Candidate) {
        private val shown = StringUtil.shortenTextWithEllipsis(candidate.originalText, TEXT_WIDTH, 0)

        val checkBox = JBCheckBox(shown, isCheckedByDefault(candidate)).apply {
            isEnabled = candidate.refusal == null
            toolTipText = candidate.originalText
        }
        val keyField = JBTextField(candidate.proposedKey, KEY_COLUMNS).apply {
            accessibleContext.accessibleName = PluginBundle.message("action.i18nize.preview.key.name", shown)
        }

        /** Why the row starts unchecked, as in the *Internationalize…* preview; once checked, what its key is. */
        val resultLabel = JBLabel().apply {
            if (candidate.existingKeys.size > 1) toolTipText = candidate.existingKeys.joinToString("<br>", "<html>", "</html>")
            showResult(this)
            checkBox.addItemListener { showResult(this) }
        }

        private fun showResult(label: JBLabel) {
            label.text = uncheckedReasonText(candidate).takeIf { !checkBox.isSelected }
                ?: PluginBundle.message(if (candidate.existingKeys.isEmpty()) "action.i18nize.status.new" else "action.i18nize.status.reused")
        }
    }

    private companion object {
        const val WIDTH = 820
        const val MAX_HEIGHT = 400
        const val KEY_COLUMNS = 28
        const val TEXT_WIDTH = 40
    }
}
