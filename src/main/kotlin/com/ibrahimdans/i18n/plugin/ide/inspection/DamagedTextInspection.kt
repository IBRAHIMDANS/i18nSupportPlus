package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.check.ValueText
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a value damaged on its way to the file: text saved in the wrong encoding (`RÃ©glages`), characters nobody
 * sees that a spreadsheet or a web page left behind, a letter of another alphabet in the middle of a word. The
 * reference locale is checked too. *Repair the text* rewrites the value when what it was can be told.
 */
class DamagedTextInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nDamagedText"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        if (TranslationFileScope.sourceOf(holder.file) == null) return PsiElementVisitor.EMPTY_VISITOR
        // A file the IDE reads in another charset than the application shows damaged text and is right: repairing it would break it.
        if (holder.file.originalFile.virtualFile?.charset != Charsets.UTF_8) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val entry = TranslationPsi.entryOf(element) ?: return
                check(holder, entry.literal ?: return, entry.text ?: return)
            }
        }
    }

    private fun check(holder: ProblemsHolder, literal: PsiElement, value: String) {
        val repaired = ValueText.repaired(value)
        val mixed = ValueText.mixedWord(value)
        when {
            ValueText.hasLostCharacter(value) -> holder.registerProblem(literal, PluginBundle.message("inspection.damaged.lost"))
            repaired != null -> holder.registerProblem(
                literal, PluginBundle.message("inspection.damaged.message", repaired),
                WriteValueFix(PluginBundle.message("inspection.damaged.fix.name"), repaired),
            )
            mixed != null -> holder.registerProblem(literal, PluginBundle.message("inspection.damaged.mixed", mixed))
        }
    }
}
