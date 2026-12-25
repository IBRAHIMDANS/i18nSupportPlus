package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.DumbAwareAction
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.KeyStroke

private const val SHOW_MENU_ACTION_ID = "ShowPopupMenu"

/**
 * Makes the Menu key run [show] on [component]. Left alone, the platform turns it into a right
 * click at a point it guesses, which moves the selection before the menu opens.
 */
internal fun installShowMenuShortcut(component: JComponent, show: () -> Unit) {
    val shortcuts = ActionManager.getInstance().getAction(SHOW_MENU_ACTION_ID)?.shortcutSet ?: return
    DumbAwareAction.create { show() }.registerCustomShortcutSet(shortcuts, component)
}

/**
 * A menu entry showing [keyCode], the key that does the same without the menu. Shown, not bound: an entry
 * bound to Enter would answer it while the menu is open, whichever entry is highlighted.
 */
internal fun menuItemWithKey(label: String, keyCode: Int): JMenuItem = object : JMenuItem(label) {
    override fun processKeyBinding(ks: KeyStroke, e: KeyEvent, condition: Int, pressed: Boolean): Boolean = false
}.apply { accelerator = KeyStroke.getKeyStroke(keyCode, 0) }
