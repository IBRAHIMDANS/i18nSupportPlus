package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationEntry
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile

/**
 * Flags a text translated in two ways in one file: `Save` is `Enregistrer` under one key, `Sauvegarder` under
 * another. The translation most keys use is the one proposed, the first of the file when none is ahead.
 *
 * Off by default: a word may need two translations (*Open*, the verb and the state). Plural forms are left out,
 * since a language may tell apart forms English writes alike.
 */
class InconsistentTranslationInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nInconsistentTranslation"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        if (TranslationFileScope.sourceOf(holder.file) == null) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element is PsiFile) check(element, holder)
            }
        }
    }

    private class Translated(val key: String, val value: String, val entry: TranslationEntry)

    private fun check(file: PsiFile, holder: ProblemsHolder) {
        val references = TranslationFileKeys.referenceTranslations(file).ifEmpty { return }
        val pluralSeparator = Settings.getInstance(file.project).config().pluralSeparator
        TranslationPsi.allEntries(file)
            .mapNotNull { entry ->
                val value = entry.text?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                Translated(TranslationFileKeys.keyOf(entry.property), value, entry)
            }
            .filter { PluralKey.stripSuffix(it.key, pluralSeparator) == it.key }
            .groupBy { references[it.key]?.trim().orEmpty() }
            .filterKeys { it.isNotEmpty() }
            .forEach { (reference, translations) -> report(reference, translations, holder) }
    }

    private fun report(reference: String, translations: List<Translated>, holder: ProblemsHolder) {
        // maxBy keeps the first of the file when several are as frequent.
        val usual = translations.groupBy { it.value }.values.maxBy { it.size }.first()
        for (translation in translations) {
            // A value equal to the reference is not translated yet, which another inspection says.
            if (translation.value == usual.value || translation.value == reference) continue
            holder.registerProblem(
                translation.entry.literal ?: continue,
                PluginBundle.message("inspection.inconsistent.message", reference, usual.value, usual.key),
                WriteValueFix(
                    PluginBundle.message("inspection.inconsistent.fix.name", usual.value), usual.value,
                    PluginBundle.message("inspection.inconsistent.fix.family"),
                ),
            )
        }
    }
}
