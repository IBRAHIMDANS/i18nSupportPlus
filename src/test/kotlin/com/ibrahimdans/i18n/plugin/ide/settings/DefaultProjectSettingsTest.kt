package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.project.ProjectManager
import com.intellij.ui.InlineBanner
import com.intellij.util.ui.UIUtil
import org.junit.jupiter.api.Test
import javax.swing.JCheckBox

/** The page opened from *New Projects Setup*, or before a project has the focus: settings, but no files. */
class DefaultProjectSettingsTest : PlatformBaseTest() {

    @Test
    fun testThePageOpensWithoutSearchingForFiles() {
        val project = ProjectManager.getInstance().defaultProject
        assertTrue(project.isDefault)
        val page = Configurable(project)
        try {
            val root = page.createComponent()
            assertTrue(UIUtil.findComponentsOfType(root, InlineBanner::class.java).isEmpty())
            val boxes = UIUtil.findComponentsOfType(root, JCheckBox::class.java).map { it.text }
            assertFalse(PluginBundle.message("settings.browser.open.key") in boxes)
        } finally {
            page.disposeUIResources()
        }
    }
}
