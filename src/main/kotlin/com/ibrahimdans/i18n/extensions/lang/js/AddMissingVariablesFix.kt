package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil

/**
 * Adds the variables [names] a translation call does not pass to its options object, creating the object
 * when the call has none: `t('greeting')` becomes `t('greeting', { name: name })`. Each value is the
 * variable's own name, a local of that name being the usual source, and the first one is selected so
 * typing replaces it.
 */
class AddMissingVariablesFix(private val names: List<String>) : LocalQuickFix {

    override fun getFamilyName(): String = PluginBundle.message("quickfix.interpolation.add.variables.family")

    override fun getName(): String = PluginBundle.message("quickfix.interpolation.add.variables", names.joinToString(", "))

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val key = descriptor.psiElement as? JSLiteralExpression ?: return
        val call = PsiTreeUtil.getParentOfType(key, JSCallExpression::class.java) ?: return
        val document = PsiDocumentManager.getInstance(project).getDocument(key.containingFile) ?: return
        val entries = names.joinToString(", ") { "$it: $it" }
        val options = InterpolationArgumentsInspection().plainOptionsOf(call, key)
        val last = options?.properties?.lastOrNull()
        val (start, end, text) = when {
            options == null -> Triple(call.arguments.last().textRange.endOffset, call.arguments.last().textRange.endOffset, ", { $entries }")
            last == null -> Triple(options.textRange.startOffset, options.textRange.endOffset, "{ $entries }")
            else -> Triple(last.textRange.endOffset, last.textRange.endOffset, ", $entries")
        }
        document.replaceString(start, end, text)
        PsiDocumentManager.getInstance(project).commitDocument(document)

        val editor = project.service<FileEditorManager>().selectedTextEditor?.takeIf { it.document == document } ?: return
        val value = start + text.indexOf("${names.first()}: ") + names.first().length + 2
        editor.caretModel.moveToOffset(value + names.first().length)
        editor.selectionModel.setSelection(value, value + names.first().length)
    }
}
