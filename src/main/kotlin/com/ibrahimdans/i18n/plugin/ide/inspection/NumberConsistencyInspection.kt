package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.check.ValueText
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a value whose numbers, or e-mail address, are not the reference locale's: `30 days` translated `3 jours`,
 * or a price changed in the source only. See [ValueText] for what counts as the same number.
 *
 * Off by default: a project may give each country its own price or phone number.
 */
class NumberConsistencyInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nNumberConsistency"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        referenceValueVisitor(holder) { literal, value, reference ->
            ValueText.differentNumbers(value, reference)?.let { (expected, found) ->
                val message = when {
                    expected.isEmpty() -> PluginBundle.message("inspection.numbers.extra", found.joinToString())
                    found.isEmpty() -> PluginBundle.message("inspection.numbers.missing", expected.joinToString())
                    else -> PluginBundle.message("inspection.numbers.different", found.joinToString(), expected.joinToString())
                }
                holder.registerProblem(literal, message)
            }
            val lost = ValueText.lostAddresses(value, reference)
            if (lost.isNotEmpty()) holder.registerProblem(literal, PluginBundle.message("inspection.numbers.address", lost.joinToString()))
        }
}
