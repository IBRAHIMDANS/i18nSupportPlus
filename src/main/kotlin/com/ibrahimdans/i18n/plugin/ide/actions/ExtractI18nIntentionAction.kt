package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.factory.CallTemplate
import com.ibrahimdans.i18n.plugin.factory.TranslationExtractor
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogKeyNotes
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.dialog.ExtractKeyDialog
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.whenMatches
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.PsiElementBaseIntentionAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.psi.PsiElement
import com.intellij.util.concurrency.AppExecutorUtil

internal class DefaultExtractor : TranslationExtractor {
    override fun canExtract(element: PsiElement): Boolean = false
    override fun text(element: PsiElement): String = ""
    override fun isExtracted(element: PsiElement): Boolean = false
}

/**
 * Intention action of i18n key extraction.
 *
 * [extractor], when given, is tried before the extractors of the source languages: a quick fix
 * reporting a text no language extracts — the markup of an Angular template — passes its own.
 */
class ExtractI18nIntentionAction(private val extractor: TranslationExtractor? = null) : PsiElementBaseIntentionAction(), IntentionAction {

    private val request = KeyRequest()

    private val keyCreator = KeyCreator()

    override fun getText() = PluginBundle.getMessage("action.intention.extract.key")

    override fun getFamilyName() = "ExtractI18nIntentionAction"

    override fun invoke(project: Project, editor: Editor, element: PsiElement) =
        ApplicationManager.getApplication().invokeLater {
            doInvoke(editor, project, element)
        }

    private fun getExtractor(element: PsiElement): TranslationExtractor =
        extractor?.takeIf { it.canExtract(element) && !it.isExtracted(element) } ?: Extensions.LANG
            .extensionList
            .map {it.translationExtractor()}
            .filter { it.canExtract(element) }
            .whenMatches { extractors -> !extractors.any { it.isExtracted(element) } }
            ?.firstOrNull()
            ?: DefaultExtractor()

    /**
     * Reads what the dialog shows — the keys already holding the text, the namespaces and their
     * files — then opens it, and applies the answer.
     *
     * The reading walks the file-type index, which the platform forbids on the EDT: it runs in a
     * non-blocking read action, and the dialog starts back on the EDT, as in [KeyCreator]. A
     * project without any translation file keeps the prompts that create one.
     */
    private fun doInvoke(editor: Editor, project: Project, element: PsiElement) {
        val extractor = getExtractor(element)
        extractor.refusal(element)?.let { HintManager.getInstance().showErrorHint(editor, it); return }
        val text = extractor.text(element).trim()
        ReadAction.nonBlocking<ExtractKeyModel> {
            ExtractKeyModel.load(
                project, element, text, ExistingKeyFinder.find(text, element),
                CallTemplate.call(extractor, element), extractor.variables(element), extractor.scopeNamespaces(element)
            )
        }
            .inSmartMode(project)
            .expireWith(project)
            .expireWhen { editor.isDisposed || !element.isValid }
            .finishOnUiThread(ModalityState.defaultModalityState()) { model ->
                if (model.namespaces.isEmpty()) return@finishOnUiThread createKey(editor, project, extractor, element, model)
                val range = editor.document.createRangeMarker(extractor.textRange(element))
                val answer = opener(project, model, element)
                if (answer != null) apply(editor, project, extractor, range, model, answer)
                range.dispose()
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * Writes the translations [answer] asks for and replaces the text with the call, in one
     * command: one Ctrl+Z undoes the extraction as a whole. [range] follows the text through any
     * edit made while the dialog was open. A key no file takes leaves the text in the code.
     */
    private fun apply(
        editor: Editor,
        project: Project,
        extractor: TranslationExtractor,
        range: RangeMarker,
        model: ExtractKeyModel,
        answer: ExtractAnswer
    ) {
        if (!range.isValid) return
        val call = when (answer) {
            is ExtractAnswer.Reuse -> model.reusePreview(answer.key)
            is ExtractAnswer.Create -> model.preview(answer.namespace, answer.key, answer.variables)
        }
        var refused = emptyList<Pair<String, WriteResult>>()
        WriteCommandAction.runWriteCommandAction(project, getText(), null, {
            if (answer is ExtractAnswer.Create) {
                val key = model.fullKey(answer.namespace, answer.key)
                val viewModel = DialogViewModel(project)
                val results = model.writes(answer).map { write ->
                    val written = if (write.suffix.isEmpty()) key else model.fullKey(answer.namespace, answer.key + write.suffix)
                    write.source.displayPath to viewModel.saveTranslation(write.source, written, write.value, write.overwrite)
                }
                refused = results.filter { (_, result) -> result.refused }
                if (results.isNotEmpty() && refused.size == results.size) return@runWriteCommandAction
                if (!answer.note.isEmpty) DialogKeyNotes.keep(project, model.noteKey(answer), model.sources(answer.namespace), answer.note)
            }
            editor.document.replaceString(range.startOffset, range.endOffset, call)
            extractor.postProcess(editor, range.startOffset)
        })
        if (refused.isNotEmpty()) HintManager.getInstance().showErrorHint(
            editor, PluginBundle.message("write.refused.message", WriteResult.describe(refused).joinToString(" "))
        )
        editor.caretModel.primaryCaret.removeSelection()
    }

    /**
     * The prompts of a project without any translation file: a key, then the file it creates —
     * see [KeyCreator]. The call is the one the dialog would write for that key, through
     * [ExtractKeyModel.reusePreview]: the module's default value included, `t('key', 'Text')`.
     */
    private fun createKey(editor: Editor, project: Project, extractor: TranslationExtractor, element: PsiElement, model: ExtractKeyModel) {
        val document = editor.document
        val text = model.text
        val requestResult = request.key(project, text)
        if (requestResult.isCancelled) return
        if (requestResult.key == null) {
            Messages.showInfoMessage(
                PluginBundle.getMessage("action.intention.extract.key.invalid"),
                PluginBundle.getMessage("action.intention.extract.key.invalid.title")
            )
            return
        }
        val i18nKey = requestResult.key
        val call = model.reusePreview(i18nKey.source)
        val range = extractor.textRange(element)
        keyCreator.createKey(project, i18nKey, text, editor) {
            document.replaceString(range.startOffset, range.endOffset, call)
            extractor.postProcess(editor, range.startOffset)
        }
        editor.caretModel.primaryCaret.removeSelection()
    }

    override fun isAvailable(project: Project, editor: Editor?, element: PsiElement): Boolean =
        getExtractor(element).canExtract(element)

    companion object {
        /**
         * Shows the dialog and returns its answer, null when cancelled. A test swaps it for a
         * scripted answer: a `DialogWrapper` cannot be shown in a test container.
         */
        internal var opener: (Project, ExtractKeyModel, PsiElement) -> ExtractAnswer? = { project, model, element ->
            ExtractKeyDialog(project, model, element).let { if (it.showAndGet()) it.answer else null }
        }
    }
}

