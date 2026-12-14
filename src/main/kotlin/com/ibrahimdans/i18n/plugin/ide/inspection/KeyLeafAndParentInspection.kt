package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.check.LeafAndParent
import com.ibrahimdans.i18n.plugin.check.LeafAndParentCheck
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile

/**
 * Flags a key that is both a value and a parent ([LeafAndParentCheck]), on both sides:
 * - in one file, `"a": "x"` beside `"a.b": "y"` — the value and the key under it are reported;
 * - against the reference locale's file for the same namespace, `a` a text here and an object
 *   there, or the reverse.
 *
 * The plugin resolves `a.b` by walking `a`, which stops at its text, and turning flat keys into
 * nested ones keeps only one of the two. Read on JSON and YAML files; a `.properties` bundle, whose
 * keys are flat names, is never inspected.
 */
class KeyLeafAndParentInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nKeyLeafAndParent"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        if (TranslationFileScope.sourceOf(holder.file) == null) return PsiElementVisitor.EMPTY_VISITOR

        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element is PsiFile) checkFile(element, holder)
            }
        }
    }

    private fun checkFile(file: PsiFile, holder: ProblemsHolder) {
        val config = Settings.getInstance(file.project).config()
        val separator = config.keySeparator
        val entries = TranslationPsi.allEntries(file)
            .filter { it.text != null }
            .associateBy { LeafAndParentCheck.split(TranslationFileKeys.pathOf(it.keyElement), separator) }
        if (entries.isEmpty()) return

        val reported = HashSet<List<String>>()
        for (conflict in LeafAndParentCheck.run(entries.keys, entries.keys)) {
            reported += conflict.key
            holder.registerProblem(entries.getValue(conflict.key).keyElement, messageOf(conflict, referenceLocale = null))
        }

        val source = TranslationFileScope.sourceOf(file) ?: return
        if (config.ignoresLocale(source.localeLabel())) return
        val reference = TranslationFileKeys.referenceFileOf(file) ?: return
        val referenceKeys = TranslationFileKeys.translationLeaves(reference).keys.map { LeafAndParentCheck.split(it, separator) }
        val referenceLocale = TranslationFileScope.referenceLocaleFor(file, source)
        for (conflict in LeafAndParentCheck.run(entries.keys, referenceKeys)) {
            if (conflict.key in reported) continue
            holder.registerProblem(entries.getValue(conflict.key).keyElement, messageOf(conflict, referenceLocale))
        }
    }

    private fun messageOf(conflict: LeafAndParent, referenceLocale: String?): String {
        val key = conflict.key.joinToString(".")
        val other = conflict.other.joinToString(".")
        return when {
            referenceLocale == null && conflict.isParent -> PluginBundle.message("inspection.keyLeafAndParent.parent.message", key, other)
            referenceLocale == null -> PluginBundle.message("inspection.keyLeafAndParent.child.message", key, other)
            conflict.isParent -> PluginBundle.message("inspection.keyLeafAndParent.reference.parent.message", key, other, referenceLocale)
            else -> PluginBundle.message("inspection.keyLeafAndParent.reference.child.message", key, other, referenceLocale)
        }
    }
}
