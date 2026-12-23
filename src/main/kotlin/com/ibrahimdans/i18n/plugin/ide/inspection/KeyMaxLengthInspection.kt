package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.translate.PlaceholderMask
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a value longer than the *Maximum length* the team set for its key in *Edit Translation*
 * ([KeyNotes]): `Enregistrer les modifications` on a button said to hold 20 characters. The
 * reference's own values are checked too: the limit is the key's, whatever the language.
 *
 * On by default, since it says nothing about a key no one gave a limit. The length is
 * [ValueLengthInspection.measuredLength], the message's variables left out. An ICU plural or select
 * is not checked: only one of its branches is ever shown.
 */
class KeyMaxLengthInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nKeyMaxLength"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val project = holder.project
        if (DumbService.isDumb(project) || TranslationFileScope.sourceOf(holder.file) == null) return PsiElementVisitor.EMPTY_VISITOR
        val notes = KeyNotes.spelled(project, ModuleSources.ownerOf(project, holder.file.originalFile.virtualFile))
        if (notes.values.none { it.maxLength != null }) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val entry = TranslationPsi.entryOf(element) ?: return
                check(entry.literal ?: return, entry.text ?: return, notes, holder)
            }
        }
    }

    private fun check(literal: PsiElement, value: String, notes: Map<String, KeyNote>, holder: ProblemsHolder) {
        val config = Settings.getInstance(holder.project).config()
        val key = DeleteI18nKeyAction.spelledKey(literal, config) ?: return
        val limit = KeyNotes.noteFor(notes, key, config.pluralSeparator)?.maxLength ?: return
        val length = ValueLengthInspection.measuredLength(value)
        if (length <= limit || PlaceholderMask.mask(value).tokens.any { it.kind == PlaceholderMask.Kind.ICU }) return
        holder.registerProblem(literal, PluginBundle.message("inspection.maxLength.message", length, limit), *RetranslateValueFix.of(literal))
    }
}
