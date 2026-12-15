package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertyAndSeparator
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/**
 * Removes the reported key, with its value and separator, from its file: one write command, so one
 * undo restores it. Serves the inspections reporting a key defined twice, where one definition goes.
 */
internal class RemoveKeyQuickFix(private val nameKey: String) : LocalQuickFix {

    override fun getName(): String = PluginBundle.message(nameKey)
    override fun getFamilyName(): String = PluginBundle.message("inspection.removeKey.fix.family")

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val target = targetOf(descriptor.psiElement ?: return)
        if (target.isValid) deletePropertyAndSeparator(target)
    }

    /** The key-value holding the reported name element. */
    private fun targetOf(element: PsiElement): PsiElement {
        val parent = element.parent
        return if (parent != null && TranslationPsi.nameOf(parent) != null) parent else element
    }
}
