package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.util.IconLoader
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import javax.swing.JPanel
import javax.xml.parsers.DocumentBuilderFactory

/** A wrong icon path in plugin.xml breaks no build: the button only shows up blank in the IDE. */
class ToolWindowToolbarIconsTest : PlatformBaseTest() {

    private val names = listOf("add_translation", "add_namespace", "sync_keys", "count_usages", "check_bundle")

    @Test
    fun everyIconHasAReadableLightAndDarkVariant() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        names.flatMap { listOf("icons/toolbar/$it.svg", "icons/toolbar/${it}_dark.svg") }.forEach { path ->
            val url = javaClass.classLoader.getResource(path)
            Assertions.assertNotNull(url, "missing $path")
            Assertions.assertEquals("svg", url!!.openStream().use { xml.parse(it) }.documentElement.tagName, path)
            Assertions.assertEquals(16, IconLoader.findIcon(url)?.iconWidth, path)
        }
    }

    @Test
    fun everyToolbarButtonHasAnIconOfItsOwn() {
        val toolbar = ToolWindowToolbar(project, { null }, {}).create(JPanel())
        val icons = (toolbar.actionGroup as DefaultActionGroup)
            .getChildren(ActionManager.getInstance())
            .mapNotNull { it.templatePresentation.icon }
        Assertions.assertEquals(7, icons.size)
        icons.forEach { Assertions.assertEquals(16, it.iconWidth, it.toString()) }
        Assertions.assertEquals(icons.size, icons.toSet().size, "two buttons share an icon: $icons")
    }
}
