package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.actions.FillMissingTranslationsAction
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/**
 * Translates the reported value again from the reference locale, previewed next to the value it
 * replaces ([MachineFill.translateKeys]): nothing is written before the preview is accepted. For the
 * inspections saying a translation is stale, too long or off the glossary — the engine is told the
 * glossary and the key's maximum length.
 */
internal class RetranslateValueFix : LocalQuickFix {

    override fun getFamilyName(): String = PluginBundle.message("inspection.retranslate.fix")

    // Translates in the background, asks, then opens its own write command.
    override fun startInWriteAction(): Boolean = false

    /** Computing the preview would send the text to the engine. */
    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo = IntentionPreviewInfo.EMPTY

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val element = descriptor.psiElement ?: return
        val file = element.containingFile ?: return
        val provider = FillMissingTranslationsAction.machineTranslator(project) ?: return
        val source = TranslationFileScope.sourceOf(file) ?: return
        val key = DeleteI18nKeyAction.spelledKey(element, Settings.getInstance(project).config()) ?: return
        MachineFill.translateKeys(
            project, ModuleSources.ownerOf(project, file.virtualFile), TranslationFileScope.referenceLocaleFor(file, source),
            mapOf(source.localeLabel() to listOf(key)), provider,
        )
    }

    companion object {
        /** The fix for the value of [literal]; none where machine translation is off, nor in the reference locale's own file. */
        fun of(literal: PsiElement): Array<LocalQuickFix> {
            if (FillMissingTranslationsAction.machineTranslator(literal.project) == null) return emptyArray()
            val file = literal.containingFile ?: return emptyArray()
            val source = TranslationFileScope.sourceOf(file) ?: return emptyArray()
            if (source.localeLabel() == TranslationFileScope.referenceLocaleFor(file, source)) return emptyArray()
            return arrayOf(RetranslateValueFix())
        }
    }
}
