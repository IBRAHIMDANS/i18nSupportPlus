package com.ibrahimdans.i18n.plugin.ide.settings

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import java.io.File

/** Reads a Nuxt project's local layers, for the setup wizard and for projects already configured. */
internal object NuxtLayers {

    /**
     * The layers of a Nuxt project: the local ones `extends` names, the folders under `layers/`,
     * which Nuxt registers without being named, and the layers those extend in turn, every level
     * down ([VueI18nConfig.layerFolders]). Each layer's own `nuxt.config`, when it has one, gives
     * the folder of its catalogues, else the module's default.
     */
    fun of(project: Project, base: File, own: VueI18nConfig?): List<WizardPlan.Layer> {
        val auto = File(base, VueI18nConfig.AUTO_LAYERS_DIR).listFiles { file -> file.isDirectory }.orEmpty()
            .map { "${VueI18nConfig.AUTO_LAYERS_DIR}/${it.name}" }.sorted()
        return runReadAction {
            // Each layer's configuration is read once: for the layers it extends, then for its catalogues.
            val configs = mutableMapOf<String, Pair<String, VueI18nConfig?>?>()
            fun configOf(folder: String) = configs.getOrPut(folder) {
                VueI18nConfig.NUXT_FILE_NAMES.map { "$folder/$it" }.firstOrNull { File(base, it).isFile }
                    ?.let { name -> name to config(project, base, name) }
            }
            VueI18nConfig.layerFolders(own?.layers.orEmpty() + auto) { configOf(it)?.second?.layers.orEmpty() }
                .mapNotNull { folder ->
                    val (configName, stated) = configOf(folder) ?: (null to null)
                    VueI18nConfig.layerTranslationsRoot(folder, stated) { File(base, it).isDirectory }
                        ?.let { WizardPlan.Layer(it, configName ?: folder) }
                }
        }
    }

    /** The vue-i18n settings the `nuxt.config` at [name], relative to [base], states. */
    fun config(project: Project, base: File, name: String): VueI18nConfig? {
        val file = LocalFileSystem.getInstance().findFileByIoFile(File(base, name)) ?: return null
        val psi = PsiManager.getInstance(project).findFile(file) ?: return null
        return CodeSettingsReader.all().firstNotNullOfOrNull { it.wizardVueConfig(psi, name) { dir -> File(base, dir).isDirectory } }
    }
}
