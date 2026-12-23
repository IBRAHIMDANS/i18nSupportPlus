package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * The translation dialog's *Description* and *Maximum length*: the key's note ([KeyNotes]), read when
 * the dialog opens on an existing key and written by *OK* when it changed. [changed] is told on each
 * keystroke, for the context shown to follow.
 */
internal class DialogKeyNotes(
    private val project: Project,
    private val fullKey: FullKey,
    mode: Mode,
    sources: Map<LocalizationSource, String?>,
    private val reviews: DialogReviews,
    changed: () -> Unit,
) {

    /** The note the key had when the dialog opened. */
    private val stored: KeyNote = if (mode == Mode.EDIT) read(sources) else KeyNote()

    val fields = KeyNoteFields(stored, changed)

    val shown: KeyNote get() = fields.shown

    /**
     * Keeps the note typed for [key], whose files are [sources], in the current command; nothing when it
     * is the one read. A note read from another form of a plural is rewritten there.
     */
    fun save(key: FullKey, sources: Collection<LocalizationSource>) {
        if (shown == stored) return
        write(key, sources, shown)
    }

    private fun write(key: FullKey, sources: Collection<LocalizationSource>, note: KeyNote) {
        val (root, reviewKey) = placeOf(key, sources) ?: return
        ApplicationManager.getApplication().runWriteAction {
            KeyNotes.set(root, entryOf(root, reviewKey) ?: reviewKey, note)
        }
    }

    private fun read(sources: Map<LocalizationSource, String?>): KeyNote {
        // A file holding the key first: the same key may lack from another module's.
        val holding = sources.filterValues { it != null }.keys + sources.keys
        val (root, key) = placeOf(fullKey, holding) ?: return KeyNote()
        return entryOf(root, key)?.let { KeyNotes.of(root)[it] } ?: KeyNote()
    }

    private fun entryOf(root: VirtualFile, key: ReviewKey): ReviewKey? {
        val separator = Settings.getInstance(project).config().pluralSeparator
        return KeyNotes.entryFor(KeyNotes.of(root).filterKeys { it.namespace == key.namespace }, key, ReviewKey::path, separator)
    }

    private fun placeOf(key: FullKey, sources: Collection<LocalizationSource>): Pair<VirtualFile, ReviewKey>? {
        val source = sources.firstOrNull() ?: return null
        return ReviewLocation.rootOf(project, reviews.moduleOf(source))?.let { it to reviews.keyOf(source, key) }
    }

    companion object {
        /** Keeps [note] for [key], a key an extraction just wrote to [sources], in the current command. */
        fun keep(project: Project, key: FullKey, sources: List<LocalizationSource>, note: KeyNote) {
            val reviews = DialogReviews(project, key, emptyMap(), DialogViewModel(project), null, null)
            DialogKeyNotes(project, key, Mode.CREATE, emptyMap(), reviews) {}.write(key, sources, note)
        }
    }
}
