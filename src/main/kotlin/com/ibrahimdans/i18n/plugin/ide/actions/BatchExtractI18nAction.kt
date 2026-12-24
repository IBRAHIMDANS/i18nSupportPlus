package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.extensions.lang.js.HardcodedJsxTextInspection
import com.ibrahimdans.i18n.plugin.factory.CallTemplate
import com.ibrahimdans.i18n.plugin.factory.TranslationExtractor
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizePlan
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizePreviewDialog
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizePreviewModel
import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.TranslatableText
import com.ibrahimdans.i18n.plugin.ide.quickfix.NewKey
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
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
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlTag
import com.intellij.psi.xml.XmlText
import com.intellij.util.concurrency.AppExecutorUtil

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
        ReadAction.nonBlocking<I18nizePreviewModel> { preview(candidates, psiFile) }
            .inSmartMode(project)
            .expireWith(project)
            .expireWhen { editor.isDisposed || !psiFile.isValid }
            .finishOnUiThread(ModalityState.defaultModalityState()) { model ->
                val dialog = I18nizePreviewDialog(project, model, title = PluginBundle.message("action.batch.extract.title"))
                if (!dialog.showAndGet()) return@finishOnUiThread
                extract(project, editor, dialog.accepted().files.flatMap { it.entries }.map { it.candidate to it.key })
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** The preview of [candidates], the texts of [psiFile]: what *Internationalize…* shows, with this action's keys. */
    internal fun preview(candidates: List<Candidate>, psiFile: PsiFile): I18nizePreviewModel {
        val config = Settings.getInstance(psiFile.project).config()
        val entries = withExistingKeys(candidates, psiFile).map { candidate ->
            I18nizePlan.Entry(
                candidate,
                namespace = scopeNamespaces(candidate).firstOrNull() ?: config.defaultNamespaces().first(),
                key = candidate.proposedKey,
                reused = candidate.existingKeys.isNotEmpty(),
                uncheckedReason = TranslatableText.uncheckedReason(candidate.originalText),
                refusal = candidate.refusal
            )
        }
        val plan = I18nizePlan(listOf(I18nizePlan.FilePlan(psiFile, entries)))
        return I18nizePreviewModel(plan, mapOf(psiFile to ExistingKeyFinder.referenceValues(psiFile)), config)
    }

    /** [ExtractionCandidates.withExistingKeys], each key spelled as the `t` in scope of its text reads it. */
    internal fun withExistingKeys(candidates: List<Candidate>, caller: PsiElement): List<Candidate> {
        val config = Settings.getInstance(caller.project).config()
        return ExtractionCandidates.withExistingKeys(candidates, caller).map { candidate ->
            if (candidate.existingKeys.isEmpty()) return@map candidate
            val scope = scopeNamespaces(candidate)
            val keys = candidate.existingKeys.map { ExtractKeyModel.reusedKey(it, scope, config) }
            candidate.copy(existingKeys = keys, proposedKey = keys.first())
        }
    }

    /** The namespaces of the `useTranslation` whose `t` replaces [candidate]; empty for the default ones. */
    private fun scopeNamespaces(candidate: Candidate): List<String> =
        Extensions.LANG.extensionList.map { it.translationExtractor() }
            .firstOrNull { it.canExtract(candidate.literal) }?.scopeNamespaces(candidate.literal).orEmpty()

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
     * - A key writing no namespace goes to the one the `t` in scope reads (`useTranslation('account')`).
     * - A text whose key could not be written stays in the code.
     *
     * The values are asked first, then everything is written in one command: cancelling one leaves
     * the whole batch as it was, and one Ctrl+Z undoes it. Only a namespace without any file takes
     * more, [KeyCreator] creating the file first.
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

        val byKey = created.groupBy { replacement ->
            val fullKey = parser.build().parse(
                RawKey(listOf(KeyElement.literal(replacement.key))),
                emptyNamespace = config.usesFlatKeys(),
                firstComponentNamespace = config.firstComponentNs
            )
            val scope = scopeNamespaces(replacement.candidate).firstOrNull()
            if (fullKey != null && fullKey.ns == null && scope != null && ExtractKeyModel.qualifies(config)) fullKey.copy(ns = Literal(scope))
            else fullKey
        }
        val newKeys = byKey.mapNotNull { (fullKey, group) -> fullKey?.let { NewKey(it, group.first().candidate.originalText) } }
        val title = PluginBundle.message("action.batch.extract.title")

        if (newKeys.isNotEmpty()) {
            keyCreator.createKeys(project, newKeys, editor, title) { written ->
                // Applied once: a replacement done has no marker left.
                reused.forEach { it.apply(editor, it.key) }
                written.forEach { fullKey -> byKey.getValue(fullKey).forEach { it.apply(editor, fullKey.source) } }
            }
        } else if (reused.isNotEmpty()) {
            WriteCommandAction.runWriteCommandAction(project, title, null, { reused.forEach { it.apply(editor, it.key) } })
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
