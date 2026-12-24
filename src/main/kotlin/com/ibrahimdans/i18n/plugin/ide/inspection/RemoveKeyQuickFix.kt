package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertyAndSeparator
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/**
 * Whether the key-value [property] can go: not when a YAML alias or merge that stays refers to an anchor it holds.
 * A fix asks again when applied: in a batch, the fixes before it may have made the key the last of an anchored mapping.
 */
internal fun isRemovable(property: PsiElement): Boolean = TranslationPsi.anchoring(listOf(property)).isEmpty()

/**
 * Removes the reported key, with its value and separator, from its file: one write command, so one
 * undo restores it. Serves the inspections reporting a key defined twice, where one definition goes.
 */
internal class RemoveKeyQuickFix(private val nameKey: String) : LocalQuickFix {

    override fun getName(): String = PluginBundle.message(nameKey)
    override fun getFamilyName(): String = PluginBundle.message("inspection.removeKey.fix.family")

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val target = targetOf(descriptor.psiElement ?: return)
        if (target.isValid && isRemovable(target)) deletePropertyAndSeparator(target)
    }

    /** The key-value holding the reported name element. */
    private fun targetOf(element: PsiElement): PsiElement {
        val parent = element.parent
        return if (parent != null && TranslationPsi.nameOf(parent) != null) parent else element
    }
}
