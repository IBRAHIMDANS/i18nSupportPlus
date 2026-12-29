package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.check.ValueText
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a sentence in Latin letters in a locale written in another alphabet: `Save your changes` in `ja`.
 *
 * *Value copied from the reference locale* only knows a value equal to today's reference; this one also finds the
 * English text left behind when the reference was reworded, and a value pasted in the wrong language. A value equal
 * to the reference is left to it.
 */
class WrongAlphabetInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nWrongAlphabet"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val locale by lazy { TranslationFileScope.sourceOf(holder.file)?.localeLabel() }
        return referenceValueVisitor(holder) { literal, value, reference ->
            val label = locale ?: return@referenceValueVisitor
            if (value != reference && ValueText.isInAnotherScript(value, label)) {
                holder.registerProblem(literal, PluginBundle.message("inspection.alphabet.message", label), *RetranslateValueFix.of(literal))
            }
        }
    }
}
