package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.MoveTargets
import com.ibrahimdans.i18n.plugin.ide.actions.TranslationKeyDeletion
import com.ibrahimdans.i18n.plugin.ide.dialog.DialogViewModel
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools.Refused
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.hostVirtualFile
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement

/**
 * A key moved to another namespace for an agent, as *Move i18n Key to Namespace…* moves it
 * ([MoveI18nKeyHandler]): in every locale and call site, its reviews and description following, in one
 * undoable command. What the action asks a person is answered here: a key the target holds is never
 * replaced, and the calls that cannot name the new namespace are told rather than confirmed.
 */
internal class KeyMove(private val project: Project) {

    /**
     * [files]: the translation files written. [codeFiles]: those whose calls now name [newKey].
     * [notRewritten]: the calls left as they were (`App.js:12`), which no longer find the key. [leftInFallback]:
     * the default files of a resource bundle still holding it ([TranslationPsi.fallbacksLeft]).
     */
    data class Result(
        val key: String,
        val newKey: String,
        val files: List<String>,
        val codeFiles: List<String>,
        val notRewritten: List<String>,
        val leftInFallback: List<String> = emptyList(),
    )

    /** What a read action found of the key and of where it goes. */
    private class Found(
        val resolved: MoveI18nKeyHandler.ResolvedKey,
        val leaves: List<PsiElement>,
        val targets: Map<PsiElement, MoveI18nKeyHandler.MoveTarget>,
        val newKey: String,
        val files: List<String>,
        val stamps: DocumentStamps,
    )

    /** A move checked off the EDT, applied on it while its files are still as read. */
    internal class Plan(
        val key: String,
        val newKey: String,
        val namespace: String,
        val resolved: MoveI18nKeyHandler.ResolvedKey,
        val leaves: List<PsiElement>,
        val targets: Map<PsiElement, MoveI18nKeyHandler.MoveTarget>,
        val usages: List<PsiElement>,
        val notRewritten: List<String>,
        val files: List<String>,
        val code: Map<VirtualFile, Document>,
        val stamps: List<DocumentStamps>,
    )

    private val handler = MoveI18nKeyHandler()

    /**
     * The move of [key], or of the plural group it names or belongs to, to [namespace]. Refused where the
     * action refuses it, and when [namespace] holds the key. Searches the code: call it off the EDT and
     * outside a read action, which each step takes for itself.
     */
    fun plan(moduleName: String?, key: String, namespace: String): Plan {
        if (DumbService.isDumb(project)) throw Refused(KeyMaintenanceTools.INDEXING)
        val found = runReadAction { find(moduleName, key, namespace) }
        val (usages, left) = handler.usagesOf(project, found.leaves, found.resolved, namespace)
        return runReadAction {
            val code = codeOf(usages, found.leaves)
            Plan(
                key, found.newKey, namespace, found.resolved, found.leaves, found.targets, usages, left, found.files,
                code, listOf(found.stamps, DocumentStamps.of(code.values)),
            )
        }
    }

    private fun find(moduleName: String?, key: String, namespace: String): Found {
        val (_, module) = ModuleScopes(project).named(moduleName)
        val config = Settings.getInstance(project).config()
        val stamps = DocumentStamps.of(project, module)
        val held = heldKey(key, TranslationDataLoader.loadAllTranslations(project, module), config.pluralSeparator)
        val resolved = handler.resolveKey(project, held, module) ?: throw Refused(unavailable(key, handler.inheritingFiles(project, held, module)))
        val (source, leaves) = resolved.leavesByNamespace.entries.first()

        val namespaces = DialogViewModel(project).loadNamespaces()
        if (namespace == source) throw Refused("'$key' is already in '$namespace'")
        if (namespace !in namespaces) throw Refused("Unknown namespace '$namespace'. Namespaces: ${namespaces.joinToString()}")
        handler.sourceRefusal(leaves, key)?.let { throw Refused(it) }
        val targets = handler.planTargets(project, leaves, namespace)
        handler.targetRefusal(project, leaves, resolved.compositeKey, namespace, targets, config)?.let { throw Refused(it) }
        val newKey = ReviewKey(namespace, KeySpelling.pathOf(key)).spelling(config.defaultNamespaces())
        if (leaves.any { handler.hasCollision(project, namespace, handler.ownKeyOf(it, resolved.compositeKey, config), it, config) }) {
            throw Refused("'$newKey' already exists: a key is never written over another")
        }
        val files = (TranslationPsi.fileNames(leaves) + targets.values.map(MoveTargets::fileName)).distinct().sorted()
        return Found(resolved, leaves, targets, newKey, files, stamps)
    }

    private fun unavailable(key: String, inheriting: List<String>): String =
        if (inheriting.isEmpty()) PluginBundle.message("toolwindow.table.key.unavailable", key)
        else PluginBundle.message("action.key.inherited", key, inheriting.joinToString())

    /** The code files of [usages] with their documents; [usages] also names a translation file, left out. */
    private fun codeOf(usages: List<PsiElement>, leaves: List<PsiElement>): Map<VirtualFile, Document> {
        val translations = leaves.mapNotNull { it.hostVirtualFile() }.toSet()
        return usages.mapNotNull { it.hostVirtualFile() }.distinct().filter { it !in translations }
            .mapNotNull { file -> FileDocumentManager.getInstance().getDocument(file)?.let { file to it } }.toMap()
    }

    /**
     * Applies [plan] in one undoable command; refused, nothing moved, when one of its files changed since it was
     * planned, is read-only, or does not take the key. Runs on the EDT.
     */
    fun apply(plan: Plan): Result {
        if (plan.stamps.any { it.changed() } || !(plan.leaves + plan.usages).all { it.isValid }) throw Refused(CHANGED)
        val written = runReadAction { handler.filesOf(plan.leaves, plan.usages, plan.targets) }
        if (ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(written).hasReadonlyFiles()) throw Refused(READ_ONLY)

        val fallbacks = handler.fallbacksOf(plan.leaves)
        val before = plan.code.mapValues { (_, document) -> document.modificationStamp }
        var refused = emptyList<Pair<String, WriteResult>>()
        // Global and without confirmation, as the action does: the review file it may rewrite has no editor.
        WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("action.move.title"))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .run<RuntimeException> {
                refused = handler.execute(project, plan.leaves, plan.usages, plan.resolved.compositeKey, plan.namespace, plan.targets)
            }
        if (refused.isNotEmpty()) throw Refused(handler.stoppedMessage(plan.key, refused))
        val paths = ProjectPaths(project)
        val rewritten = plan.code.filter { (file, document) -> document.modificationStamp != before[file] }.keys.map(paths::relative).sorted()
        return Result(plan.key, plan.newKey, plan.files, rewritten, plan.notRewritten, TranslationKeyDeletion.fallbackLines(fallbacks))
    }

    companion object {
        const val CHANGED = "A file changed since the move was planned: nothing was moved, call again"
        const val READ_ONLY = "A file to change is read-only: nothing was moved"
    }
}
