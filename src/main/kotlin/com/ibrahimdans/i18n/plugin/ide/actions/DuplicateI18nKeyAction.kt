package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableKeyActions
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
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
        val (key, module) = ReadAction.compute<_, RuntimeException> {
            translationAt(element)?.let { translation ->
                val key = DeleteI18nKeyAction.spelledKey(translation, Settings.getInstance(project).config()) ?: return@let null
                key to ModuleSources.ownerOf(project, translation.containingFile?.originalFile?.virtualFile)
            }
        } ?: return
        TableKeyActions(project, module) {}.duplicate(key)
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
