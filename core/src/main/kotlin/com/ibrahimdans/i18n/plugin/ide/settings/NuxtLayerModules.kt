package com.ibrahimdans.i18n.plugin.ide.settings

/**
 * The Nuxt layers a configured project does not cover yet: what the setup wizard proposes for a
 * new project ([WizardPlan.Plan.layers]), asked of a project whose modules are already set.
 */
object NuxtLayerModules {

    /**
     * One module per layer of [layers] holding catalogues among [paths] (project-relative translation
     * files) and whose template no module of [configured] resolves yet, as
     * [WizardChoices.applyTo] would skip it.
     */
    fun missing(layers: List<WizardPlan.Layer>, paths: List<String>, configured: List<ModuleConfig>): List<ModuleConfig> {
        val templates = configured.map { ModuleTemplateResolver.combine(it) }.toSet()
        return WizardPlan.of(paths, emptySet(), layers = layers).layers
            .map { it.module }
            .filterNot { ModuleTemplateResolver.combine(it) in templates }
    }
}
