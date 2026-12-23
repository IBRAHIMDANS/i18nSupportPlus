package com.ibrahimdans.i18n.plugin.ide.dialog

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.TextFieldWithAutoCompletion
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.border.Border

/**
 * The outline of a text field — rounded, blue when it has the focus — around what is not one: a text
 * area in its scroll pane, or an editor field, whose own outline is square. [focused] is the
 * component typed in.
 */
internal class RoundedFieldBorder(private val focused: () -> Boolean) : Border {

    override fun getBorderInsets(c: Component?): Insets = JBInsets.create(OUTER + VERTICAL_PADDING, OUTER + HORIZONTAL_PADDING)

    override fun isBorderOpaque(): Boolean = false

    override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
        val g2 = g.create() as Graphics2D
        try {
            GraphicsUtil.setupAAPainting(g2)
            g2.color = c.parent?.background ?: c.background
            g2.fillRect(x, y, width, height)
            val outer = JBUI.scale(OUTER).toFloat()
            val arc = JBUI.scale(ARC).toFloat()
            val shape = RoundRectangle2D.Float(x + outer, y + outer, width - 2 * outer, height - 2 * outer, arc, arc)
            g2.color = if (c is JBScrollPane) c.viewport.view?.background ?: c.background else c.background
            g2.fill(shape)
            val hasFocus = focused()
            g2.color = if (hasFocus) FOCUSED else IDLE
            g2.stroke = BasicStroke(JBUI.scale(if (hasFocus) 2 else 1).toFloat())
            g2.draw(shape)
        } finally {
            g2.dispose()
        }
    }

    companion object {
        /** Room around the outline, which a text field keeps too. */
        const val OUTER = 3
        private const val ARC = 8
        private const val VERTICAL_PADDING = 5
        private const val HORIZONTAL_PADDING = 7
        private val IDLE = JBColor.namedColor("Component.borderColor", JBColor.border())
        private val FOCUSED: Color get() = JBUI.CurrentTheme.Focus.focusColor()
    }
}

/** Lines [component] up with the text fields of a panel, whose outline is [RoundedFieldBorder.OUTER] inside their bounds. */
internal fun <T : JComponent> T.asTextField(): T = apply {
    putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps(RoundedFieldBorder.OUTER))
}

/** [area] scrolled, in the outline of a text field. */
internal fun fieldPane(area: JBTextArea): JBScrollPane = JBScrollPane(area).apply {
    border = RoundedFieldBorder { area.hasFocus() }
    area.addFocusListener(object : FocusAdapter() {
        override fun focusGained(e: FocusEvent?) = repaint()
        override fun focusLost(e: FocusEvent?) = repaint()
    })
}.asTextField()

/** The field of a key's group, completed from [groups] and outlined as the name next to it. */
internal class GroupField(project: Project, groups: Collection<String>, text: String) :
    TextFieldWithAutoCompletion<String>(project, StringsCompletionProvider(groups, null), true, text) {

    init {
        // An editor brings its scheme's background, darker than a field's.
        background = UIUtil.getTextFieldBackground()
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent?) = repaint()
            override fun focusLost(e: FocusEvent?) = repaint()
        })
    }

    override fun setupBorder(editor: EditorEx) {
        // The editor's own line would be a second outline inside this one.
        editor.setBorder(null)
        border = RoundedFieldBorder { editor.contentComponent.hasFocus() }
    }

    override fun updateBorder(editor: EditorEx) = setupBorder(editor)
}
