package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableKeyActions
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement

/**
 * *Duplicate Key…* of the table, on the key under the caret in the code or in a translation file: see
 * [KeyDuplication]. The calls keep the key they name.
 */
class DuplicateI18nKeyAction : AnAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = elementAtCaret(e)?.let(::translationAt) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val element = elementAtCaret(e) ?: return
        // Off the EDT: leading a call to its translation reads the translation files.
        val (key, module) = ProgressManager.getInstance().runProcessWithProgressSynchronously<Pair<String, ModuleConfig?>?, RuntimeException>(
            { ReadAction.compute<Pair<String, ModuleConfig?>?, RuntimeException> { keyAt(element) } },
            PluginBundle.message("action.duplicate.key.title"), true, project,
        ) ?: return
        TableKeyActions(project, module) {}.duplicate(key)
    }

    /** The key at [element], spelled as the table spells it, and the module of its translations. */
    private fun keyAt(element: PsiElement): Pair<String, ModuleConfig?>? {
        val translation = element.takeIf { it.isValid }?.let(::translationAt) ?: return null
        val key = DeleteI18nKeyAction.spelledKey(translation, Settings.getInstance(element.project).config()) ?: return null
        return key to ModuleSources.ownerOf(element.project, translation.containingFile?.originalFile?.virtualFile)
    }

    private fun elementAtCaret(e: AnActionEvent): PsiElement? {
        val file = e.getData(CommonDataKeys.PSI_FILE) ?: return null
        val offset = e.getData(CommonDataKeys.EDITOR)?.caretModel?.offset ?: return null
        return file.findElementAt(offset) ?: file.findElementAt(offset - 1)
    }

    /** The translation the key at [element] leads to, itself in a translation file; null on a group of keys. */
    private fun translationAt(element: PsiElement): PsiElement? {
        val reference = DeleteI18nKeyAction.referenceAt(element)
            ?: return element.takeIf { DeleteI18nKeyAction.translationPathAt(it) != null }
        return reference.references.map { it.reference }.filter { it.unresolved.isEmpty() }
            .firstNotNullOfOrNull { found -> found.element?.takeUnless { it.isTree() }?.value() }
    }
}
