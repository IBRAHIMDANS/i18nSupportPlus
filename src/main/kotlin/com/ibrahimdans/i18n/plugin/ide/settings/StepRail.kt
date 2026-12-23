package com.ibrahimdans.i18n.plugin.ide.settings

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.JPanel

/**
 * The step rail: every step named at once, the current one picked out.
 *
 * "Step 2 of 3" told the user where they were and nothing about where they were going.
 */
internal class StepRail(private val titles: List<String>) : JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)) {

    private val labels = titles.mapIndexed { index, title ->
        JBLabel("${index + 1}. $title")
    }

    init {
        border = JBUI.Borders.emptyLeft(4)
        labels.forEach { add(it) }
        select(0)
    }

    fun select(index: Int) {
        labels.forEachIndexed { position, label ->
            // Bold and underlined, never greyed: the grey of a disabled label could hardly be read.
            val current = position == index
            label.font = label.font.deriveFont(if (current) Font.BOLD else Font.PLAIN)
            label.border = JBUI.Borders.compound(
                if (current) JBUI.Borders.customLineBottom(UNDERLINE) else JBUI.Borders.emptyBottom(1),
                JBUI.Borders.empty(8, 12)
            )
        }
    }

    private companion object {
        // From the IDE scheme rather than hand-picked RGB, as the stats bar does since #209.
        val UNDERLINE = JBColor.namedColor("TabbedPane.underlineColor", 0x3574F0, 0x3574F0)
    }
}
