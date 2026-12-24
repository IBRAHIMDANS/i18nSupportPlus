package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JTextField

/** The page stays open after *Apply*: what is typed next is a change of its own. */
internal class MachineTranslationApplyTest : PlatformBaseTest() {

    private val settings get() = MachineTranslationSettings.getInstance(project)

    private fun find(root: Component, name: String): Component? =
        if (root.name == name) root else (root as? Container)?.components?.firstNotNullOfOrNull { find(it, name) }

    @Test
    fun `what is typed after Apply waits for the next Apply, and is kept by it`() {
        settings.loadState(MachineTranslationSettings.Settings(true, mutableListOf(EngineState.of(TranslationEngines.preset("deepl")!!))))
        val page = MachineTranslationConfigurable(project)
        try {
            val panel = page.createComponent() as MachineTranslationPanel
            val name = find(panel, PluginBundle.message("settings.translate.name")) as JTextField
            name.text = "First"
            page.apply()
            Assertions.assertFalse(page.isModified)

            name.text = "Second"
            panel.glossaryArea.text = "Acme"

            Assertions.assertTrue(page.isModified)
            Assertions.assertEquals("First", settings.state.engines.single().name)
            Assertions.assertTrue(settings.state.glossary.isEmpty(), "not applied yet")
            page.apply()
            Assertions.assertEquals("Second", settings.state.engines.single().name)
            Assertions.assertEquals(listOf(GlossaryTerm("Acme")), settings.state.glossary)
        } finally {
            page.disposeUIResources()
            settings.loadState(MachineTranslationSettings.Settings())
        }
    }
}
