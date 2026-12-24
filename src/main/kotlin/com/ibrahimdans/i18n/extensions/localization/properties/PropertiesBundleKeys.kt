package com.ibrahimdans.i18n.extensions.localization.properties

import com.ibrahimdans.i18n.plugin.format.PropertiesBundle
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.usageScope
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import java.util.concurrent.ConcurrentHashMap

/**
 * How the code uses the keys of the project's resource bundles. The code reads them through
 * `getString` / `getMessage`, `@PropertyKey` parameters or Thymeleaf's `#{key}`, which the plugin's
 * own text scan does not see: the platform does, as references to each key's property. So a key is
 * counted by a reference search on its properties, in every locale — the same call resolves to all of
 * them, and is counted once.
 *
 * Names no class of the Properties plugin outside a read of its files: callable whether it is installed or not.
 */
object PropertiesBundleKeys {

    /**
     * Each key of the project's resource bundles, spelled as the tool window spells it, with the number
     * of places in the code referring to it — zero for a key nothing reads. In a monorepo, only the code
     * of the module owning the bundle counts ([ModuleSources.usageScope]).
     *
     * One key per read action, given up to a write and started again: a search for each key of a large bundle
     * takes minutes, and typing waited for all of them.
     */
    fun usageCounts(project: Project): Map<String, Int> =
        CodeUsageIndexService.readStep { declared(project, only = null) }.mapValues { (_, declarations) ->
            ProgressManager.checkCanceled()
            CodeUsageIndexService.readStep { referring(project, declarations).size }
        }

    /** The places [usageCounts] counts for [key], for a list of them; needs no read action of the caller. */
    fun usagesOf(project: Project, key: String): Collection<PsiElement> =
        CodeUsageIndexService.readStep { referring(project, declared(project, only = key)[key].orEmpty()) }

    /** Where the [file] of a bundle writes [key], as it is spelled there. */
    private class Declaration(val file: VirtualFile, val key: String)

    /** The files declaring each key of the bundles, or [only] that key, by its spelling. */
    private fun declared(project: Project, only: String?): Map<String, List<Declaration>> {
        val defaultNamespaces = Settings.getInstance(project).config().defaultNamespaces()
        val declared = LinkedHashMap<String, MutableList<Declaration>>()
        for (source in project.service<LocalizationSourceService>().findAllSources(project)) {
            val file = source.tree?.value()?.containingFile ?: continue
            if (file.virtualFile?.extension != PropertiesBundle.EXTENSION || file !is PropertiesFile) continue
            // The prefix the tool window gives the source's keys (TranslationDataLoader.translationsOf).
            val namespace = TranslationDataLoader.extractNamespace(source, defaultNamespaces.first())
            val prefix = if (namespace in defaultNamespaces) "" else namespace + KeySpelling.NAMESPACE_SEPARATOR
            PropertiesElementTree.propertiesOf(file).mapNotNullTo(LinkedHashSet()) { it.unescapedKey }.forEach { key ->
                if (only == null || prefix + key == only) declared.getOrPut(prefix + key) { mutableListOf() } += Declaration(file.virtualFile, key)
            }
        }
        return declared
    }

    /** What refers to the properties of [declarations], read again from their files: a write may have come since. */
    private fun referring(project: Project, declarations: List<Declaration>): Set<PsiElement> {
        // A concurrent set: the search calls the processor from several threads at once.
        val found: MutableSet<PsiElement> = ConcurrentHashMap.newKeySet()
        for (declaration in declarations) {
            val file = declaration.file.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile) as? PropertiesFile ?: continue
            val scope = ModuleSources.usageScope(project, declaration.file)
            for (property in PropertiesElementTree.propertiesNamed(file, declaration.key)) {
                ReferencesSearch.search(property.psiElement, scope).forEach(Processor { found += it.element; true })
            }
        }
        return found
    }
}
