package com.ibrahimdans.i18n.extensions.localization.plain.`object`

import com.ibrahimdans.i18n.*
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.psi.PsiElement

/** PO/POT localization handler. Requires org.jetbrains.plugins.localization (GNU GetText) for PSI types. */
class PlainObjectLocalization : Localization<PsiElement> {
    override fun types(): List<LocalizationFileType> =
        listOf(FileTypeManager
            .getInstance()
            .getStdFileType("Locale"))
            .filter {it != PlainTextFileType.INSTANCE}
            .map {LocalizationFileType(it, listOf("pot"))}
    override fun contentGenerator(): ContentGenerator = PlainObjectContentGenerator()
    override fun writes() = FormatWrites(values = true, deletion = false, renaming = true, emptyFile = null)
    override fun referenceAssistant(): TranslationReferenceAssistant<PsiElement> = PlainObjectReferenceAssistant()
    override fun elementsTree(file: PsiElement): Tree<PsiElement> = PlainObjectTextTree(file)
    override fun matches(localizationFileType: LocalizationFileType, file: WorkspaceFile?, fileNames: List<String>): Boolean {
        val ext = file?.extension?.lowercase()
        return ext == "po" || ext == "pot"
    }
    override fun config(): LocalizationConfig = LocalizationConfigImpl("plainObject")
}