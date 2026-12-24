package com.ibrahimdans.i18n.plugin.ide.actions

import com.intellij.psi.PsiDocumentManager
import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.plugin.ide.quickfix.CreateKeyQuickFix
import com.ibrahimdans.i18n.plugin.ide.quickfix.CreateTranslationFileQuickFix
import com.ibrahimdans.i18n.plugin.ide.quickfix.NewKey
import com.ibrahimdans.i18n.plugin.ide.quickfix.QuickFix
import com.ibrahimdans.i18n.plugin.ide.quickfix.UserChoice
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil

/**
 * Extracts translation key
 */
class KeyCreator {

    /**
     * Whether a translation file already exists decides between creating the key and creating
     * the file. Finding out walks the file-type index, which the platform forbids on the EDT as a
     * slow operation — and both extraction actions call this from the EDT. The lookup runs in
     * the background; the chosen quick fix, with its dialogs and writes, starts back on the EDT.
     */
    fun createKey(project:Project, i18nKey: FullKey, source: String, editor:Editor, onComplete: () -> Unit) =
        createKeys(project, listOf(NewKey(i18nKey, source)), editor, PluginBundle.getMessage("quickfix.create.key")) { written ->
            if (written.isNotEmpty()) onComplete()
        }

    /**
     * [createKey] for several keys: those having a file are written in one command named
     * [commandName]. [onWritten] receives the keys written, inside the command writing them — once
     * for the keys having a file, and again as each missing file is created.
     */
    internal fun createKeys(
        project: Project, keys: List<NewKey>, editor: Editor, commandName: String, onWritten: (Set<FullKey>) -> Unit
    ) {
        ReadAction.nonBlocking<Pair<List<NewKey>, List<NewKey>>> {
            // Asked in the caller's module, like the quick fix that writes the key.
            val service = project.service<LocalizationSourceService>()
            val caller = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
            keys.partition { (key, _) ->
                (if (caller != null) service.findSources(key.allNamespaces(), caller)
                else service.findSources(key.allNamespaces(), project)).isNotEmpty()
            }
        }
            .inSmartMode(project)
            .expireWith(project)
            .expireWhen { editor.isDisposed }
            .finishOnUiThread(ModalityState.defaultModalityState()) { (writable, withoutFile) ->
                if (writable.isNotEmpty()) CreateKeyQuickFix(writable, UserChoice(), commandName, onWritten).invoke(project, editor)
                // The first key creates the file of its namespace, which then receives the others.
                withoutFile.groupBy { it.fullKey.ns }.values.forEach { group ->
                    val first = group.first()
                    val others = group.drop(1)
                    createFile(project, first) {
                        onWritten(setOf(first.fullKey))
                        if (others.isNotEmpty()) createKeys(project, others, editor, commandName, onWritten)
                    }?.invoke(project, editor)
                }
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun createFile(project: Project, key: NewKey, onComplete: () -> Unit): QuickFix? {
        val (i18nKey, source) = key
        val config = Settings.getInstance(project).config()
        val contentGenerator = Extensions.LOCALIZATION.extensionList.find {
            it.config().id() == config.preferredLocalization
        }?.contentGenerator()
        val fileName = i18nKey.ns?.text ?: config.defaultNamespaces().firstOrNull() ?: "common"
        return contentGenerator?.let { CreateTranslationFileQuickFix(i18nKey, it, fileName, source, onComplete) }
    }
}
