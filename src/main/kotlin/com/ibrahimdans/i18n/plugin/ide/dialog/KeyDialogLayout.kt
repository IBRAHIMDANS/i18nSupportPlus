package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.plaf.basic.BasicHTML
import javax.swing.text.DefaultEditorKit
import javax.swing.text.View
import kotlin.math.ceil

/*
 * What *Extract i18n Key* and *Create Translation* share, so that the two windows which name a key
 * and fill its translations read the same: one column of labels, the key as a group and a name, the
 * files' path written once, fields that grow with their text.
 */

/**
 * What completes a text without being it: a path, *reference*, the value after a key. Drawn from the
 * theme's own text, and lighter than its greys for hints, too faint in the dark for a text to be read.
 */
internal val SECONDARY_TEXT: Color =
    JBColor.lazy { ColorUtil.mix(UIUtil.getPanelBackground(), UIUtil.getLabelForeground(), SECONDARY_TEXT_STRENGTH) }

/**
 * The labels at the start of a dialog's rows, all as wide as the widest: the locale rows are a panel
 * of their own, rebuilt with the namespace, whose labels would otherwise start another column.
 */
internal class LabelColumn {

    private val fixed = mutableListOf<ColumnLabel>()
    private val rebuilt = mutableListOf<ColumnLabel>()

    /** A label of a row that stays for the life of the dialog. */
    fun label(text: String): JBLabel = ColumnLabel(text).also(fixed::add)

    /** A label of a row the next [startOver] drops. */
    fun rebuiltLabel(text: String): JBLabel = ColumnLabel(text).also(rebuilt::add)

    fun startOver() = rebuilt.clear()

    private inner class ColumnLabel(text: String) : JBLabel(text) {
        private fun ownSize(): Dimension = super.getPreferredSize()

        override fun getPreferredSize(): Dimension =
            Dimension((fixed + rebuilt).maxOf { it.ownSize().width }, ownSize().height)
    }
}

/** [box] under the fields: the UI DSL sets a check box right after a label ten pixels further, its whole column with it. */
internal fun underFields(box: JCheckBox): JComponent = JPanel(BorderLayout()).apply { add(box, BorderLayout.CENTER) }

/** [content] as wide as the dialogs are, and as high as it needs up to a limit, past which it scrolls. */
internal fun dialogBody(content: JComponent): JBScrollPane = object : JBScrollPane(FittingPanel(content)) {
    override fun getPreferredSize(): Dimension =
        Dimension(JBUI.scale(BODY_WIDTH), content.preferredSize.height.coerceAtMost(JBUI.scale(MAX_BODY_HEIGHT)))
}.apply { border = JBUI.Borders.empty() }

/**
 * As wide as the window: [content] scrolls down only, never sideways. When it gets higher — a longer
 * text, a warning — the window gets as much higher, up to the limit of [dialogBody]; a window the
 * user made smaller stays that much smaller, and none shrinks under the pointer.
 */
private class FittingPanel(private val content: JComponent) : JPanel(BorderLayout()), Scrollable {

    private var contentHeight = 0

    init { add(content, BorderLayout.CENTER) }

    override fun doLayout() {
        super.doLayout()
        val height = content.preferredSize.height
        val growth = height - contentHeight
        val opened = contentHeight > 0
        contentHeight = height
        if (opened && growth > 0) SwingUtilities.invokeLater { growWindow(growth) }
    }

    private fun growWindow(by: Int) {
        val window = SwingUtilities.getWindowAncestor(this) ?: return
        val height = (window.height + by).coerceAtMost(window.preferredSize.height)
        if (height > window.height) window.setSize(window.width, height)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visible: Rectangle?, orientation: Int, direction: Int): Int = JBUI.scale(SCROLL_STEP)
    override fun getScrollableBlockIncrement(visible: Rectangle, orientation: Int, direction: Int): Int = visible.height
    override fun getScrollableTracksViewportWidth(): Boolean = true
    override fun getScrollableTracksViewportHeight(): Boolean = false
}

/** [locale] as the title of its row, followed by a greyed *reference* for the one the others are translated from. */
internal fun localeTitle(locale: String, isReference: Boolean): String =
    if (!isReference) locale
    else "<html>$locale <font color='#${ColorUtil.toHex(SECONDARY_TEXT)}'>" +
        "${PluginBundle.message("dialog.key.locale.reference")}</font></html>"

/** The *Translations* title, with the path the files share — [LocalePaths.common] — at its right end. */
internal fun translationsTitle(path: String?): JComponent = JPanel(BorderLayout(JBUI.scale(TITLE_GAP), 0)).apply {
    add(TitledSeparator(PluginBundle.message("dialog.key.translations")), BorderLayout.CENTER)
    if (path != null) {
        add(JBLabel(StringUtil.shortenPathWithEllipsis(path, MAX_PATH_LENGTH)).apply {
            foreground = SECONDARY_TEXT
            toolTipText = path
        }, BorderLayout.EAST)
    }
}

/** [group] and [name], the two halves of a key, around the [separator] the project writes between them. */
internal fun groupAndName(group: JComponent, separator: String, name: JComponent): JComponent = JPanel(GridBagLayout()).asTextField().apply {
    fun add(component: JComponent, weight: Double) =
        add(component, GridBagConstraints().apply { fill = GridBagConstraints.BOTH; weightx = weight; weighty = 1.0 })
    // Shared by weight, whatever each holds: a long group would otherwise squeeze the name.
    listOf(group, name).forEach { it.preferredSize = Dimension(1, it.preferredSize.height) }
    add(group, GROUP_WEIGHT)
    add(JBLabel(separator).apply {
        foreground = SECONDARY_TEXT
        border = JBUI.Borders.empty(0, 2)
    }, 0.0)
    add(name, 1 - GROUP_WEIGHT)
}

/** The square *Add Namespace* button, as high as the [combo] it stands next to. */
internal fun squareAddButton(combo: JComponent): JButton = object : JButton(AllIcons.General.Add) {
    override fun getPreferredSize(): Dimension = combo.preferredSize.height.let { Dimension(it, it) }
    override fun getMinimumSize(): Dimension = preferredSize
}.apply {
    // Same wording as the tool window's own Add Namespace action: one feature reached from two places.
    toolTipText = PluginBundle.message("toolwindow.action.add.namespace")
    accessibleContext.accessibleName = toolTipText
}

/**
 * The line under a key for [showKeyStatus], its room kept while there is nothing to say: the rows below
 * stay in place. A text longer than the line goes on under it, and never makes the row wider than the fields.
 */
internal fun keyStatusLabel(): JBLabel = object : JBLabel() {
    override fun getPreferredSize(): Dimension {
        val whole = super.getPreferredSize()
        val height = wrappedHeight() ?: whole.height
        return Dimension(minOf(whole.width, JBUI.scale(STATUS_WIDTH)), maxOf(height, JBUI.scale(STATUS_HEIGHT)))
    }

    /** The height of an HTML text once broken into lines as wide as the label, null for a plain text. */
    private fun wrappedHeight(): Int? {
        val html = getClientProperty(BasicHTML.propertyKey) as? View ?: return null
        val taken = insets.left + insets.right + (icon?.let { it.iconWidth + iconTextGap } ?: 0)
        val lineWidth = (if (width > 0) width else JBUI.scale(STATUS_WIDTH)) - taken
        html.setSize(lineWidth.coerceAtLeast(1).toFloat(), 0f)
        return ceil(html.getPreferredSpan(View.Y_AXIS)).toInt() + insets.top + insets.bottom
    }

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val resized = width != this.width
        super.setBounds(x, y, width, height)
        // Later: the height follows the width, known only once the row is laid out.
        if (resized) SwingUtilities.invokeLater { revalidate() }
    }
}

/** Shows [text] with [icon]; [key], quoted by the text, is set in the font of the code. */
internal fun JBLabel.showKeyStatus(icon: Icon?, text: String, key: String? = null) {
    this.icon = icon
    val escaped = StringUtil.escapeXmlEntities(text)
    this.text = when {
        key != null -> "<html>" + escaped.replace(StringUtil.escapeXmlEntities(key), "<code>${StringUtil.escapeXmlEntities(key)}</code>") + "</html>"
        // Only HTML is broken into lines.
        getFontMetrics(font).stringWidth(text) > JBUI.scale(STATUS_WIDTH) -> "<html>$escaped</html>"
        else -> text
    }
    accessibleContext.accessibleName = text
}

/**
 * A value on one line that grows with its text, up to [MAX_VALUE_LINES]: a long translation is read
 * whole, where a text field shows its first words. *Enter* confirms the dialog and *Tab* goes to the
 * next field, as in a text field; *Shift+Enter* breaks the line.
 */
internal fun growingValueField(text: String, locale: String): JBTextArea = JBTextArea(text, 1, VALUE_COLUMNS).apply {
    font = UIUtil.getLabelFont()
    border = null
    lineWrap = true
    wrapStyleWord = true
    accessibleContext.accessibleName = locale
    setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
    setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
    inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), CONFIRM)
    inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), DefaultEditorKit.insertBreakAction)
    actionMap.put(CONFIRM, object : AbstractAction() {
        override fun actionPerformed(e: ActionEvent?) {
            SwingUtilities.getRootPane(this@apply)?.defaultButton?.doClick()
        }
    })
    // Later: the lines are laid out once every listener of the document has run.
    val grow = { SwingUtilities.invokeLater { fitLines() } }
    document.addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) = grow()
    })
    addComponentListener(object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent?) = grow()
    })
}

private fun JBTextArea.fitLines() {
    if (width == 0) return
    // The height of the text itself: `rows` only sets the viewport's.
    val textHeight = ui.getPreferredSize(this).height - insets.top - insets.bottom
    val lines = (textHeight / getFontMetrics(font).height).coerceIn(1, MAX_VALUE_LINES)
    if (lines == rows) return
    rows = lines
    // The scroll pane is a validation root: the row around it has to be told.
    (SwingUtilities.getAncestorOfClass(JBScrollPane::class.java, this)?.parent as? JComponent)?.revalidate()
}

/** Where the files of a key are, said once for all of them. */
internal object LocalePaths {

    private const val PLACEHOLDER = "<language>"

    /**
     * The path the files [byLocale] share — path to locale — with their locale replaced:
     * `public/locales/<language>/cart.json`. The path itself for a single file, and null when they
     * do not follow one pattern: each row then writes its own.
     */
    fun common(byLocale: List<Pair<String, String>>): String? {
        val paths = byLocale.map { (path, _) -> path.trimStart('/') }.distinct()
        if (paths.size <= 1) return paths.singleOrNull()
        return byLocale.map { (path, locale) -> pattern(path.trimStart('/'), locale) }.distinct().singleOrNull()
            ?.takeIf { PLACEHOLDER in it }
    }

    /** [path] with every whole-word [locale] replaced: `en` in `locales/en.json` and `app_en.arb`, not in `content/`. */
    private fun pattern(path: String, locale: String): String {
        val spelling = LocaleSpellings.normalize(locale).split('-').joinToString("[-_]") { Regex.escape(it) }
        return Regex("(?<![A-Za-z0-9])$spelling(?![A-Za-z0-9])", RegexOption.IGNORE_CASE).replace(path, PLACEHOLDER)
    }
}

private const val CONFIRM = "i18n.dialog.confirm"
/** Characters on a line of a comment, which fits next to the labels. */
internal const val COMMENT_LENGTH = 60
private const val SECONDARY_TEXT_STRENGTH = 0.65
private const val STATUS_HEIGHT = 18
/** Narrower than the fields next to the longest labels. */
private const val STATUS_WIDTH = 360
private const val SCROLL_STEP = 16
private const val TITLE_GAP = 8
private const val BODY_WIDTH = 620
private const val MAX_BODY_HEIGHT = 640
private const val MAX_PATH_LENGTH = 60
private const val GROUP_WEIGHT = 0.35
private const val VALUE_COLUMNS = 40
private const val MAX_VALUE_LINES = 8
