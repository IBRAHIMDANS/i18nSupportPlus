package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.check.DuplicateKeyCheck
import com.ibrahimdans.i18n.plugin.check.FileKeys
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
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
 * Flags a key that another file of the same locale and namespace defines too ([DuplicateKeyCheck]):
 * `src/a/locales/en.json` and `src/b/locales/en.json` both holding `title`, or `locales/en.json`
 * beside `locales/en.yaml`. The framework merges the two files and one value silently wins.
 *
 * Compared within the module holding the file, as the tool window loads it: two applications each
 * owning an `en.json` are no duplicate. Keys are spelled as [TranslationFileKeys] joins them: the
 * report goes on JSON and YAML files, which [TranslationPsi.allEntries] reads.
 */
class DuplicateKeyAcrossFilesInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nDuplicateKeyAcrossFiles"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        val source = TranslationFileScope.sourceOf(holder.file) ?: return PsiElementVisitor.EMPTY_VISITOR

        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element !is PsiFile) return
                val duplicates = duplicatesOf(element, source)
                if (duplicates.isEmpty()) return
                for (entry in TranslationPsi.allEntries(element)) {
                    if (entry.text == null) continue
                    val others = duplicates[TranslationFileKeys.keyOf(entry.keyElement)] ?: continue
                    val fixes = if (isRemovable(entry.property)) arrayOf(RemoveKeyQuickFix("inspection.duplicate.key.files.fix")) else emptyArray<RemoveKeyQuickFix>()
                    holder.registerProblem(entry.keyElement, messageOf(source.displayPath, others), *fixes)
                }
            }
        }
    }

    /** Names the other files, and the one whose value the tool window shows ([TranslationDataLoader.valueShownOf]). */
    private fun messageOf(ownPath: String, others: List<String>): String {
        val shown = TranslationDataLoader.valueShownOf(others + ownPath)
        val key = if (shown == ownPath) "inspection.duplicate.key.files.message.shown.here" else "inspection.duplicate.key.files.message"
        return PluginBundle.message(key, others.joinToString(", "), shown.orEmpty())
    }

    /** The keys of [file] — read as [source] — another file of its locale and namespace holds, with those files' paths. */
    private fun duplicatesOf(file: PsiFile, source: LocalizationSource): Map<String, List<String>> {
        val project = file.project
        val config = Settings.getInstance(project).config()
        val defaultNamespace = config.defaultNamespaces().first()
        val module = ModuleSources.owner(config.modules, TranslationDataLoader.projectPathOf(source))
        val locale = source.localeLabel()
        val namespace = TranslationDataLoader.extractNamespace(source, defaultNamespace)

        // Only the files of the same locale and namespace are read: usually none.
        val siblings = TranslationDataLoader.findSources(project, module).filter {
            it !== source && it.localeLabel() == locale && TranslationDataLoader.extractNamespace(it, defaultNamespace) == namespace
        }
        if (siblings.isEmpty()) return emptyMap()

        val own = FileKeys(source.displayPath, locale, namespace, TranslationFileKeys.flattenTranslations(file).keys)
        val others = siblings.mapNotNull { sibling ->
            val siblingFile = sibling.tree?.value()?.containingFile ?: return@mapNotNull null
            if (siblingFile == file) return@mapNotNull null
            FileKeys(sibling.displayPath, locale, namespace, TranslationFileKeys.flattenTranslations(siblingFile).keys)
        }
        return DuplicateKeyCheck.of(own, others)
    }
}
