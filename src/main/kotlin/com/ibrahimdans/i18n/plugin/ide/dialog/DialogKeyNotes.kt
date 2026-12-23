package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBTextField
import javax.swing.event.DocumentEvent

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
    private val changed: () -> Unit,
) {

    /** The note the key had when the dialog opened. */
    private val stored: KeyNote = if (mode == Mode.EDIT) read(sources) else KeyNote()

    val descriptionField = JBTextField(stored.description).apply {
        name = "dialog.translation.description"
        emptyText.text = PluginBundle.message("dialog.translation.description.empty")
    }

    val maxLengthField = JBTextField(stored.maxLength?.toString().orEmpty(), MAX_LENGTH_COLUMNS).apply {
        name = "dialog.translation.maxLength"
        accessibleContext.accessibleName = PluginBundle.message("dialog.translation.maxLength.label")
    }

    init {
        val listener = object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = changed()
        }
        descriptionField.document.addDocumentListener(listener)
        maxLengthField.document.addDocumentListener(listener)
    }

    /** The note as typed; a length that is no number is none, [validate] says so. */
    val shown: KeyNote get() = KeyNote(descriptionField.text.trim(), maxLengthField.text.trim().toIntOrNull()?.takeIf { it > 0 })

    fun validate(): ValidationInfo? =
        if (maxLengthField.text.isBlank() || shown.maxLength != null) null
        else ValidationInfo(PluginBundle.message("dialog.translation.maxLength.error"), maxLengthField)

    /**
     * Keeps the note typed for [key], whose files are [sources], in the current command; nothing when it
     * is the one read. A note read from another form of a plural is rewritten there.
     */
    fun save(key: FullKey, sources: Collection<LocalizationSource>) {
        if (shown == stored) return
        val (root, reviewKey) = placeOf(key, sources) ?: return
        ApplicationManager.getApplication().runWriteAction {
            KeyNotes.set(root, entryOf(root, reviewKey) ?: reviewKey, shown)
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

    private companion object {
        const val MAX_LENGTH_COLUMNS = 4
    }
}
