package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.icons.CachedImageIcon
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import javax.swing.JPanel
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A wrong icon path in plugin.xml breaks no build: the button only shows up blank in the IDE.
 *
 * The size is read from the file, not from the loaded icon: with the icon loader inactive, as on
 * the CI, every icon is a 1x1 placeholder. Loading it still fails on an unreadable SVG wherever the
 * loader is active, as on a developer's machine.
 */
class ToolWindowToolbarIconsTest : PlatformBaseTest() {

    private val names = listOf("add_translation", "add_namespace", "sync_keys", "count_usages", "check_bundle", "translate")

    @Test
    fun everyIconHasALightAndADarkVariantOf16Pixels() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        names.flatMap { listOf("icons/toolbar/$it.svg", "icons/toolbar/${it}_dark.svg") }.forEach { path ->
            val url = javaClass.classLoader.getResource(path)
            Assertions.assertNotNull(url, "missing $path")
            val svg = url!!.openStream().use { xml.parse(it) }.documentElement
            Assertions.assertEquals("svg", svg.tagName, path)
            Assertions.assertEquals("16x16", "${svg.getAttribute("width")}x${svg.getAttribute("height")}", path)
            val icon = IconLoader.findIcon(url)
            Assertions.assertNotNull(icon, "IconLoader cannot load $path")
            Assertions.assertTrue(icon!!.iconWidth > 0 && icon.iconHeight > 0, "empty icon $path")
        }
    }

    @Test
    fun everyToolbarButtonHasAnIconOfItsOwn() {
        val toolbar = ToolWindowToolbar(project, { null }, {}).create(JPanel())
        val paths = (toolbar.actionGroup as DefaultActionGroup)
            .getChildren(ActionManager.getInstance())
            .mapNotNull { it.templatePresentation.icon }
            // The platform's own icons are stubs in tests, told apart by their text.
            .map { (it as? CachedImageIcon)?.originalPath?.removePrefix("/") ?: it.toString() }
        Assertions.assertEquals(8, paths.size)
        Assertions.assertEquals(paths.size, paths.toSet().size, "two buttons share an icon: $paths")
        Assertions.assertEquals(
            names.map { "icons/toolbar/$it.svg" }.toSet(),
            paths.filter { it.startsWith("icons/toolbar/") }.toSet()
        )
    }

    @Test
    fun `the Translate menu holds the translation actions of the Tools menu`() {
        val manager = ActionManager.getInstance()
        val toolbar = ToolWindowToolbar(project, { null }, {}).create(JPanel())
        val menu = (toolbar.actionGroup as DefaultActionGroup).getChildren(manager).filterIsInstance<DefaultActionGroup>().single()

        Assertions.assertTrue(menu.isPopup)
        Assertions.assertEquals(
            listOf("FillMissingTranslations", "ProofreadTranslations", "AddLanguage", "ImportTranslations", "ExportTranslations"),
            menu.getChildren(manager).filter { it !is Separator }.map { manager.getId(it)?.removePrefix("com.ibrahimdans.i18n.") }
        )
    }

    @Test
    fun `the views are picked by their name`() {
        val toolbar = ToolWindowToolbar(project, { null }, {}).create(JPanel())
        val named = (toolbar.actionGroup as DefaultActionGroup)
            .getChildren(ActionManager.getInstance())
            .map { it.templatePresentation }
            .filter { it.getClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR) == true }
            .map { it.text }

        Assertions.assertEquals(ToolWindowTab.entries.map { it.label() }, named)
    }
}
