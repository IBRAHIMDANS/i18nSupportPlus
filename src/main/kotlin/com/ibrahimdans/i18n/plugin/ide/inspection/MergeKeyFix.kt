package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.extensions.localization.arb.ArbCatalogues
import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.actions.KeyMerge
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

/** Merges the reported key into [kept], which says the same thing in every locale ([KeyMerge]), once confirmed. */
internal class MergeKeyFix(private val kept: String) : LocalQuickFix {

    override fun getName(): String = PluginBundle.message("inspection.duplicate.fix.name", kept)
    override fun getFamilyName(): String = PluginBundle.message("inspection.duplicate.fix.family")

    // Reads the code's usages and asks first, then opens its own write command.
    override fun startInWriteAction(): Boolean = false

    /** The merge touches the code and every locale: no preview on a copy. */
    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo = IntentionPreviewInfo.EMPTY

    /** After the command the platform opened for the fix, left empty: the merge opens a global one of its own. */
    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val element = descriptor.psiElement ?: return
        val key = DeleteI18nKeyAction.spelledKey(element, Settings.getInstance(project).config()) ?: return
        val module = ModuleSources.ownerOf(project, element.containingFile?.virtualFile)
        ApplicationManager.getApplication().invokeLater({ KeyMerge.merge(project, module, key, kept) }, project.disposed)
    }

    companion object {
        /** Beyond a few, the Alt+Enter list stops being a choice. */
        private const val MAX_OFFERED = 3

        /**
         * The merges offered on each of [duplicates], the keys of [file] sharing a text with another one: into
         * those whose values are the same in every locale. None in an ARB catalogue, whose calls are getters
         * of a generated class no search here sees.
         */
        fun offeredIn(file: PsiFile, duplicates: List<PsiElement>): Map<PsiElement, List<MergeKeyFix>> {
            if (ArbCatalogues.isArb(file.originalFile.virtualFile)) return emptyMap()
            val project = file.project
            val config = Settings.getInstance(project).config()
            val translations = TranslationDataLoader.loadAllTranslations(project, ModuleSources.ownerOf(project, file.originalFile.virtualFile))
            val keys = duplicates.mapNotNull { element -> DeleteI18nKeyAction.spelledKey(element, config)?.let { element to it } }.toMap()
            val byValues = keys.values.groupBy { translations[it] }
            return keys.mapValues { (_, key) ->
                byValues[translations[key]].orEmpty()
                    .filter { it != key && KeyMerge.sameEverywhere(translations, key, it, config.pluralSeparator) }
                    .take(MAX_OFFERED).map(::MergeKeyFix)
            }
        }
    }
}
