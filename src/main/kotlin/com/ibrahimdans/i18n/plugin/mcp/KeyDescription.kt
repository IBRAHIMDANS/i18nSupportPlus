package com.ibrahimdans.i18n.plugin.mcp

import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools.Refused
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * The description and maximum length of a key, written by an agent where *Edit Translation* writes them:
 * `.i18n-context.json` at the root of the module ([KeyNotes]), in one undoable command.
 */
internal class KeyDescription(private val project: Project) {

    /** What the key has now, a property left out when it has none. */
    data class Result(val key: String, val description: String?, val maxLength: Int?)

    internal class Plan(val key: String, val entry: ReviewKey, val root: VirtualFile, val description: String?, val maxLength: Int?)

    /**
     * Checks that [key], or a form of the plural group it names, exists, and that there is something to
     * write: null keeps what the key has, an empty [description] or a [maxLength] of 0 removes it. Needs a read action.
     */
    fun plan(moduleName: String?, key: String, description: String?, maxLength: Int?): Plan {
        if (description == null && maxLength == null) throw Refused("Nothing to write: give a description, a maxLength or both")
        if (maxLength != null && maxLength < 0) throw Refused("maxLength is a number of characters, 0 to remove it")
        val (_, module) = ModuleScopes(project).named(moduleName)
        val config = Settings.getInstance(project).config()
        val held = heldKey(key, TranslationDataLoader.loadAllTranslations(project, module), config.pluralSeparator)
        val root = ReviewLocation.rootOf(project, module) ?: throw Refused("The module's root directory does not exist")
        return Plan(key, ReviewKey.fromSpelling(held, config.defaultNamespaces().first()), root, description, maxLength)
    }

    /** Writes [plan] over what the key has now; refused, nothing written, when the file cannot be read. Runs on the EDT. */
    fun apply(plan: Plan): Result {
        val separator = Settings.getInstance(project).config().pluralSeparator
        // Global and without confirmation: the file has no editor.
        val note = WriteCommandAction.writeCommandAction(project)
            .withName(PluginBundle.message("command.key.describe"))
            .withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
            .compute<KeyNote?, RuntimeException> {
                val notes = KeyNotes.of(plan.root).filterKeys { it.namespace == plan.entry.namespace }
                // The forms of a plural share the note of one of them.
                val entry = KeyNotes.entryFor(notes, plan.entry, ReviewKey::path, separator) ?: plan.entry
                val current = notes[entry] ?: KeyNote()
                val updated = KeyNote(
                    plan.description?.trim() ?: current.description,
                    if (plan.maxLength == null) current.maxLength else plan.maxLength.takeIf { it > 0 },
                )
                updated.takeIf { KeyNotes.set(plan.root, entry, it) }
            } ?: throw Refused(UNREADABLE)
        return Result(plan.key, note.description.ifEmpty { null }, note.maxLength)
    }

    companion object {
        const val UNREADABLE = "Not written: ${KeyNotes.FILE_NAME} cannot be read (a merge conflict, a later version) or written"
    }
}
