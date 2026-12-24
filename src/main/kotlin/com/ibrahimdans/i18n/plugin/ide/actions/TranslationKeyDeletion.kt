package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.FormatWrites
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.TranslationSource
import com.ibrahimdans.i18n.plugin.ide.references.code.I18nReference
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.OrphanKeyDeleter
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationFileRouting
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewSpot
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertiesAndSeparators
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement

/**
 * Finds a key's properties in the translation files and deletes keys with their reviews: shared by
 * *Clean Up Keys with No Reference* and the AI agents' tools, none of which needs the action itself.
 */
object TranslationKeyDeletion : CompositeKeyResolver<PsiElement> {

    /**
     * Resolves [key] in the sources that may hold it ([TranslationFileRouting.filesOf]) and returns
     * the property elements (JsonProperty / YAMLKeyValue) holding its value, one per locale where
     * the key exists. A locale that only inherits the key (a YAML merge) has no property of its own.
     *
     * A key spelled without a namespace used to be resolved in every file of every locale: with
     * `common` as the default namespace, deleting its `menu.home` also deleted `auth`'s `menu.home`
     * — another key, shown on its own row as `auth:menu.home`.
     *
     * Takes the already-loaded [sources]: resolving them per key turned the scan
     * into O(keys × translation files) full PSI rebuilds.
     */
    internal fun leafProperties(sources: List<LocalizationSource>, key: String, config: Config = Config()): List<PsiElement> {
        val fullKey = KeysSynchronizer().buildFullKey(key, config)
        return TranslationFileRouting.filesOf(key, sources, config)
            .mapNotNull { source ->
                val ref = resolveCompositeKey(fullKey.compositeKey, source) ?: return@mapNotNull null
                val element = ref.element
                if (ref.unresolved.isNotEmpty() || element == null || element.isInherited()) return@mapNotNull null
                val value = element.value()
                TranslationPsi.propertyOf(value)
            }
    }

    /**
     * The values of [fullKey] in [sources]; a locale holding a group of keys there has keys of its own, left
     * alone, and one that inherits the key has it written under another key, which others may read.
     */
    internal fun valuesOf(fullKey: FullKey, sources: List<LocalizationSource>): List<PsiElement> =
        nodesOf(fullKey, sources).filterNot { it.isTree() || it.isInherited() }.map { it.value() }

    /** The files of [sources] that only inherit one of [keys], as the table spells them. */
    internal fun inheritingFilesOf(sources: List<LocalizationSource>, keys: Collection<String>, config: Config): List<String> =
        keys.flatMap { inheritingFilesOf(KeysSynchronizer().buildFullKey(it, config), TranslationFileRouting.filesOf(it, sources, config)) }.distinct()

    /** The files of [sources] that only inherit [fullKey] (a YAML merge, or below an alias). */
    internal fun inheritingFilesOf(fullKey: FullKey, sources: List<LocalizationSource>): List<String> =
        TranslationPsi.fileNames(nodesOf(fullKey, sources).filter { it.isInherited() }.map { it.value() })

    /**
     * Those of [keys] a file of [sources] writes once for several keys: under a YAML anchor another key refers to,
     * or read through one. Deleting such a key would take a text from the others, which the code may use.
     */
    internal fun sharedAmong(keys: Collection<String>, sources: List<LocalizationSource>, config: Config): Set<String> {
        val sharing = sources.filter { source -> source.tree?.value()?.containingFile?.let(TranslationPsi::sharesValues) == true }
        if (sharing.isEmpty()) return emptySet()
        return keys.filterTo(mutableSetOf()) { key ->
            nodesOf(KeysSynchronizer().buildFullKey(key, config), TranslationFileRouting.filesOf(key, sharing, config)).any { node ->
                node.isInherited() || TranslationPsi.propertyOf(node.value())?.let(TranslationPsi::isShared) == true
            }
        }
    }

    private fun nodesOf(fullKey: FullKey, sources: List<LocalizationSource>): List<Tree<PsiElement>> =
        sources.mapNotNull { source ->
            resolveCompositeKey(fullKey.compositeKey, source)?.takeIf { it.unresolved.isEmpty() }?.element
        }

    /**
     * The values of [key] in [sources], those of a file only inheriting it left out, a group of keys in one of
     * them included, for a move to refuse it; none in a format no key is deleted from.
     */
    internal fun movableValuesOf(sources: List<LocalizationSource>, key: String, config: Config): List<PsiElement> =
        nodesOf(KeysSynchronizer().buildFullKey(key, config), TranslationFileRouting.filesOf(key, sources, config))
            .filterNot { it.isInherited() }
            .mapNotNull { node ->
                val value = node.value()
                TranslationPsi.propertyOf(value)?.let { TranslationPsi.entryOf(it)?.literal ?: TranslationPsi.valueOf(it) }
                    ?: value.takeIf { TranslationPsi.deletableOf(it) != null || TranslationPsi.isProperties(it) }
            }

    /** Every source the plugin resolves a key in is read through a Localization. */
    @Suppress("UNCHECKED_CAST")
    private fun localized(source: TranslationSource<PsiElement, *>): LocalizationSource = source as LocalizationSource

    /** The files of the translations [reference] finds whose format declares [can] false, as a message names them. */
    internal fun filesWithout(reference: I18nReference, can: (FormatWrites) -> Boolean): List<String> =
        reference.references.map { it.reference }.filter { it.unresolved.isEmpty() }
            .map { localized(it.localizationSource) }
            .filterNot { can(it.localization.writes()) }
            .map { it.displayPath }.distinct().sorted()

    /** [valuesOf] for [key] as the table spells it, in those of [sources] that may hold it: what deleting it deletes. */
    internal fun valuesOf(sources: List<LocalizationSource>, key: String, config: Config): List<PsiElement> =
        valuesOf(KeysSynchronizer().buildFullKey(key, config), TranslationFileRouting.filesOf(key, sources, config))

    /**
     * Those of the keys of [values], each with its values, that deleting them all would break a file for: another
     * key refers to a YAML anchor they hold ([TranslationPsi.anchoring]). Each comes with those files. A key is
     * left whole, so the aliases it holds stay too, and may keep one more.
     */
    internal fun <K> anchoredAmong(values: Map<K, List<PsiElement>>): Map<K, List<String>> {
        val anchored = linkedMapOf<K, List<String>>()
        while (true) {
            val properties = (values - anchored.keys).mapValues { (_, found) -> found.mapNotNull { TranslationPsi.deletableOf(it) } }
            val anchoring = TranslationPsi.anchoring(properties.values.flatten())
            if (anchoring.isEmpty()) return anchored
            properties.forEach { (key, held) ->
                held.filter { it in anchoring }.takeIf { it.isNotEmpty() }?.let { anchored[key] = TranslationPsi.fileNames(it) }
            }
        }
    }

    /** Says that [keys] cannot leave [files], where other keys refer to their anchor. */
    internal fun anchoredMessage(keys: Collection<String>, files: Collection<String>): String =
        PluginBundle.message("action.key.anchored", keys.joinToString(), files.distinct().sorted().joinToString())

    /** The files of [fallbacks] ([TranslationPsi.fallbacksLeft]), each with its keys, [shown] of them at most. */
    internal fun fallbackLines(fallbacks: Map<String, List<String>>, shown: Int = Int.MAX_VALUE): List<String> =
        fallbacks.map { (file, keys) -> "$file: ${keys.take(shown).joinToString()}" + if (keys.size > shown) ", …" else "" }

    /** Says that the keys of [fallbacks] are still in the default file of their resource bundle. */
    internal fun fallbackMessage(fallbacks: Map<String, List<String>>): String =
        PluginBundle.message("action.key.fallback.left", fallbackLines(fallbacks, OrphanKeyDeleter.CONFIRMATION_PREVIEW).joinToString("\n") { "  $it" })

    /**
     * What a deletion did: the locale [entries] deleted and the keys they were of, [deleted], and the keys left whole, each with the files that prevent it:
     * [left], no key can be deleted from them; [anchored], other keys refer to its anchor ([anchoredAmong]).
     * [fallbacks]: the deleted keys still in the default file of their resource bundle ([TranslationPsi.fallbacksLeft]).
     */
    internal class Deletion(
        val entries: Int,
        val deleted: Set<String>,
        val left: Map<String, List<String>>,
        val anchored: Map<String, List<String>>,
        val fallbacks: Map<String, List<String>>,
    )

    /** [delete], for a caller that needs the number of deleted locale entries only. */
    internal fun deleteKeys(project: Project, keys: List<String>, module: ModuleConfig? = null): Int = delete(project, keys, module).entries

    /**
     * Deletes every locale's property for each of [keys], in one
     * WriteCommandAction — a single undo restores the whole cleanup, the
     * reviews of the deleted keys included ([ReviewMigration]).
     * Pure of any UI (testable). A key one of whose files has a format without deletion, or would be broken
     * by it, is left in all of them.
     *
     * Runs on the EDT, where its callers are: the preview's confirmation, the AI agents' tool, tests.
     */
    internal fun delete(project: Project, keys: List<String>, module: ModuleConfig? = null): Deletion {
        var left = emptyMap<String, List<String>>()
        var anchored = emptyMap<String, List<String>>()
        var fallbacks = emptyMap<String, List<String>>()
        var deleted = emptySet<String>()
        val (properties, reviews) = ReadAction.compute<Pair<List<PsiElement>, List<ReviewSpot>>, RuntimeException> {
            // One source load for the whole batch, not one per key; [module]'s files only.
            val sources = ModuleSources.sourcesOf(project, module)
            val config = Settings.getInstance(project).config()
            val values = keys.associateWith { valuesOf(sources, it, config) }
            left = values.mapValues { OrphanKeyDeleter.undeletableFilesOf(it.value) }.filterValues { it.isNotEmpty() }
            anchored = anchoredAmong(values - left.keys)
            val deletable = (values - left.keys - anchored.keys)
                .mapValues { (_, found) -> found.mapNotNull { TranslationPsi.deletableOf(it) } }.filterValues { it.isNotEmpty() }
            deleted = deletable.keys
            val found = deletable.values.flatten()
            fallbacks = TranslationPsi.fallbacksLeft(found)
            found to ReviewMigration.spotsOf(found)
        }
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("action.cleanup.command"))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                deletePropertiesAndSeparators(properties)
                ReviewMigration.remove(project, reviews)
            }
        return Deletion(properties.size, deleted, left, anchored, fallbacks)
    }
}
