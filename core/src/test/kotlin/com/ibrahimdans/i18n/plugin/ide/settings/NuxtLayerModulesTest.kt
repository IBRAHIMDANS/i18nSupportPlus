package com.ibrahimdans.i18n.plugin.ide.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NuxtLayerModulesTest {

    private val layers = listOf(
        WizardPlan.Layer("layers/base/i18n/locales", "layers/base/nuxt.config.ts"),
        WizardPlan.Layer("layers/shop/locales", "layers/shop"),
        WizardPlan.Layer("layers/empty/locales", "layers/empty"),
    )
    private val paths = listOf(
        "layers/base/i18n/locales/en.json", "layers/base/i18n/locales/fr.json",
        "layers/shop/locales/en.yaml",
    )

    @Test
    fun `a layer with catalogues and no module is missing`() {
        val missing = NuxtLayerModules.missing(layers, paths, emptyList())
        assertEquals(listOf("layers/base/i18n/locales/{lang}.json", "layers/shop/locales/{lang}.yaml"), missing.map { it.pathTemplate })
    }

    @Test
    fun `a layer a module already covers is not missing`() {
        val configured = NuxtLayerModules.missing(layers, paths, emptyList()).take(1)
        val missing = NuxtLayerModules.missing(layers, paths, configured)
        assertEquals(listOf("layers/shop/locales/{lang}.yaml"), missing.map { it.pathTemplate })
    }

    @Test
    fun `nothing is missing when every layer is covered`() {
        val all = NuxtLayerModules.missing(layers, paths, emptyList())
        assertEquals(emptyList<ModuleConfig>(), NuxtLayerModules.missing(layers, paths, all))
    }

    @Test
    fun `nothing is missing without layers`() {
        assertEquals(emptyList<ModuleConfig>(), NuxtLayerModules.missing(emptyList(), paths, emptyList()))
    }

    @Test
    fun `adding the missing modules leaves nothing missing`() {
        var stored = Config()
        val store = object : ConfigStore {
            override fun config(): Config = stored
            override fun setConfig(config: Config) { stored = config }
        }
        WizardChoices(layerModules = NuxtLayerModules.missing(layers, paths, stored.modules)).applyTo(store)
        val updated = stored
        assertEquals(2, updated.modules.size)
        assertEquals(emptyList<ModuleConfig>(), NuxtLayerModules.missing(layers, paths, updated.modules))
    }
}
