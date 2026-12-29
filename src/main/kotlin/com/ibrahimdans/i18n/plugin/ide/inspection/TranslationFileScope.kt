package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.IdeWorkspace
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.ibrahimdans.i18n.plugin.utils.isLocaleNamedFile
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/**
 * What the translation inspections need to know about the file they visit.
 *
 * They used to run on every JSON and YAML file of the project: `package.json`, `tsconfig.json` or
 * an OpenAPI description got placeholder and ICU warnings. A file is now inspected only when the
 * plugin reads it as a translation source — the same scan the tool window and the editor use.
 */
internal object TranslationFileScope {

    /**
     * The namespace a technology states for [file] — a Symfony catalogue's domain, `messages` for
     * `messages.fr.yaml` — or null when the file's name gives it, as for most formats.
     */
    fun statedNamespaceOf(file: PsiFile): String? = sourceOf(file)?.namespace

    /** The source [file] is read as, or null when it is not a translation file. */
    fun sourceOf(file: PsiFile): LocalizationSource? {
        val virtualFile = file.originalFile.virtualFile ?: return null
        if (!mayHoldSource(file.project, virtualFile)) return null
        return file.project.service<LocalizationSourceService>().findAllSources(file.project)
            .firstOrNull { it.holds(virtualFile) }
    }

    /**
     * Whether [file] only holds translations although it is written in a language of code, told by its place: the
     * strings of Laravel's `lang/en/messages.php` are its keys and texts, never calls using a key.
     */
    fun isTranslationsInCode(file: PsiFile): Boolean {
        val virtualFile = file.originalFile.virtualFile ?: return false
        return Extensions.LOCALIZATION.extensionList.any { localization ->
            localization.types().any { it.languageFileType == virtualFile.fileType } &&
                localization.fileNamespace(virtualFile) != null && localization.elementsTree(file) != null
        }
    }

    /**
     * False when [virtualFile] cannot be among [LocalizationSourceService.findAllSources], told without
     * running it.
     *
     * The language-less inspections ask [sourceOf] of every file the IDE highlights — the `.tsx` being
     * typed in included — and each keystroke had dropped the scan's cache, so a component paid for a
     * rescan of every translation file it would never be. The scan reads two kinds of sources: files of
     * a [com.ibrahimdans.i18n.Localization] type, found through the file index by that type alone, and
     * those a technology declares (a TS catalog, an i18next configuration). A file of neither kind is
     * in neither list. The scan still answers for the others, so callers comparing sources by identity
     * keep getting its instances.
     */
    private fun mayHoldSource(project: Project, virtualFile: VirtualFile): Boolean {
        val fileType = virtualFile.fileType
        if (Extensions.LOCALIZATION.extensionList.any { localization -> localization.types().any { it.languageFileType == fileType } }) return true
        val workspace = IdeWorkspace(project)
        return Extensions.TECHNOLOGY.extensionList.any { technology ->
            technology.findSourcesByConfiguration(workspace).any { it.holds(virtualFile) }
        }
    }

    private fun LocalizationSource.holds(virtualFile: VirtualFile) = tree?.value()?.containingFile?.virtualFile == virtualFile

    /**
     * The source holding the same namespace as [source] in [locale], or null.
     *
     * Matched on the path with its locale taken out — `locales/{lang}/common.json`,
     * `locales/{lang}.json` — so the reference is found whatever the layout, and a file in another
     * module or folder is never compared against.
     */
    fun counterpartOf(file: PsiFile, source: LocalizationSource, locale: String): LocalizationSource? {
        val shape = shapeOf(source)
        return file.project.service<LocalizationSourceService>().findAllSources(file.project)
            .firstOrNull { it !== source && it.localeLabel() == locale && shapeOf(it) == shape }
    }

    /** The sources holding the same namespace as [source] in every other locale, matched as [counterpartOf] does. */
    fun counterpartsOf(file: PsiFile, source: LocalizationSource): List<LocalizationSource> {
        val shape = shapeOf(source)
        return file.project.service<LocalizationSourceService>().findAllSources(file.project)
            .filter { it !== source && it.localeLabel() != source.localeLabel() && shapeOf(it) == shape }
    }

    /**
     * The other files of [source]'s locale and namespace spelled another way: `locales/zh-CN.json` for
     * `locales/zh_CN.json`. They make one locale, so a key one of them holds is not missing from the other.
     */
    fun spellingVariantsOf(file: PsiFile, source: LocalizationSource): List<LocalizationSource> {
        val locale = source.localeLabel()
        val shape = shapeOf(source)
        return file.project.service<LocalizationSourceService>().findAllSources(file.project)
            .filter { it !== source && it.localeLabel() != locale && LocaleSpellings.same(it.localeLabel(), locale) && shapeOf(it) == shape }
    }

    /**
     * The locale label [source] is compared against: [ReferenceLocale] for the module holding it —
     * the innermost one when roots nest — matched among the locales of [source]'s namespace, so
     * `en` designates `en-US` files. The wanted locale as written when no file of it exists, which
     * [counterpartOf] then finds nothing for.
     */
    fun referenceLocaleFor(file: PsiFile, source: LocalizationSource): String {
        val config = Settings.getInstance(file.project).config()
        val module = ModuleSources.owner(config.modules, TranslationDataLoader.projectPathOf(source))
        val shape = shapeOf(source)
        val labels = file.project.service<LocalizationSourceService>().findAllSources(file.project)
            .filter { shapeOf(it) == shape }
            .map { it.localeLabel() }
            .distinct()
        return ReferenceLocale.of(module, config, labels) ?: ReferenceLocale.wanted(module, config)
    }

    /**
     * [source]'s path with its locale replaced by a placeholder.
     *
     * A source whose format declares both its locale and its namespace (`errors_fr.properties` beside
     * `messages_fr.properties`, a module template's `locales/{ns}/{lang}.json`) is shaped by its folder
     * and namespace: its file name spells the locale its own way, which the placeholder cannot replace.
     */
    private fun shapeOf(source: LocalizationSource): String {
        val locale = source.localeLabel()
        val segments = source.displayPath.split('/').toMutableList()
        val namespace = source.namespace
        if (source.locale != null && namespace != null) {
            val folder = segments.dropLast(1).map { if (it == locale) LOCALE_PLACEHOLDER else it }
            return (folder + "#$namespace").joinToString("/")
        }
        if (source.isLocaleNamedFile()) {
            segments[segments.lastIndex] = LOCALE_PLACEHOLDER + "." + segments.last().substringAfterLast('.')
        } else {
            val index = segments.dropLast(1).lastIndexOf(locale)
            if (index >= 0) segments[index] = LOCALE_PLACEHOLDER
        }
        return segments.joinToString("/")
    }

    private const val LOCALE_PLACEHOLDER = "{lang}"
}
