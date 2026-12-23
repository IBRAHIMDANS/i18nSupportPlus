package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.DumbAwareAction
import javax.swing.JComponent

private const val SHOW_MENU_ACTION_ID = "ShowPopupMenu"

/**
 * Makes the Menu key run [show] on [component]. Left alone, the platform turns it into a right
 * click at a point it guesses, which moves the selection before the menu opens.
 */
internal fun installShowMenuShortcut(component: JComponent, show: () -> Unit) {
    val shortcuts = ActionManager.getInstance().getAction(SHOW_MENU_ACTION_ID)?.shortcutSet ?: return
    DumbAwareAction.create { show() }.registerCustomShortcutSet(shortcuts, component)
}
