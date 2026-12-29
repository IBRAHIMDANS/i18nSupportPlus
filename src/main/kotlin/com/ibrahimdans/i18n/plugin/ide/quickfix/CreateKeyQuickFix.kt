package com.ibrahimdans.i18n.plugin.ide.quickfix

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.dialog.BatchPlaceholderDialog
import com.ibrahimdans.i18n.plugin.ide.dialog.PlaceholderStrategy
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.util.concurrency.AppExecutorUtil

/** A key to create, with the value written when the user leaves the value field empty. */
internal data class NewKey(val fullKey: FullKey, val fallback: String)

/**
 * Quick fix for missing key creation, of one key or of a batch.
 *
 * Everything is asked first — the value of each key, the file(s) that receive them, the placeholder
 * the other locales get ([BatchPlaceholderDialog]) — then written in one command, so that cancelling
 * leaves the project as it was and one Ctrl+Z undoes the files and the code together.
 *
 * [onWritten] receives the keys the code can point at, inside that command.
 */
class CreateKeyQuickFix internal constructor(
    private val keys: List<NewKey>,
    private val selector: SourcesSelector,
    private val commandCaption: String,
    private val onWritten: (Set<FullKey>) -> Unit): QuickFix() {

    /** Under a fixed i18next `context`, creates the variant the call reads: see [FullKey.keyToCreate]. */
    constructor(
        key: FullKey,
        selector: SourcesSelector,
        commandCaption: String,
        defaultTranslationValue: String? = null,
        onComplete: () -> Unit = {}
    ) : this(
        listOf(key.keyToCreate().let { NewKey(it, defaultTranslationValue ?: it.source) }),
        selector,
        commandCaption,
        { written -> if (written.isNotEmpty()) onComplete() }
    )

    /** [key] with its [value], for the files [selected], and [placeholder] for the [remaining] ones. */
    private class Write(
        val key: FullKey,
        val value: String,
        val selected: List<LocalizationSource>,
        val remaining: List<LocalizationSource>,
        val placeholder: String
    )

    override fun getText(): String = commandCaption

    override fun invoke(project: Project, editor: Editor) {
        // Dialog must be shown outside the write action lock (invokeLater ensures this)
        ApplicationManager.getApplication().invokeLater {
            val values = keys.associate { it.fullKey to (askValue(project, it) ?: return@invokeLater) }
            // findSources reaches FileTypeIndex, which the platform forbids on the EDT as a slow
            // operation: the read access it takes is fine, the thread is not. The lookup runs in
            // the background, and only the popup, dialog and writes come back to the EDT.
            ReadAction.nonBlocking<Map<FullKey, List<LocalizationSource>>> {
                // In a monorepo, the key goes to the module of the file it is written in.
                val service = project.service<LocalizationSourceService>()
                val caller = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
                values.keys.associateWith { key ->
                    if (caller != null) service.findSources(key.allNamespaces(), caller)
                    else service.findSources(key.allNamespaces(), project)
                }
            }
                .inSmartMode(project)
                .expireWith(project)
                .expireWhen { editor.isDisposed }
                .finishOnUiThread(ModalityState.defaultModalityState()) { found ->
                    // The keys of the same files are asked about, and written, together.
                    val groups = found.entries.filter { it.value.isNotEmpty() }
                        .groupBy({ (_, sources) -> sources.map { it.displayPath } }, { it })
                        .values.map { group -> group.map { it.key } to group.first().value }
                    chooseFiles(project, editor, groups, values, emptyList())
                }
                .submit(AppExecutorUtil.getAppExecutorService())
        }
    }

    /** The value typed for [key], its fallback when left empty; null when cancelled. */
    private fun askValue(project: Project, key: NewKey): String? =
        Messages.showInputDialog(
            project,
            String.format(PluginBundle.getMessage("quickfix.create.key.value.hint"), key.fullKey.source),
            PluginBundle.getMessage("quickfix.create.key.value.title"),
            Messages.getQuestionIcon()
        )?.ifEmpty { key.fallback }

    /**
     * Asks where the keys of each of [groups] go when they have several files, one group after the
     * other, then writes them all. Runs on the EDT.
     */
    private fun chooseFiles(
        project: Project,
        editor: Editor,
        groups: List<Pair<List<FullKey>, List<LocalizationSource>>>,
        values: Map<FullKey, String>,
        writes: List<Write>
    ) {
        val (groupKeys, sources) = groups.firstOrNull() ?: return write(project, editor, writes)
        val onSelect = { selected: List<LocalizationSource> ->
            val remaining = remainingSources(sources, selected)
            val strategy = if (remaining.isEmpty()) null else askPlaceholder(project, groupKeys, values, remaining)
            val added = groupKeys.map { key ->
                val value = values.getValue(key)
                val placeholder = when (strategy) {
                    PlaceholderStrategy.KEY_NAME -> key.source
                    PlaceholderStrategy.COPY_FROM_DEFAULT -> value
                    PlaceholderStrategy.EMPTY_STRING, null -> ""
                }
                // Cancelled: the remaining locales are left untouched.
                Write(key, value, selected, if (strategy == null) emptyList() else remaining, placeholder)
            }
            chooseFiles(project, editor, groups.drop(1), values, writes + added)
        }
        if (sources.size == 1) onSelect(sources) else selector.select(sources, onSelect, editor)
    }

    /** What the [remaining] locales receive for [keys]; null when cancelled. */
    private fun askPlaceholder(
        project: Project, keys: List<FullKey>, values: Map<FullKey, String>, remaining: List<LocalizationSource>
    ): PlaceholderStrategy? {
        val names = StringUtil.shortenTextWithEllipsis(keys.joinToString { it.source }, MAX_NAMES, 0)
        val dialog = BatchPlaceholderDialog(project, names, keys.joinToString { values.getValue(it) }, remaining.map { it.displayPath })
        return if (dialog.showAndGet()) dialog.selectedStrategy() else null
    }

    /**
     * Writes [writes], then runs [onWritten] once — all in one command.
     *
     * [onWritten] replaces the extracted text in the editor, at the range it had before the
     * extraction. It used to run after each file: extracting to 26 files replaced that range
     * 26 times, each time over the call the previous one had inserted, and left
     * `{i18n.t('key')}y')}y')}…` in the code.
     */
    private fun write(project: Project, editor: Editor, writes: List<Write>) {
        val written = linkedSetOf<FullKey>()
        val refused = mutableListOf<Pair<String, WriteResult>>()
        // What the files did of a key written in one of them at least: the code points at it, and a file may lack it.
        val partly = mutableListOf<Pair<String, WriteResult>>()
        WriteCommandAction.writeCommandAction(project)
            .withName(commandCaption)
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                writes.forEach { write ->
                    val results = write.selected.map { placeOf(write, it) to writeKey(it, write.key, write.value) }
                    if (results.all { it.second.refused }) {
                        results.mapTo(refused) { write.key.source to it.second }
                        return@forEach
                    }
                    written += write.key
                    partly += results
                    write.remaining.mapTo(partly) { placeOf(write, it) to writeKey(it, write.key, write.placeholder) }
                }
                onWritten(written)
            }
        PluginNotifications.notifyRefused(project, partly)
        if (refused.isNotEmpty()) {
            HintManager.getInstance().showErrorHint(
                editor, PluginBundle.message("write.refused.message", WriteResult.describe(refused).joinToString(" "))
            )
        }
    }

    /** The key of [write] in [source], as a message names it. */
    private fun placeOf(write: Write, source: LocalizationSource): String = "${write.key.source} (${source.displayPath})"

    companion object : CompositeKeyResolver<PsiElement> {

        private const val MAX_NAMES = 60

        /**
         * Writes [fullKey] = [value] into [source], never over an existing value: [WriteResult.KEPT] then, and
         * the code can point at the key.
         *
         * The key is resolved here, inside the caller's write action: resolution walks the file's
         * PSI, and the tree cannot change between the lookup and the write.
         */
        internal fun writeKey(source: LocalizationSource, fullKey: FullKey, value: String): WriteResult {
            val reference = resolveCompositeKey(fullKey.compositeKey, source)
            val element = reference?.element ?: return WriteResult.UNSUPPORTED
            // Written whole in a `.properties` file, `user` stands next to `user.name`.
            val besideLevel = reference.unresolved.isEmpty() && element.isTree() && TranslationPsi.isProperties(element.value())
            if (reference.unresolved.isEmpty() && !besideLevel) return if (element.isTree()) WriteResult.CONFLICT else WriteResult.KEPT
            val generator = source.localization.contentGenerator()
            if (!generator.isSuitable(element.value())) return WriteResult.CONFLICT
            val file = element.value().containingFile
            val result = generator.generate(element.value(), fullKey, if (besideLevel) fullKey.compositeKey.takeLast(1) else element.pathToCreate(reference.unresolved), value)
            if (!result.written) return result
            // The next key of a batch must find this one: the first key of an empty YAML file only
            // becomes a mapping once parsed again. A block of a component is left to its host file.
            if (source.host == null) {
                val documents = PsiDocumentManager.getInstance(file.project)
                documents.getDocument(file)?.let {
                    documents.doPostponedOperationsAndUnblockDocument(it)
                    documents.commitDocument(it)
                }
            }
            return result
        }

        /**
         * The sources [selected] left out that hold the same namespaces: the other locales of the
         * files the key was written to.
         *
         * A key written without a namespace is looked up in every file of the project, so
         * `allSources` can span every namespace. Offering all the files left out wrote the key into
         * `account.json`, `auth.json`, `errors.json`… of every locale, where nothing reads it.
         */
        internal fun remainingSources(
            allSources: List<LocalizationSource>,
            selected: List<LocalizationSource>
        ): List<LocalizationSource> {
            val namespaces = selected.mapTo(mutableSetOf()) { TranslationDataLoader.extractNamespace(it) }
            return allSources.filter { it !in selected && TranslationDataLoader.extractNamespace(it) in namespaces }
        }
    }
}