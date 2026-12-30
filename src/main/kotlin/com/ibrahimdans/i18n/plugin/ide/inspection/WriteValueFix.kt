package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.openapi.project.Project

/**
 * Writes [newValue] in place of the reported value, through the path *Sync Keys* and *Add missing
 * key* write with ([DialogViewModel.saveTranslation]), so JSON and YAML are handled alike.
 */
internal class WriteValueFix(private val fixName: String, private val newValue: String, private val family: String = fixName) : LocalQuickFix {

    override fun getName(): String = fixName
    override fun getFamilyName(): String = family

    /** The fix writes through the localization source, i.e. the physical file: no preview on a copy. */
    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo =
        IntentionPreviewInfo.EMPTY

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val literal = descriptor.psiElement ?: return
        val source = TranslationFileScope.sourceOf(literal.containingFile ?: return) ?: return
        val config = Settings.getInstance(project).config()
        val key = TranslationFileKeys.pathOf(literal).fold("") { spelled, segment -> KeySpelling.child(config, spelled, segment) }
        val result = DialogViewModel(project).saveTranslation(source, KeysSynchronizer().buildFullKey(key, config), newValue)
        PluginNotifications.notifyRefused(project, listOf(source.displayPath to result))
    }
}
