package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.options.ConfigurationException
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JTextField

/** What *Apply* does with the API keys, in the password safe of the test IDE. */
internal class MachineTranslationConfigurableTest : PlatformBaseTest() {

    private val settings get() = MachineTranslationSettings.getInstance(project)
    private val deepl = EngineState.of(TranslationEngines.preset("deepl")!!)

    private fun find(root: Component, name: String): Component? =
        if (root.name == name) root else (root as? Container)?.components?.firstNotNullOfOrNull { find(it, name) }

    /** After the writes of *Apply*, on their thread: the password safe is not read on the EDT. */
    private fun <T> stored(read: () -> T): T = MachineTranslationConfigurable.keyStorage.submit(Callable(read)).get(30, TimeUnit.SECONDS)

    private fun access(engine: EngineState) = stored { engine.keyAccess(PasswordSafeApiKeys) }

    private fun withPage(act: (MachineTranslationConfigurable, MachineTranslationPanel) -> Unit) {
        settings.loadState(MachineTranslationSettings.Settings(true, mutableListOf(deepl.copy())))
        val page = MachineTranslationConfigurable(project)
        try {
            act(page, page.createComponent() as MachineTranslationPanel)
        } finally {
            page.disposeUIResources()
            settings.loadState(MachineTranslationSettings.Settings())
            stored { PasswordSafeApiKeys.forgetEngine(deepl.id) }
        }
    }

    @Test
    fun `a key applied is kept for its address, and removed with its engine`() = withPage { page, panel ->
        panel.keyField.text = "secret"
        page.apply()

        Assertions.assertEquals("secret", (access(deepl) as KeyAccess.Granted).key)
        Assertions.assertTrue(access(deepl.copy(url = "https://evil.example/v2/translate")) is KeyAccess.Withheld)

        (find(panel, "translate.remove") as JButton).doClick()
        page.apply()

        Assertions.assertTrue(settings.state.engines.isEmpty())
        Assertions.assertEquals("", (access(deepl) as KeyAccess.Granted).key)
        Assertions.assertEquals("", (access(deepl.copy(url = "https://evil.example/v2/translate")) as KeyAccess.Withheld).key, "no key is left to withhold")
    }

    @Test
    fun `an address typed is confirmed by Apply, one the project's file brought is not`() = withPage { page, panel ->
        val gateway = deepl.copy(url = "https://gateway.example/v2/translate")
        (find(panel, PluginBundle.message("settings.translate.url")) as JTextField).text = gateway.url
        page.apply()
        Assertions.assertTrue(access(gateway) is KeyAccess.Granted)

        val moved = deepl.copy(url = "https://evil.example/v2/translate")
        settings.loadState(MachineTranslationSettings.Settings(true, mutableListOf(moved.copy())))
        val reopened = MachineTranslationConfigurable(project)
        try {
            val form = reopened.createComponent() as MachineTranslationPanel
            (find(form, PluginBundle.message("settings.translate.name")) as JTextField).text = "Renamed"
            reopened.apply()
            Assertions.assertTrue(access(moved) is KeyAccess.Withheld)
        } finally {
            reopened.disposeUIResources()
        }
    }

    @Test
    fun `a key cannot be saved for a URL without a host`() = withPage { page, panel ->
        (find(panel, PluginBundle.message("settings.translate.url")) as JTextField).text = "https://{target}/translate"
        panel.keyField.text = "secret"

        Assertions.assertThrows(ConfigurationException::class.java) { page.apply() }
        Assertions.assertEquals(deepl.url, settings.state.engines.single().url)
    }
}
