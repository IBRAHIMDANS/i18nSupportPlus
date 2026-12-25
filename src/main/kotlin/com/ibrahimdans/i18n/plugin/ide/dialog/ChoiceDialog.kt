package com.ibrahimdans.i18n.plugin.ide.dialog

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.ComboboxSpeedSearch
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI
import javax.swing.JComponent

/**
 * Asks for one of [choices], each shown as [text] spells it, under [question]. A list rather than a field: a
 * name typed that was none of them closed the dialog without a word. Typing looks a choice up. [note], HTML,
 * wraps below the list.
 */
internal class ChoiceDialog<T : Any>(
    project: Project,
    title: String,
    private val question: String,
    choices: List<T>,
    selected: T = choices.first(),
    private val note: String? = null,
    okText: String? = null,
    private val text: (T) -> String = { it.toString() },
) : DialogWrapper(project, true) {

    internal val combo = ComboBox(CollectionComboBoxModel(choices, selected)).apply {
        renderer = textListCellRenderer { it?.let(text) }
        // Short choices, `de` and `fr`, made a dialog too narrow for its title.
        setMinimumAndPreferredWidth(maxOf(preferredSize.width, JBUI.scale(MIN_WIDTH)))
    }

    init {
        ComboboxSpeedSearch.installSpeedSearch(combo) { text(it) }
        this.title = title
        okText?.let(::setOKButtonText)
        init()
    }

    /** The choice made, null when the dialog is cancelled. */
    fun choose(): T? = if (showAndGet()) combo.item else null

    override fun getPreferredFocusedComponent(): JComponent = combo

    override fun createCenterPanel(): JComponent = panel {
        row {
            val list = cell(combo).label(question, LabelPosition.TOP).align(AlignX.FILL).resizableColumn()
            note?.let { list.comment(it) }
        }
    }

    private companion object {
        const val MIN_WIDTH = 320
    }
}
