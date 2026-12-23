package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile

/**
 * Flags leaf translation entries that share the same (non-blank) value within a single
 * locale file. Identical values often signal copy-paste mistakes or keys that should be
 * merged, helping translators keep a file DRY.
 *
 * The check is scoped to one file: the same value living in two different locale files is
 * expected and never flagged. Blank values are ignored — they are covered by
 * [EmptyTranslationValueInspection].
 *
 * Two keys saying the same thing in every locale can be merged ([MergeKeyFix]).
 */
class DuplicateTranslationValueInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nDuplicateValue"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        if (TranslationFileScope.sourceOf(holder.file) == null) return PsiElementVisitor.EMPTY_VISITOR

        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element !is PsiFile) return
                val values = TranslationPsi.allEntries(element).mapNotNull { entry -> entry.text?.let { it to entry.keyElement } }
                val duplicates = duplicated(values)
                if (duplicates.isEmpty()) return
                val merges = MergeKeyFix.offeredIn(element, duplicates)
                duplicates.forEach { holder.registerProblem(it, MESSAGE, *merges[it].orEmpty().toTypedArray()) }
            }
        }
    }

    internal companion object {
        private val MESSAGE: String get() = PluginBundle.message("inspection.duplicate.message")

        /**
         * The keys of [values] — (text, key) pairs of one locale file — whose non-blank text another
         * key holds too. The rule the table's *Duplicate values* filter applies as well.
         */
        fun <K> duplicated(values: List<Pair<String, K>>): List<K> =
            values.filter { it.first.isNotBlank() }
                .groupBy({ it.first }, { it.second })
                .values.filter { it.size > 1 }
                .flatten()
    }
}
