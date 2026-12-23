package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.ColorUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import javax.swing.event.DocumentEvent

/**
 * The *Description* and *Maximum length* of a key, opened on [initial]. [changed] is told on each
 * keystroke.
 */
internal class KeyNoteFields(private val initial: KeyNote = KeyNote(), changed: () -> Unit = {}) {

    val descriptionField = JBTextField(initial.description).apply {
        name = "dialog.translation.description"
        emptyText.text = PluginBundle.message("dialog.translation.description.empty")
        accessibleContext.accessibleName = PluginBundle.message("dialog.translation.description.label")
    }

    val maxLengthField = JBTextField(initial.maxLength?.toString().orEmpty(), MAX_LENGTH_COLUMNS).apply {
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

    /** The two fields in [panel], folded away until the key has a note: most keys never need one. */
    fun addTo(panel: Panel, labels: LabelColumn) {
        val hint = ColorUtil.toHex(SECONDARY_TEXT)
        val title = "<html>${PluginBundle.message("dialog.key.note")} " +
            "<font color='#$hint'>${PluginBundle.message("dialog.key.note.hint")}</font></html>"
        val group = panel.collapsibleGroup(title, indent = false) {
            row(labels.label(PluginBundle.message("dialog.translation.description.label"))) {
                cell(descriptionField).align(AlignX.FILL).comment(PluginBundle.message("dialog.translation.description.comment"), COMMENT_LENGTH)
            }
            row(labels.label(PluginBundle.message("dialog.translation.maxLength.label"))) {
                cell(maxLengthField)
            }
        }
        group.packWindowHeight = true
        group.expanded = !initial.isEmpty
    }

    private companion object {
        const val MAX_LENGTH_COLUMNS = 4
    }
}
