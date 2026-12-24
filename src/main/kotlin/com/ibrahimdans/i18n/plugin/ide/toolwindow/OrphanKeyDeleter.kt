package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.actions.TranslationKeyDeletion
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.deletePropertyAndSeparator
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.psi.PsiElement
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.concurrency.CancellablePromise

/** A key to delete, with the localization sources it was looked up in. */
internal typealias KeySources = Pair<FullKey, List<LocalizationSource>>

/**
 * Resolves and deletes a translation key from the matching localization sources.
 *
 * [moduleConfig] must be the module the rows were loaded with: the namespace-based
 * lookup alone is not enough, since two modules commonly own a file with the same
 * namespace. Without the scope, deleting an orphan key from one module's table also
 * removed it from the other module's file.
 *
 * The reviews of the deleted keys ([ReviewMigration]) go in the same command: one Ctrl+Z restores
 * the translations and their reviews. It serves the table's *Delete orphans*, the editor's
 * *Delete i18n Key* and the translation dialog's *Delete*.
 */
internal class OrphanKeyDeleter(
    private val project: Project,
    private val moduleConfig: ModuleConfig? = null,
) {

    /**
     * Looks the sources up in a non-blocking read action, then deletes the key on the EDT and
     * runs [onFinished] there. The lookup reaches `FileTypeIndex`, which the platform refuses
     * on the EDT ("Slow operations are prohibited on EDT") — the context-menu action used to
     * run it there. The returned promise completes once the deletion and [onFinished] have run.
     */
    fun delete(fullKey: FullKey, onFinished: () -> Unit = {}): CancellablePromise<List<KeySources>> =
        delete(listOf(fullKey), onFinished)

    /**
     * Deletes every key of [fullKeys] the same way, in a single command: one undo restores
     * them all. The promise yields each key with the sources it was looked up in. The files whose
     * format has no deletion are named once the others are done, as are the default files of a
     * resource bundle still holding one.
     */
    fun delete(fullKeys: List<FullKey>, onFinished: () -> Unit = {}): CancellablePromise<List<KeySources>> =
        ReadAction.nonBlocking<List<KeySources>> {
            fullKeys.map { fullKey -> fullKey to findSources(fullKey) }
        }
            .inSmartMode(project)
            .expireWith(project)
            .finishOnUiThread(ModalityState.defaultModalityState()) { sourcesByKey ->
                val told = if (sourcesByKey.any { it.second.isNotEmpty() }) deleteFromSources(sourcesByKey) else emptyList()
                onFinished()
                if (told.isNotEmpty()) {
                    Messages.showInfoMessage(project, told.joinToString("\n\n"), PluginBundle.message("action.delete.key.title"))
                }
            }
            .submit(AppExecutorUtil.getAppExecutorService())

    /** The files holding one of [fullKeys] in a format no key can be deleted from. Needs a read action. */
    fun undeletableFiles(fullKeys: List<FullKey>): List<String> =
        undeletableFilesOf(fullKeys.flatMap { TranslationKeyDeletion.valuesOf(it, findSources(it)) })

    /** The files only inheriting one of [fullKeys], written under another key there: nothing of it is deleted. Needs a read action. */
    fun inheritingFiles(fullKeys: List<FullKey>): List<String> =
        fullKeys.flatMap { TranslationKeyDeletion.inheritingFilesOf(it, findSources(it)) }.distinct()

    /** The files that deleting [fullKeys] together would break ([TranslationKeyDeletion.anchoredAmong]). Needs a read action. */
    fun anchoringFiles(fullKeys: List<FullKey>): List<String> =
        TranslationKeyDeletion.anchoredAmong(fullKeys.associateWith { TranslationKeyDeletion.valuesOf(it, findSources(it)) }).values.flatten().distinct()

    /** The files [fullKey] may be in: its namespace's, or the default namespaces' for a key naming none ([TranslationFileRouting]). */
    private fun findSources(fullKey: FullKey): List<LocalizationSource> {
        val sourceService = project.service<LocalizationSourceService>()
        val namespaces = fullKey.allNamespaces()
        val found = if (namespaces.isNotEmpty()) sourceService.findSources(namespaces, project)
            else TranslationFileRouting.filesOf(fullKey.source, sourceService.findAllSources(project), Settings.getInstance(project).config())
        return scopeToModule(found)
    }

    /**
     * Deletes the keys and returns what to tell of it: why some were left — their files' format, or a YAML anchor
     * another key refers to —, and the default files of a resource bundle still holding one.
     */
    private fun deleteFromSources(sourcesByKey: List<KeySources>): List<String> {
        // Collect first, then delete — both in one WriteCommandAction: a single undo restores
        // every key in every locale. Collecting inside it is what grants the PSI walk its read
        // access (the EDT no longer carries one) and keeps the lookup atomic with the deletion,
        // so a PSI change in between cannot make it delete the wrong property. The sources
        // themselves come from the background lookup, hence the validity check before deleting
        // (it also skips a key nested in another key deleted just before).
        // The deletion targets the whole property (not just its value, which used to leave a
        // dangling `"key":`) and removes the separating comma with it.
        val command = if (sourcesByKey.size > 1) "toolwindow.table.delete.orphans.command" else "toolwindow.table.delete.command"
        var told = emptyList<String>()
        // Global and without confirmation: launched from the tool window, where no editor holds
        // the files, and the review file it may rewrite has none either.
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message(command))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                val valuesByKey = sourcesByKey.associate { (fullKey, sources) -> fullKey to TranslationKeyDeletion.valuesOf(fullKey, sources) }
                val anchored = TranslationKeyDeletion.anchoredAmong(valuesByKey)
                val values = (valuesByKey - anchored.keys).values.flatten()
                val undeletable = undeletableFilesOf(values)
                val properties = values.mapNotNull { TranslationPsi.deletableOf(it) }
                val fallbacks = TranslationPsi.fallbacksLeft(properties)
                told = listOfNotNull(
                    undeletable.takeIf { it.isNotEmpty() }?.let { unsupportedMessage(it) },
                    anchored.takeIf { it.isNotEmpty() }
                        ?.let { TranslationKeyDeletion.anchoredMessage(it.keys.map(FullKey::source), it.values.flatten()) },
                    fallbacks.takeIf { it.isNotEmpty() }?.let { TranslationKeyDeletion.fallbackMessage(it) },
                )
                val reviews = ReviewMigration.spotsOf(properties)
                properties.forEach { if (it.isValid) deletePropertyAndSeparator(it) }
                ReviewMigration.remove(project, reviews)
            }
        return told
    }

    /** Keeps only the sources belonging to [moduleConfig], like TranslationDataLoader does for reads. */
    private fun scopeToModule(sources: List<LocalizationSource>): List<LocalizationSource> {
        val module = moduleConfig?.takeIf { it.rootDirectory.isNotBlank() } ?: return sources
        return sources.filter { ModuleSources.contains(module, TranslationDataLoader.projectPathOf(it)) }
    }

    companion object {
        /**
         * The keys the context menu deletes for a selection of rows, given as `key to usageCount`:
         * the orphan ones only, so a selection spanning used or unscanned keys never deletes them.
         */
        fun orphanKeys(rows: List<Pair<String, Int>>, viewModel: TableViewModel = TableViewModel()): List<String> =
            rows.filter { (_, usageCount) -> viewModel.usageStatus(usageCount) == UsageStatus.ORPHAN }
                .map { it.first }
                .distinct()

        /** The files of the [values] whose format has no deletion; a level of a `.properties` file is no such value, but a group. */
        fun undeletableFilesOf(values: List<PsiElement>): List<String> =
            TranslationPsi.fileNames(values.filter { TranslationPsi.deletableOf(it) == null && !TranslationPsi.isProperties(it) })

        /** Says that no key can be deleted from [files]. */
        fun unsupportedMessage(files: List<String>): String =
            PluginBundle.message("action.delete.key.unsupported", files.joinToString("\n") { "  $it" })

        /** How many keys the confirmation names before counting the rest. */
        const val CONFIRMATION_PREVIEW = 5

        /**
         * The question asked before deleting [keys] at once: how many, and which — the first
         * [CONFIRMATION_PREVIEW], the others counted. A single key is deleted without asking,
         * as it always was: the row it was picked from shows it.
         */
        fun confirmationMessage(keys: List<String>): String {
            val shown = keys.take(CONFIRMATION_PREVIEW).joinToString("\n") { "  $it" }
            val more = keys.size - CONFIRMATION_PREVIEW
            val list = if (more > 0) shown + "\n" + PluginBundle.message("toolwindow.table.delete.orphans.more", more) else shown
            return PluginBundle.message("toolwindow.table.delete.orphans.confirm", keys.size, list)
        }
    }
}
