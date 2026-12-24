package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.Localization
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.TranslationSource
import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.references.code.I18nReference
import com.ibrahimdans.i18n.plugin.ide.references.code.keyReference
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.OrphanKeyDeleter
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.ContextKey
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertyAndSeparator
import com.ibrahimdans.i18n.plugin.utils.hostVirtualFile
import com.ibrahimdans.i18n.plugin.utils.of
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.json.psi.JsonLiteral
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Moves an i18n key from its current namespace to another namespace.
 *
 * For a key like `t('common:user.name')` — or `t('user.name')` with `useTranslation('common')` —
 * the action:
 *  1. Resolves the key's value leaves in every locale file of the source namespace
 *  2. Shows a combo to pick the target namespace (e.g. "profile"), and stops there, nothing written,
 *     when a locale's file cannot give the key up or take it ([sourceRefusal], [targetRefusal])
 *  3. Copies each value to the target namespace's file of the same locale, creating it if missing
 *     (see [MoveTargets.targetSourceFor] for where that file is)
 *  4. Deletes the entry from the source files
 *  5. Rewrites all code references with an explicit target namespace in front of the key
 *
 * The whole operation runs under a single WriteCommandAction (one undo step), the reviews of the
 * moved key included: they follow it to the target namespace ([ReviewMigration]), approval kept.
 * Where each value goes is decided before, under a read action ([planTargets]): finding the target
 * reads the source index, which a write action would hold the EDT for on a large project.
 *
 * The source namespace is the one of the *resolved* translation sources (not the literal text), so
 * keys whose namespace comes from a `useTranslation('ns')` hook are handled correctly. It is read
 * as the tool window reads it ([TranslationDataLoader.extractNamespace]): the namespace a module
 * template or a format states for the file (`locales/{ns}/{lang}.json`, `errors_fr.properties`),
 * the file name otherwise. The file stem alone offered `messages_fr` as a namespace to move from.
 *
 * Keys are spelled with the configured separators, both when a reference is told apart from an
 * unrelated literal and when it is rewritten: with `keySeparator = "/"` the references were
 * compared against a `.`-joined path and matched nothing, and the moved key was written with `:`
 * and `.`, which the parser would not read back.
 */
class MoveI18nKeyHandler : AnAction(), CompositeKeyResolver<PsiElement> {

    /**
     * The i18n key resolved at the caret, collected under a read action before any UI/write.
     *
     * @param leavesByNamespace the resolved value PSI nodes grouped by source namespace; more than one
     *        entry means the same key resolves in several namespaces (e.g. a `useTranslation(['a','b'])`
     *        hook where both files define the key) and the user must pick which one to move.
     */
    data class ResolvedKey(
        val sourceCodeElement: PsiElement,
        val compositeKey: List<Literal>,
        val leavesByNamespace: Map<String, List<PsiElement>>,
    )

    /** One text replacement in a code file, read before the PSI changes and applied after. */
    private data class Rewrite(val document: Document, val range: TextRange, val text: String)

    /**
     * Where a moved value goes, decided under a read action before the write ([MoveTargets.targetSourceFor]):
     * the write action only creates the file when missing and writes into it.
     */
    internal sealed interface MoveTarget {
        /** A source of the target namespace and locale the project already has. */
        class Existing(val source: LocalizationSource) : MoveTarget

        /** The file [name] in [folder] under [anchor], created — folder included — when missing. */
        class File(
            val anchor: VirtualFile,
            val folder: String,
            val name: String,
            val localization: Localization<PsiElement>,
        ) : MoveTarget
    }

    /**
     * BGT: [update] reads `PSI_FILE` and resolves the references under the caret, which the
     * platform refuses on the EDT ("'psi.File' is requested on EDT") — and it runs every time the
     * editor context menu opens. On BGT the update gets read access; nothing in it needs Swing.
     * [actionPerformed] still runs on the EDT, the flag only concerns [update].
     */
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)
        val reference = if (editor != null && psiFile != null) findI18nReference(editor, psiFile) else null
        val left = reference?.let { found -> TranslationKeyDeletion.filesWithout(found) { it.deletion } }.orEmpty()
        e.presentation.isVisible = reference != null
        e.presentation.isEnabled = reference != null && left.isEmpty()
        e.presentation.description = if (left.isEmpty()) templatePresentation.description
            else PluginBundle.message("action.key.format.unsupported", left.joinToString())
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return

        val resolved = ReadAction.compute<ResolvedKey?, RuntimeException> { resolveKey(editor, psiFile) }
        if (resolved == null) {
            Messages.showErrorDialog(
                project,
                PluginBundle.message("action.move.error.unresolved"),
                PluginBundle.message("action.move.title")
            )
            return
        }
        move(project, resolved)
    }

    /**
     * Moves [resolved] once the user chose where to, from the caret or from a row of the table; [onMoved] runs
     * on the EDT after it. [chooseTarget] asks for the namespace: its question, the namespaces, the keys moved.
     */
    internal fun move(
        project: Project,
        resolved: ResolvedKey,
        onMoved: () -> Unit = {},
        chooseTarget: (String, List<String>, List<String>) -> String? = { question, namespaces, keys ->
            showNamespaceCombo(project, question, namespaces, PluginBundle.message("action.move.ok"), keys)
        },
    ) {
        val config = Settings.getInstance(project).config()
        val keyPath = spellPath(resolved.compositeKey, config)

        // When the key resolves in several namespaces (multi-namespace hook), ask which one to move.
        val sourceNs = if (resolved.leavesByNamespace.size > 1) {
            showNamespaceCombo(
                project,
                PluginBundle.message("action.move.source.prompt", keyPath),
                resolved.leavesByNamespace.keys.sorted()
            ) ?: return
        } else {
            // resolveKey guarantees leavesByNamespace is non-empty, but that invariant
            // lives in another function: fail closed rather than throw if it ever breaks.
            resolved.leavesByNamespace.keys.firstOrNull() ?: return
        }
        val sourceLeaves = resolved.leavesByNamespace[sourceNs] ?: return

        val namespaces = DialogViewModel(project).loadNamespaces().filter { it != sourceNs }
        if (namespaces.isEmpty()) {
            Messages.showErrorDialog(
                project,
                PluginBundle.message("action.move.error.no.namespace"),
                PluginBundle.message("action.move.title")
            )
            return
        }

        val targetKeys = ReadAction.compute<List<List<Literal>>, RuntimeException> {
            sourceLeaves.map { ownKeyOf(it, resolved.compositeKey, config) }.distinctBy { key -> key.map { it.text } }
        }
        sourceRefusal(sourceLeaves, keyPath)?.let { return refuse(project, it) }
        val targetNs = chooseTarget(
            PluginBundle.message("action.move.target.prompt", sourceNs, keyPath), namespaces, targetKeys.map { spellPath(it, config) }.sorted()
        ) ?: return
        val targets = ReadAction.compute<Map<PsiElement, MoveTarget>, RuntimeException> { planTargets(project, sourceLeaves, targetNs) }
        targetRefusal(project, sourceLeaves, resolved.compositeKey, targetNs, targets, config)?.let { return refuse(project, it) }
        if (targetKeys.any { hasCollision(project, targetNs, it, resolved.sourceCodeElement, config) }) {
            val choice = Messages.showYesNoDialog(
                project,
                PluginBundle.message("action.move.overwrite", keyPath, targetNs),
                PluginBundle.message("action.move.title"),
                Messages.getWarningIcon()
            )
            if (choice != Messages.YES) return
        }

        // The usages are read from the index of the whole code: off the EDT.
        val title = PluginBundle.message("action.move.title")
        val (codeUsages, left) = ProgressManager.getInstance().runProcessWithProgressSynchronously<Pair<List<PsiElement>, List<String>>, RuntimeException>(
            { usagesOf(project, sourceLeaves, resolved, targetNs) }, title, true, project
        )
        if (left.isNotEmpty() && !confirmsLeft(project, keyPath, left, title)) return

        val files = ReadAction.compute<List<VirtualFile>, RuntimeException> { filesOf(sourceLeaves, codeUsages, targets) }
        val readOnly = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(files).readonlyFiles
        if (readOnly.isNotEmpty()) return refuse(project, stoppedMessage(keyPath, readOnly.map { it.name to WriteResult.READ_ONLY }))

        val fallbacks = fallbacksOf(sourceLeaves)
        var refused = emptyList<Pair<String, WriteResult>>()
        // Global and without confirmation: the review file it may rewrite has no editor.
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("action.move.title"))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> { refused = execute(project, sourceLeaves, codeUsages, resolved.compositeKey, targetNs, targets) }
        when {
            refused.isNotEmpty() -> refuse(project, stoppedMessage(keyPath, refused))
            fallbacks.isNotEmpty() -> Messages.showInfoMessage(project, TranslationKeyDeletion.fallbackMessage(fallbacks), title)
        }
        onMoved()
    }

    /** The default files of a resource bundle that still hold the key of [leaves] once it is moved ([TranslationPsi.fallbacksLeft]). */
    internal fun fallbacksOf(leaves: List<PsiElement>): Map<String, List<String>> =
        ReadAction.compute<Map<String, List<String>>, RuntimeException> { TranslationPsi.fallbacksLeft(leaves.mapNotNull(::toPropertyElement)) }

    /** Says that the key at [keyPath] stays where it is, [refused] being the files that stopped its move. */
    internal fun stoppedMessage(keyPath: String, refused: List<Pair<String, WriteResult>>): String =
        PluginBundle.message("action.move.stopped", keyPath, WriteResult.describe(refused).joinToString("\n"))

    /** The files a move changes, to be made writable before it: one refused halfway would leave the key in two places. Needs a read action. */
    internal fun filesOf(leaves: List<PsiElement>, usages: List<PsiElement>, targets: Map<PsiElement, MoveTarget>): List<VirtualFile> =
        ((leaves + usages).mapNotNull { it.hostVirtualFile() } + targets.values.mapNotNull(MoveTargets::existingFile)).distinct()

    private fun refuse(project: Project, reason: String) =
        Messages.showErrorDialog(project, reason, PluginBundle.message("action.move.title"))

    /**
     * Why the key of [leaves] cannot leave its files, or null when it can: no key can be deleted from the format
     * of one of them, one holds a group of keys or a list there, which would be written as a text, or code
     * computing one, or another key refers to its YAML anchor.
     */
    internal fun sourceRefusal(leaves: List<PsiElement>, keyPath: String): String? = ReadAction.compute<String?, RuntimeException> {
        val undeletable = OrphanKeyDeleter.undeletableFilesOf(leaves)
        val groups = TranslationPsi.fileNames(leaves.filterNot { it is JsonLiteral || TranslationPsi.isText(it) || TranslationPsi.isExpression(it) })
        val expressions = TranslationPsi.fileNames(leaves.filter(TranslationPsi::isExpression))
        val anchoring = TranslationPsi.fileNames(TranslationPsi.anchoring(leaves.mapNotNull { TranslationPsi.propertyOf(it) }))
        when {
            undeletable.isNotEmpty() -> OrphanKeyDeleter.unsupportedMessage(undeletable)
            groups.isNotEmpty() -> PluginBundle.message("action.key.group", keyPath, groups.joinToString())
            expressions.isNotEmpty() ->
                PluginBundle.message("write.refused.message", WriteResult.describe(expressions.map { it to WriteResult.NOT_A_TEXT }).joinToString("\n"))
            anchoring.isNotEmpty() -> TranslationKeyDeletion.anchoredMessage(listOf(keyPath), anchoring)
            else -> null
        }
    }

    /** Why [targetNs] cannot take every one of [leaves], or null when it can: a key is moved in all its locales or in none. */
    internal fun targetRefusal(
        project: Project,
        leaves: List<PsiElement>,
        compositeKey: List<Literal>,
        targetNs: String,
        targets: Map<PsiElement, MoveTarget>,
        config: Config,
    ): String? = ReadAction.compute<String?, RuntimeException> {
        val refusing = leaves.flatMap { leaf ->
            val target = targets[leaf]
            when {
                target == null -> TranslationPsi.fileNames(listOf(leaf))
                MoveTargets.accepts(project, target, ownKeyOf(leaf, compositeKey, config)) -> emptyList()
                else -> listOf(MoveTargets.fileName(target))
            }
        }.distinct().sorted()
        if (refusing.isEmpty()) null
        else PluginBundle.message("action.move.error.target", spellPath(compositeKey, config), targetNs, refusing.joinToString("\n") { "  $it" })
    }

    /** Whether to move the key although the calls at [left] cannot be given its new namespace. */
    private fun confirmsLeft(project: Project, keyPath: String, left: List<String>, title: String): Boolean {
        val more = left.size - CALLS_SHOWN
        val shown = left.take(CALLS_SHOWN).joinToString("\n") { "  $it" }
        val list = if (more > 0) shown + "\n  " + PluginBundle.message("action.delete.key.used.more", more) else shown
        return Messages.showYesNoDialog(
            project, PluginBundle.message("action.move.left", keyPath, left.size, list), title,
            PluginBundle.message("action.move.anyway"), Messages.getCancelButton(), Messages.getWarningIcon(),
        ) == Messages.YES
    }

    // --- Core (testable; must be called inside a write action) ---

    /**
     * Performs the move: copies each source leaf value into the target namespace's file of the same
     * locale (creating it when absent), deletes the source entries, and rewrites the code references.
     *
     * Pure of any UI; intended to be called from within a [WriteCommandAction]. [targets] comes from
     * [planTargets] under a read action beforehand; a leaf without a target is not copied. Left out,
     * the targets are planned here, inside the write action.
     *
     * Returns the files that refused the key, with why, and empty once it is moved. One refusal leaves every
     * source entry, call and review as it is: deleted there, the translation would be nowhere. The copies the
     * other files took are taken back.
     */
    internal fun execute(
        project: Project,
        sourceLeaves: List<PsiElement>,
        codeUsages: List<PsiElement>,
        compositeKey: List<Literal>,
        targetNs: String,
        targets: Map<PsiElement, MoveTarget> = planTargets(project, sourceLeaves, targetNs),
    ): List<Pair<String, WriteResult>> {
        val config = Settings.getInstance(project).config()

        // 0. Read before the PSI changes: where the reviews of the source entries live, and which
        //    code literals write the moved key — told by parsing them, which needs their key intact.
        val reviews = sourceLeaves.mapNotNull { ReviewMigration.moveOf(it, namespace = targetNs) }
        val movedKeys = movedKeysOf(sourceLeaves, compositeKey, config)
        // Distinct once rewritten: two elements may stand for one literal, whose second edit would eat the text after it.
        val rewrites = codeUsages.mapNotNull { rewriteOf(it, movedKeys, targetNs, config) }.distinct()

        // 1. Copy into the target namespace, one file per source locale (created if missing).
        val copied = mutableListOf<Pair<MoveTarget, List<Literal>>>()
        val refused = sourceLeaves.mapNotNull { leaf ->
            val target = targets[leaf]
            val isNew = target != null && MoveTargets.valueIn(project, target, ownKeyOf(leaf, compositeKey, config)) == null
            val result = target?.let { insertIntoTarget(project, leaf, it, ownKeyOf(leaf, compositeKey, config), targetNs, config) }
                ?: WriteResult.UNSUPPORTED
            if (result.written && target != null && isNew) copied += target to ownKeyOf(leaf, compositeKey, config)
            if (result.written) null
            else (target?.let(MoveTargets::fileName) ?: TranslationPsi.fileNames(listOf(leaf)).joinToString()) to result
        }
        if (refused.isNotEmpty()) {
            copied.mapNotNull { (target, key) -> MoveTargets.valueIn(project, target, key)?.let(::toPropertyElement) }
                .forEach { if (it.isValid) deletePropertyAndSeparator(it) }
            return refused
        }

        // 2. Remove the source entries, separating comma included: a bare delete()
        //    leaves `{,"sibling":…}` behind and corrupts the file whenever the moved
        //    key has a sibling — i.e. almost always in a real translation file.
        sourceLeaves.mapNotNull { toPropertyElement(it) }.forEach { deletePropertyAndSeparator(it) }

        // 3. Rewrite code references with an explicit target namespace in front of the key.
        rewrites.groupBy { it.document }.forEach { (document, edits) ->
            // Replace from the end so earlier offsets stay valid across multiple edits in one document.
            edits.sortedByDescending { it.range.startOffset }
                .forEach { document.replaceString(it.range.startOffset, it.range.endOffset, it.text) }
        }

        // 4. The reviews follow the key to its new namespace, in each locale.
        ReviewMigration.move(project, reviews)
        return emptyList()
    }

    // --- Read-phase collection ---

    /**
     * Where each of [sourceLeaves] goes in [targetNs] — see [MoveTargets.targetSourceFor]. Read-only: reads the
     * source index and creates nothing, so it runs under a read action before the write.
     */
    internal fun planTargets(project: Project, sourceLeaves: List<PsiElement>, targetNs: String): Map<PsiElement, MoveTarget> {
        val config = Settings.getInstance(project).config()
        return sourceLeaves.mapNotNull { leaf ->
            val sourceFile = leaf.containingFile ?: return@mapNotNull null
            MoveTargets.targetSourceFor(project, sourceFile, targetNs, config)?.let { leaf to it }
        }.toMap()
    }

    /**
     * Resolves the i18n key at the caret to its composite key and value leaves grouped by
     * source namespace. Returns null when there is no resolvable key under the caret.
     *
     * The namespace comes from the *resolved* translation sources (not the literal text), so a key
     * whose namespace is provided by a `useTranslation('ns')` / `useTranslation(['a','b'])` hook
     * resolves correctly. Read-only — performs no UI and no writes.
     */
    internal fun resolveKey(editor: Editor, psiFile: PsiFile): ResolvedKey? {
        val ref = findI18nReference(editor, psiFile) ?: return null

        val maxPath = ref.references.maxOfOrNull { it.reference.path.size } ?: return null
        if (maxPath == 0) return null
        val resolved = ref.references.filter { it.reference.path.size == maxPath && it.reference.unresolved.isEmpty() }
        // An inherited key is written under another one, which the move would take from every key inheriting it.
        if (resolved.isEmpty() || resolved.any { it.reference.element?.isInherited() == true }) return null

        val defaultNamespace = Settings.getInstance(psiFile.project).config().defaultNamespaces().first()
        val compositeKey = resolved.first().reference.path
        val leavesByNamespace = resolved
            .mapNotNull { d ->
                val ns = namespaceOf(d.reference.localizationSource, defaultNamespace) ?: return@mapNotNull null
                val leaf = d.reference.element?.value() ?: return@mapNotNull null
                ns to leaf
            }
            .groupBy({ it.first }, { it.second })
        if (leavesByNamespace.isEmpty()) return null

        return ResolvedKey(ref.element, compositeKey, leavesByNamespace)
    }

    /**
     * The key of a row of the table, [key] as it spells it in [module], as [resolveKey] gives the one at the
     * caret; null when no file holds it. A plural form takes its group along, as the calls name it. Needs a read
     * action.
     */
    internal fun resolveKey(project: Project, key: String, module: ModuleConfig?): ResolvedKey? {
        val config = Settings.getInstance(project).config()
        val sources = ModuleSources.sourcesOf(project, module)
        val group = PluralKey.stripSuffix(key, config.pluralSeparator)
        val keys = formsOf(project, key, module, config)
        // Moved in all its locales or in none: one inheriting the key has nothing of its own to move.
        if (TranslationKeyDeletion.inheritingFilesOf(sources, keys, config).isNotEmpty()) return null
        // A group of keys in one locale is kept, for [move] to refuse it.
        val leaves = keys.flatMap { TranslationKeyDeletion.movableValuesOf(sources, it, config) }
        val source = leaves.firstOrNull()?.containingFile?.let(TranslationFileScope::sourceOf) ?: return null
        val namespace = TranslationDataLoader.extractNamespace(source, config.defaultNamespaces().first())
        return ResolvedKey(leaves.first(), KeySpelling.segmentsOf(group, config).map { Literal(it) }, mapOf(namespace to leaves))
    }

    /** The files only inheriting [key], a row of the table, or a form of its plural: why [resolveKey] finds nothing to move. Needs a read action. */
    internal fun inheritingFiles(project: Project, key: String, module: ModuleConfig?): List<String> {
        val config = Settings.getInstance(project).config()
        return TranslationKeyDeletion.inheritingFilesOf(ModuleSources.sourcesOf(project, module), formsOf(project, key, module, config), config)
    }

    /** [key], or every form of the group it is a plural form of. */
    private fun formsOf(project: Project, key: String, module: ModuleConfig?, config: Config): List<String> {
        val group = PluralKey.stripSuffix(key, config.pluralSeparator)
        return if (group == key) listOf(key)
            else TranslationDataLoader.loadAllTranslations(project, module).keys.filter { it != group && PluralKey.stripSuffix(it, config.pluralSeparator) == group }
    }

    /**
     * The code using the key of [sourceLeaves], and where the calls are that cannot be given [targetNs] — under a
     * hook's key prefix, built at runtime. From a background thread, outside any read action.
     */
    internal fun usagesOf(project: Project, sourceLeaves: List<PsiElement>, resolved: ResolvedKey, targetNs: String): Pair<List<PsiElement>, List<String>> {
        val config = Settings.getInstance(project).config()
        val (keys, module) = ReadAction.compute<Pair<List<String>, ModuleConfig?>, RuntimeException> {
            sourceLeaves.mapNotNull { DeleteI18nKeyAction.spelledKey(it, config) }.distinct() to
                sourceLeaves.firstOrNull()?.let { ModuleSources.ownerOf(project, it.containingFile?.virtualFile) }
        }
        val index = CodeUsageIndexService.getInstance(project)
        val calls = if (keys.isEmpty()) emptyList() else index.usages(keys, module).values.flatMap { it.all }.distinct()
        return ReadAction.compute<Pair<List<PsiElement>, List<String>>, RuntimeException> {
            val found = calls.map { it to index.elementsOf(listOf(it)).firstOrNull() }
            val movedKeys = movedKeysOf(sourceLeaves, resolved.compositeKey, config)
            val left = found.filter { (_, element) -> element == null || rewriteOf(element, movedKeys, targetNs, config) == null }
            val all = (collectCodeUsages(sourceLeaves, resolved.sourceCodeElement) + found.mapNotNull { it.second }).distinct()
            val platformCalls = KeyCallSites.platformCallsOf(sourceLeaves.mapNotNull { toPropertyElement(it) })
            all to (left.map { (usage, element) -> KeyCallSites.locationOf(element, usage) } + platformCalls).sorted()
        }
    }

    /**
     * Collects the code literals referencing the source entries (via the translation properties)
     * plus the literal under the caret. Read-only — must run inside a read action.
     */
    internal fun collectCodeUsages(sourceLeaves: List<PsiElement>, sourceCodeElement: PsiElement): List<PsiElement> {
        val sourceProps = sourceLeaves.mapNotNull { toPropertyElement(it) }
        return (sourceProps.flatMap { prop ->
            ReferencesSearch.search(prop).mapNotNull { it.element }
        } + sourceCodeElement).distinct()
    }

    // --- Helpers ---

    private fun findI18nReference(editor: Editor, psiFile: PsiFile): I18nReference? {
        val offset = editor.caretModel.offset
        val element = psiFile.findElementAt(offset) ?: return null
        val literal = element.parent ?: element
        return literal.keyReference()
            ?: element.keyReference()
    }

    /**
     * The namespace [source] holds, as the tool window names it: the one its module template or its
     * format states, else its file name, and the default namespace for a file named after its locale.
     */
    private fun namespaceOf(source: TranslationSource<PsiElement, *>, defaultNamespace: String): String? {
        // Every source the plugin resolves a key in is read through a Localization.
        @Suppress("UNCHECKED_CAST")
        val localizationSource = source as LocalizationSource
        return TranslationDataLoader.extractNamespace(localizationSource, defaultNamespace).ifBlank { null }
    }

    private fun fullKeyOf(namespace: String, compositeKey: List<Literal>, config: Config): FullKey = FullKey(
        source = namespaceSeparatorOf(config)?.let { namespace + it }.orEmpty() + spellPath(compositeKey, config),
        ns = Literal(namespace),
        compositeKey = compositeKey
    )

    /**
     * The rewrite of [literal] to [targetNs], or null when it writes none of [movedKeys].
     *
     * The literal is read as the annotator reads it — the configured separators, a hook's namespace,
     * a module's key template — and compared on the key it names, not on its text: a textual
     * `endsWith` rebuilt with `.` and `:` missed every call of a project using other separators.
     * The path is kept as written; only the namespace in front of it changes, with the separator
     * the literal already uses when it names one. A call under a `keyPrefix` hook writes the tail
     * of the key only and cannot name a namespace: it is left alone, as is a flat key.
     */
    private fun rewriteOf(literal: PsiElement, movedKeys: Set<List<String>>, targetNs: String, config: Config): Rewrite? {
        val rawKey = Extensions.LANG.extensionList.firstNotNullOfOrNull { it.extractRawKey(literal) } ?: return null
        val fullKey = RawKeyParser(literal.project).parse(rawKey, literal) ?: return null
        if (fullKey.keyPrefix.isNotEmpty() || fullKey.compositeKey.map { it.text } !in movedKeys) return null

        val text = literal.text
        val quoted = text.isQuoted()
        val key = if (quoted) text.substring(1, text.length - 1) else text
        val namespacePart = writtenNamespaceOf(key, fullKey)
        val separator = fullKey.ns?.text?.let { namespacePart.removePrefix(it) }?.takeIf { it.isNotEmpty() }
            ?: namespaceSeparatorOf(config) ?: return null
        val rewritten = targetNs + separator + key.removePrefix(namespacePart)
        if (rewritten == key) return null

        val document = literal.containingFile?.viewProvider?.document ?: return null
        return Rewrite(document, literal.textRange, if (quoted) "${text.first()}$rewritten${text.last()}" else rewritten)
    }

    /**
     * The namespace and its separator at the start of [key] — `common:` in `common:user.name`,
     * `common.` with a first-component namespace, `courier::messages.` for a Laravel package —
     * or an empty string when the key writes none. Found between the namespace and the first key
     * segment of [fullKey]'s source, whatever separator the key's syntax uses.
     */
    private fun writtenNamespaceOf(key: String, fullKey: FullKey): String {
        val namespace = fullKey.ns?.text ?: return ""
        val source = fullKey.source
        if (!source.startsWith(namespace)) return ""
        val firstSegment = fullKey.compositeKey.firstOrNull()?.text ?: return ""
        val afterNamespace = source.substring(namespace.length)
        val separatorLength = afterNamespace.indexOf(firstSegment).takeIf { it > 0 } ?: return ""
        return source.substring(0, namespace.length + separatorLength).takeIf { key.startsWith(it) } ?: ""
    }

    /**
     * The key [leaf] is written at in the target: [compositeKey], or its own name when that is a plural group or a
     * context's base — `item_one` for `item` —, each form being moved under its own.
     */
    internal fun ownKeyOf(leaf: PsiElement, compositeKey: List<Literal>, config: Config): List<Literal> {
        val name = TranslationPsi.propertyOf(leaf)?.let(TranslationPsi::nameOf)
            ?: TranslationPsi.ownPathOf(leaf)?.lastOrNull()
            // A `.properties` key is written whole: its last level is the form's name.
            ?: leaf.takeIf(TranslationPsi::isProperties)?.let(TranslationFileKeys::pathOf)?.lastOrNull()
                ?.let { if (config.keySeparator.isEmpty()) it else it.substringAfterLast(config.keySeparator) }
            ?: return compositeKey
        val base = compositeKey.lastOrNull()?.text ?: return compositeKey
        val form = PluralKey.stripSuffix(name, config.pluralSeparator)
        val isForm = name != base && (form == base || ContextKey.split(form)?.first == base)
        return if (isForm) compositeKey.dropLast(1) + Literal(name) else compositeKey
    }

    /**
     * The keys a call of the moved translations may write: [compositeKey], and each form under its own name —
     * `t('step_one')`, for a key merely named like a plural form.
     */
    private fun movedKeysOf(leaves: List<PsiElement>, compositeKey: List<Literal>, config: Config): Set<List<String>> =
        (leaves.map { ownKeyOf(it, compositeKey, config) } + listOf(compositeKey)).map { key -> key.map { it.text } }.toSet()

    /**
     * Inserts [leaf]'s value into [moveTarget], the target namespace's source of the same locale —
     * see [MoveTargets.targetSourceFor] — creating the file when it does not exist yet (so no locale is silently dropped).
     */
    private fun insertIntoTarget(
        project: Project,
        leaf: PsiElement,
        moveTarget: MoveTarget,
        compositeKey: List<Literal>,
        targetNs: String,
        config: Config,
    ): WriteResult {
        val value = readPsiValue(leaf) ?: return WriteResult.UNSUPPORTED
        val target = MoveTargets.sourceOf(project, moveTarget) ?: return WriteResult.UNSUPPORTED

        val ref = resolveCompositeKey(compositeKey, target) ?: return WriteResult.UNSUPPORTED
        val rootOrLeaf = ref.element?.value() ?: return WriteResult.UNSUPPORTED
        val generator = target.localization.contentGenerator()
        return when {
            ref.unresolved.isEmpty() -> TranslationPsi.replaceValue(rootOrLeaf, value, project)
            generator.isSuitable(rootOrLeaf) -> generator.generate(rootOrLeaf, fullKeyOf(targetNs, compositeKey, config), ref.unresolved, value)
            else -> WriteResult.CONFLICT
        }
    }


    internal fun hasCollision(project: Project, targetNs: String, compositeKey: List<Literal>, caller: PsiElement, config: Config): Boolean =
        ReadAction.compute<Boolean, RuntimeException> {
            DialogViewModel(project).loadTranslations(fullKeyOf(targetNs, compositeKey, config), caller).any { (_, v) -> v != null }
        }


    /** [movedKeys] are named under the combo when there are several: `step_one` takes `step_two` along, form or not. */
    private fun showNamespaceCombo(project: Project, label: String, namespaces: List<String>, okText: String? = null, movedKeys: List<String> = emptyList()): String? {
        val combo = ComboBox(namespaces.toTypedArray())
        val panel = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(JLabel(label).apply { labelFor = combo }, BorderLayout.NORTH)
            add(combo, BorderLayout.CENTER)
            if (movedKeys.size > 1) add(JLabel(movedKeysText(movedKeys)), BorderLayout.SOUTH)
        }
        val dialog = object : DialogWrapper(project, true) {
            init {
                title = PluginBundle.message("action.move.title")
                okText?.let(::setOKButtonText)
                init()
            }

            override fun getPreferredFocusedComponent(): JComponent = combo

            override fun createCenterPanel(): JComponent = panel
        }
        return if (dialog.showAndGet()) combo.selectedItem as? String else null
    }

    private companion object {
        /** How many of the calls left as they are the confirmation names. */
        const val CALLS_SHOWN = 5
    }
}

/** The key's path as the code writes it: the segments joined with the configured key separator. */
private fun spellPath(compositeKey: List<Literal>, config: Config): String =
    compositeKey.joinToString(config.keySeparator) { it.text }

/**
 * What the code writes between a namespace and its key, or null when it cannot name a
 * namespace at all: flat keys are never split, and without a namespace separator there is
 * nothing to write. A first-component namespace is joined with the key separator, as *Copy Key*
 * writes it.
 */
private fun namespaceSeparatorOf(config: Config): String? = when {
    config.usesFlatKeys() -> null
    config.firstComponentNs -> config.keySeparator
    config.nsSeparator.isEmpty() -> null
    else -> config.nsSeparator
}

private fun toPropertyElement(element: PsiElement): PsiElement? = TranslationPsi.deletableOf(element)

private fun readPsiValue(element: PsiElement): String? = TranslationPsi.readValue(element)

/** The keys moved together, one per line. */
private fun movedKeysText(keys: List<String>): String = HtmlBuilder()
    .append(PluginBundle.message("action.move.keys"))
    .apply { keys.forEach { br().append(it) } }
    .wrapWithHtmlBody().toString()

private fun String.isQuoted(): Boolean =
    length > 1 && (startsWith('"') && endsWith('"')
            || startsWith('\'') && endsWith('\'')
            || startsWith('`') && endsWith('`'))
