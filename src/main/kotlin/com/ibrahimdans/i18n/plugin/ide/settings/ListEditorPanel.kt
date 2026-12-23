package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants

/**
 * What a [ListEditorPanel] shows while it holds nothing: what the items are for, and whether one is
 * needed at all. [extra] is another way to fill the list, beside *Add*.
 */
internal class EmptyList(val title: String, val text: String, val extra: JComponent? = null)

/**
 * Master-detail editor: the items on the left, a caller-supplied form on the right.
 *
 * Plain [JList] and [JButton] on purpose, like the rest of the settings panel: JBList and
 * ToolbarDecorator need a running Application, and this panel must stay buildable in the
 * plain Swing settings test.
 *
 * That trade was re-examined when the buttons were reported as barely visible. `ToolbarDecorator`
 * is the platform idiom and would render them as the `+` / `−` pair users expect everywhere else
 * in the IDE — but it would take these panels out of reach of the only tests that cover them at
 * all, and those tests are what caught the clipping below. The trade stands: plain buttons, laid
 * out with room to breathe, and a headless suite that can still measure them.
 *
 * With nothing selected, a sentence takes the place of the form: greyed out, its fields looked like
 * an item that could not be edited. With no item at all, [EmptyList] takes the place of the list too.
 *
 * Items are never edited in place — [replaceSelected] swaps the element for a new one. The
 * Configurable snapshots the settings by copying the *list* and not its elements, so an
 * in-place edit would be invisible to `isModified` and the Apply button would stay grey.
 */
internal class ListEditorPanel<T : Any>(
    private val items: MutableList<T>,
    detailForm: JComponent,
    private val newItem: () -> T,
    private val labelOf: (T) -> String,
    listName: String,
    addLabel: String,
    addName: String,
    removeLabel: String,
    removeName: String,
    private val onSelectionChanged: (T?) -> Unit,
    listLabel: String,
    empty: EmptyList,
) : JPanel(BorderLayout(JBUI.scale(8), 0)) {

    private val listModel = DefaultListModel<T>()
    /** As wide as its column: a long label ends in an ellipsis, its tooltip gives the whole of it. */
    private val list = object : JList<T>(listModel) {
        override fun getScrollableTracksViewportWidth(): Boolean = true
    }
    private val addButton = labelledButton(PluginBundle.message("settings.list.add"), addLabel)
    private val removeButton = labelledButton(PluginBundle.message("settings.list.remove"), removeLabel)
    /** *Add* of the empty list, which says what it adds: there is no list next to it. */
    private val addFirstButton = JButton(addLabel).apply { addActionListener { addItem() } }
    private val master = JPanel(BorderLayout())

    /** As wide as its widest card, so that the page keeps its width, but as high as the one shown. */
    private val detailCards = object : CardLayout() {
        override fun preferredLayoutSize(parent: Container): Dimension = shownHeight(parent, super.preferredLayoutSize(parent)) { it.preferredSize }

        override fun minimumLayoutSize(parent: Container): Dimension = shownHeight(parent, super.minimumLayoutSize(parent)) { it.minimumSize }

        private fun shownHeight(parent: Container, widest: Dimension, size: (Component) -> Dimension): Dimension =
            Dimension(widest.width, parent.components.firstOrNull { it.isVisible }?.let(size)?.height ?: widest.height)
    }
    private val detail = JPanel(detailCards)

    /** Set by [freeze]: the list is only read here. */
    private var frozen = false

    init {
        items.forEach { listModel.addElement(it) }

        list.name = listName
        list.accessibleContext.accessibleName = listLabel
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = object : DefaultListCellRenderer() {
            @Suppress("UNCHECKED_CAST")
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                val component = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val label = component as JLabel
                label.text = if (value == null) "" else labelOf(value as T)
                label.toolTipText = label.text.ifEmpty { null }
                return component
            }
        }
        list.addListSelectionListener { event ->
            if (!event.valueIsAdjusting) {
                showSelection()
                onSelectionChanged(selected())
            }
        }

        val buttonRow = buttons(addName, removeName)

        master.add(JScrollPane(list), BorderLayout.CENTER)
        master.add(buttonRow, BorderLayout.SOUTH)
        // BorderLayout hands its WEST child exactly the child's preferred width, never more, so
        // a width fixed without looking at the row underneath simply clips it — and the second
        // button is the one that loses, reaching the screen as "Remove m…".
        //
        // The row is measured rather than given a bigger constant: both labels come from the
        // bundle, so a width that fits in English clips in a language whose words are longer,
        // and the IDE renders in a font this JVM does not have. A constant chosen today is a
        // constant wrong on someone else's machine.
        master.preferredSize = Dimension(maxOf(JBUI.scale(LIST_WIDTH), buttonRow.preferredSize.width), JBUI.scale(LIST_HEIGHT))

        add(master, BorderLayout.WEST)
        detail.add(detailForm, FORM)
        detail.add(emptyCard(empty), EMPTY)
        detail.add(JLabel(PluginBundle.message("settings.list.none.selected"), SwingConstants.CENTER), NOTHING)
        add(detail, BorderLayout.CENTER)
        showSelection()
    }

    /** Shows the form of the selected item, or that there is none; *Remove* needs one too. */
    private fun showSelection() {
        val selected = selected() != null
        master.isVisible = items.isNotEmpty()
        detailCards.show(detail, if (selected) FORM else if (items.isEmpty()) EMPTY else NOTHING)
        detail.revalidate()
        removeButton.isEnabled = selected && !frozen
    }

    private fun emptyCard(empty: EmptyList): JPanel = panel {
        row { label(empty.title).bold() }
        row { text(empty.text, COMMENT_WIDTH) }
        row {
            cell(addFirstButton)
            empty.extra?.let { cell(it) }
        }
    }

    /** Short on screen, where the list is next to it; [label] says what of, in the tooltip and to a screen reader. */
    private fun labelledButton(text: String, label: String) = JButton(text).apply {
        toolTipText = label
        accessibleContext.accessibleName = label
    }

    /** Leaves the list to be read only, *Add* and *Remove* disabled for the reason [tooltip] gives. */
    fun freeze(tooltip: String) {
        frozen = true
        listOf(addButton, addFirstButton, removeButton).forEach {
            it.isEnabled = false
            it.toolTipText = tooltip
        }
    }

    /** The item currently selected, or null when the selection is empty. */
    fun selected(): T? = items.getOrNull(list.selectedIndex)

    /** Replaces the selected item with [item], keeping the list label in sync. */
    fun replaceSelected(item: T) {
        val index = list.selectedIndex
        if (index < 0 || index >= items.size) return
        items[index] = item
        listModel.set(index, item)
    }

    /** Selects the first item, if there is one. */
    fun selectFirst() {
        if (items.isNotEmpty()) list.selectedIndex = 0
    }

    private fun buttons(addName: String, removeName: String): JPanel {
        addButton.name = addName
        addButton.addActionListener { addItem() }

        removeButton.name = removeName
        removeButton.addActionListener { removeSelected() }

        // FlowLayout rather than BoxLayout: the two buttons sat edge to edge with no gap and no
        // margin, which is most of why they read as flat text rather than as a pair of buttons.
        val panel = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(BUTTON_GAP), JBUI.scale(BUTTON_GAP)))
        panel.add(addButton)
        panel.add(removeButton)
        return panel
    }

    private companion object {
        /** The cards of the detail side. */
        const val FORM = "form"
        const val NOTHING = "nothing"
        const val EMPTY = "empty"

        /** Width the item list gets whenever the buttons under it need no more. */
        const val LIST_WIDTH = 200
        const val LIST_HEIGHT = 200

        /** Gap around and between the two buttons, so they read as controls and not as text. */
        const val BUTTON_GAP = 4
    }

    private fun addItem() {
        val item = newItem()
        items.add(item)
        listModel.addElement(item)
        list.selectedIndex = items.size - 1
    }

    private fun removeSelected() {
        val index = list.selectedIndex
        if (index < 0 || index >= items.size) return
        items.removeAt(index)
        listModel.remove(index)
        // Dropping a row can leave the neighbour selected at the very same index, which fires
        // no selection event and would leave the form showing the item that is now gone.
        list.clearSelection()
        val next = minOf(index, items.size - 1)
        if (next >= 0) {
            list.selectedIndex = next
        } else {
            showSelection()
            onSelectionChanged(null)
        }
    }
}
