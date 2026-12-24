package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.Localization
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.format.PropertiesBundle
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler.MoveTarget
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleTemplateResolver
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.hostVirtualFile
import com.ibrahimdans.i18n.plugin.utils.of
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager

/** Where a key moved to another namespace is written: the file of that namespace in the same locale, found or named, then created. */
internal object MoveTargets : CompositeKeyResolver<PsiElement> {

    /**
     * The source the moved value goes to: [targetNs] in the locale of [sourceFile], which is
     *  1. the file the module's path template designates for that locale and namespace
     *     (`locales/{ns}/{lang}.json` puts `profile` in `locales/profile/fr.json`), created when missing;
     *  2. else a source of that namespace and locale the project already has — beside the source file
     *     first, for a format naming its files its own way (`errors_fr.properties`), else wherever it lives;
     *  3. else `<targetNs>.<ext>` beside the source file, created when missing — a resource bundle keeping its
     *     locale, `errors_fr.properties`: `errors.properties` is another language's.
     *
     * None for a namespace the place of a file makes, a Laravel package's (`courier::messages`): no file beside
     * the source holds it, nor does one beside a package's file hold the application's.
     *
     * The sibling file used to be the only answer: in a folder-per-namespace module the key landed in
     * `locales/common/profile.json`, a file no template designates and nothing reads.
     *
     * Read-only: a file to create is only named here, [sourceOf] creates it in the write action.
     */
    fun targetSourceFor(project: Project, sourceFile: PsiFile, targetNs: String, config: Config): MoveTarget? {
        val virtualFile = sourceFile.virtualFile ?: return null
        val extension = virtualFile.extension ?: return null
        val source = TranslationFileScope.sourceOf(sourceFile)
        val localization = source?.localization ?: localizationOf(extension) ?: return null

        if (source != null) {
            templateTargetOf(project, virtualFile, source, targetNs, config, localization)?.let { return it }
            val locale = TranslationDataLoader.extractLocale(source)
            val existing = project.service<LocalizationSourceService>().findSources(listOf(targetNs), sourceFile)
                .filter { TranslationDataLoader.isOfLocale(it, locale) }
            (existing.firstOrNull { fileOf(it)?.parent == virtualFile.parent } ?: existing.firstOrNull())
                ?.let { return MoveTarget.Existing(it) }
        }

        val directory = virtualFile.parent ?: return null
        if (extension == PHP_EXTENSION) {
            val own = localization.fileNamespace(virtualFile) ?: return null
            if (PACKAGE_SEPARATOR in own || PACKAGE_SEPARATOR in targetNs) return null
        }
        val stem = virtualFile.nameWithoutExtension
        val suffix = if (extension == PropertiesBundle.EXTENSION) stem.removePrefix(PropertiesBundle.nameOf(stem).base) else ""
        return MoveTarget.File(directory, "", "$targetNs$suffix.$extension", localization)
    }

    /**
     * Whether [key] can be written in [target]: over a text, or as a new key of an existing group. It cannot
     * when a segment of its path is a text there, or when the key itself is a group. Read-only, like [targetSourceFor].
     */
    fun accepts(project: Project, target: MoveTarget, key: List<Literal>): Boolean {
        // A file created empty takes any key.
        if (target is MoveTarget.File && existingFile(target) == null) return emptyContentOf(target.name, target.localization) != null
        val source = existingSource(project, target) ?: return false
        val found = resolveCompositeKey(key, source) ?: return false
        val value = found.element?.value() ?: return false
        return if (found.unresolved.isEmpty()) TranslationPsi.isText(value) else source.localization.contentGenerator().isSuitable(value)
    }

    /** The value [target] holds at [key], a group of keys too, or null. Read-only. */
    fun valueIn(project: Project, target: MoveTarget, key: List<Literal>): PsiElement? =
        existingSource(project, target)?.let { resolveCompositeKey(key, it) }?.takeIf { it.unresolved.isEmpty() }?.element?.value()

    /** The file of [target] when there is one already: what a move writes over. */
    fun existingFile(target: MoveTarget): VirtualFile? = when (target) {
        is MoveTarget.Existing -> target.source.tree?.value()?.hostVirtualFile()
        is MoveTarget.File -> target.anchor.findFileByRelativePath(pathOf(target))
    }

    private fun existingSource(project: Project, target: MoveTarget): LocalizationSource? = when (target) {
        is MoveTarget.Existing -> target.source
        is MoveTarget.File -> existingFile(target)?.let { PsiManager.getInstance(project).findFile(it) }
            ?.let { sourceFrom(it, target.name, "", target.localization) }
    }

    /** The file of [target] as a message names it, `fr/profile.json`. */
    fun fileName(target: MoveTarget): String = when (target) {
        is MoveTarget.Existing -> TranslationPsi.fileNames(listOfNotNull(target.source.tree?.value())).firstOrNull() ?: target.source.displayPath
        is MoveTarget.File -> "${target.anchor.name}/${pathOf(target)}"
    }

    private fun pathOf(target: MoveTarget.File): String = if (target.folder.isEmpty()) target.name else "${target.folder}/${target.name}"

    /** The source [target] names, its file — and folder — created when missing. Inside the write action. */
    fun sourceOf(project: Project, target: MoveTarget): LocalizationSource? = when (target) {
        is MoveTarget.Existing -> target.source
        is MoveTarget.File -> {
            val directory = if (target.folder.isEmpty()) target.anchor
                else runCatching { VfsUtil.createDirectoryIfMissing(target.anchor, target.folder) }.getOrNull()
            directory?.let { PsiManager.getInstance(project).findDirectory(it) }
                ?.let { sourceIn(project, it, target.name, target.localization) }
        }
    }

    /**
     * The file the module template matching [virtualFile] designates for [targetNs] in the locale
     * of [source], or null when no template designates one — no module template matches the file,
     * or the template names no namespace (`{lang}.json`: one file per locale, nothing to move to).
     *
     * Anchored on the source file rather than on the project directory: the file matched the
     * template, so its path ends with the template resolved for its own locale and namespace, and
     * what precedes that is where the target resolves too — in a test fixture as in a project.
     */
    private fun templateTargetOf(
        project: Project,
        virtualFile: VirtualFile,
        source: LocalizationSource,
        targetNs: String,
        config: Config,
        localization: Localization<PsiElement>,
    ): MoveTarget.File? {
        val locale = source.locale ?: return null
        val ownNamespace = source.namespace ?: return null
        val path = ModuleSources.FilePath.of(virtualFile, project.basePath ?: "")
        val module = ModuleSources.active(config.modules).firstOrNull { ModuleSources.match(listOf(it), path) != null } ?: return null
        val template = ModuleTemplateResolver.combine(module)
        val extension = virtualFile.extension ?: return null

        fun resolved(namespace: String): String {
            val resolved = ModuleTemplateResolver.resolve(template, locale, namespace).trim('/')
            // A template naming no extension (`{lang}/{ns}`) designates a file of the source's format.
            return if (resolved.substringAfterLast('/').contains('.')) resolved else "$resolved.$extension"
        }

        val own = resolved(ownNamespace)
        if (!virtualFile.path.endsWith("/$own")) return null
        var anchor: VirtualFile = virtualFile
        repeat(own.count { it == '/' } + 1) { anchor = anchor.parent ?: return null }

        val target = resolved(targetNs)
        return MoveTarget.File(anchor, target.substringBeforeLast('/', ""), target.substringAfterLast('/'), localization)
    }

    /** The source read from [name] in [directory], the file created empty when missing. */
    private fun sourceIn(project: Project, directory: PsiDirectory, name: String, localization: Localization<PsiElement>): LocalizationSource? {
        val file = directory.findFile(name) ?: directory.add(emptyFile(project, name, localization)) as PsiFile
        return sourceFrom(file, name, directory.name, localization)
    }

    /** A file [name] holding no key, in memory. */
    private fun emptyFile(project: Project, name: String, localization: Localization<PsiElement>): PsiFile =
        PsiFileFactory.getInstance(project)
            .createFileFromText(name, localization.contentGenerator().getLanguage(), emptyContentOf(name, localization).orEmpty())

    private fun sourceFrom(file: PsiFile, name: String, parent: String, localization: Localization<PsiElement>): LocalizationSource? {
        val tree = localization.elementsTree(file) ?: return null
        return LocalizationSource(tree, name, parent, file.virtualFile?.path ?: name, localization)
    }

    private fun fileOf(source: LocalizationSource): VirtualFile? =
        (source.tree?.value() ?: source.host)?.containingFile?.virtualFile

    private fun localizationOf(extension: String): Localization<PsiElement>? =
        Extensions.LOCALIZATION.extensionList.find { loc -> loc.types().any { it.extensions().contains(extension) } }

    /** What a new file [name] holds before its first key, or null when none is created: an ARB catalogue holds more, its `@@locale`. */
    private fun emptyContentOf(name: String, localization: Localization<PsiElement>): String? =
        localization.writes().emptyFile.takeUnless { name.endsWith(".arb") }

    private const val PHP_EXTENSION = "php"

    /** Laravel's, between a package and its file. */
    private const val PACKAGE_SEPARATOR = "::"
}
