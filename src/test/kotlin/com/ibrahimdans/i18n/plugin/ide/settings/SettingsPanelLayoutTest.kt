package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JTextField

/**
 * What the main settings page holds and in what order, read off the component tree — no frame is
 * shown, so it runs headless, unlike [SettingsPanelTest].
 */
class SettingsPanelLayoutTest {

    private fun rootPanel(settings: Settings = Settings()): Container {
        // Settings.config() resolves the LOCALIZATION extension point when preferredLocalization
        // is empty; outside a platform fixture that lookup throws.
        settings.preferredLocalization = "json"
        return SettingsPanel(settings, mockk(relaxed = true)).getRootPanel()
    }

    private fun descendants(root: Container): List<Component> =
        root.components.flatMap { child -> listOf(child) + ((child as? Container)?.let(::descendants) ?: emptyList()) }

    private fun named(root: Container, name: String): Component? = descendants(root).firstOrNull { it.name == name }

    private fun labels(root: Container): List<String> = descendants(root).mapNotNull { (it as? JLabel)?.text }

    @Test
    fun `the key order and the excluded extensions the file sets are greyed out, the file's values shown`() {
        val settings = Settings().apply { preferredLocalization = "json" }
        val held = mapOf(
            "keyOrder" to KeyOrder.NATURAL.name,
            "extractSorted" to "true",
            "sortKeysAlphabetically" to "true",
            "excludedFileExtensions" to "php",
        )
        val root = SettingsPanel(settings, mockk(relaxed = true), ConfigFileView(held = held)).getRootPanel()

        val keyOrder = named(root, PluginBundle.message("settings.key.order")) as JComboBox<*>
        assertFalse(keyOrder.isEnabled)
        assertEquals(KeyOrder.NATURAL, keyOrder.selectedItem)
        val extensions = named(root, PluginBundle.message("settings.excluded.file.extensions")) as JTextField
        assertFalse(extensions.isEnabled)
        assertEquals("php", extensions.text)
        listOf("settings.extraction.sorted", "settings.sort.keys.alphabetically").forEach { key ->
            val box = named(root, PluginBundle.message(key)) as JCheckBox
            assertFalse(box.isEnabled, "$key is set by the file")
            assertTrue(box.isSelected, "$key shows the file's value")
        }
    }

    @Test
    fun `modules and rules are no longer on the main page`() {
        val root = rootPanel()

        assertEquals(null, named(root, "modules.list"))
        assertFalse(labels(root).contains(PluginBundle.message("settings.modules.label")))
        assertFalse(labels(root).contains(PluginBundle.message("settings.rules.label")))
    }

    @Test
    fun `the partially translated warning sits with the other checks, and the Inspections group is gone`() {
        val labels = labels(rootPanel())

        // The group's title, spelled out: its bundle key went with the group.
        assertFalse(labels.contains("Inspections"))
        val checks = labels.indexOf(PluginBundle.message("settings.group.checks"))
        assertTrue(checks >= 0)
        assertTrue(labels.indexOf(PluginBundle.message("settings.ignored.locales")) > checks)
        assertTrue(labels.indexOf(PluginBundle.message("settings.kept.keys")) > checks)
    }

    @Test
    fun `the setting shared by every project closes the page, under its own title`() {
        val root = rootPanel()
        val labels = labels(root)

        assertTrue(labels.indexOf(PluginBundle.message("settings.group.all.projects")) >
            labels.indexOf(PluginBundle.message("settings.group.setup")))
        assertTrue(named(root, PluginBundle.message("settings.announce.updates")) != null)
    }

    @Test
    fun `the page opens on what a project sets first, and the export comes near its end`() {
        val settings = Settings().apply { preferredLocalization = "json" }
        val root = SettingsPanel(settings, mockk(relaxed = true), ConfigFileView(export = {})).getRootPanel()
        val names = descendants(root).mapNotNull { it.name }
        val order = listOf(
            "settings.folding.preferredLanguage", "settings.translations.root", "settings.default.namespace",
            "settings.folding.enabled", "settings.ignored.locales", "settings.extraction.sorted",
            "settings.namespace.separator", "settings.excluded.directories", "settings.config.file.export", "settings.announce.updates",
        ).map { names.indexOf(PluginBundle.message(it)) }

        assertFalse(-1 in order, "a setting is gone from the page: $order")
        assertEquals(order.sorted(), order)
    }

    @Test
    fun `the button that edits the file stays at the top, beside what the file holds`() {
        val settings = Settings().apply { preferredLocalization = "json" }
        val root = SettingsPanel(settings, mockk(relaxed = true), ConfigFileView(held = mapOf("defaultNs" to "app"), edit = {})).getRootPanel()
        val names = descendants(root).mapNotNull { it.name }

        val edit = names.indexOf(PluginBundle.message("settings.config.file.edit", ProjectConfigFile.PATH))
        assertTrue(edit in 0 until names.indexOf(PluginBundle.message("settings.folding.preferredLanguage")))
    }

    @Test
    fun `the locale fields are lists that can still be typed into`() {
        val root = rootPanel()

        listOf("settings.folding.preferredLanguage", "settings.preview.locale").forEach { key ->
            val field = named(root, PluginBundle.message(key)) as JTextField
            val combo = field.parent as JComboBox<*>
            assertTrue(combo.isEditable, key)
        }
    }

    @Test
    fun `the locales offered are listed without changing the settings`() {
        val settings = Settings().apply { foldingPreferredLanguage = "en"; previewLocale = "" }
        settings.preferredLocalization = "json"
        val page = SettingsPanel(settings, mockk(relaxed = true))
        val root = page.getRootPanel()

        page.offerLocales(listOf("de", "en", "fr"))

        val combo = named(root, PluginBundle.message("settings.preview.locale"))!!.parent as JComboBox<*>
        assertEquals(3, combo.itemCount)
        assertEquals("en", settings.foldingPreferredLanguage)
        assertEquals("", settings.previewLocale)
    }
}
