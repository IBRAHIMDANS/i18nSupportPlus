package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import java.io.File

/**
 * Tells a project already configured that its Nuxt layers hold translations no module covers: the
 * setup wizard proposes them, but a project that is set up never reopens it. One notification per
 * opening; *Add* creates the modules as the wizard does ([WizardChoices.applyTo]), and *Don't ask
 * again* is remembered for the project.
 */
class NuxtLayerStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        if (ApplicationManager.getApplication().isUnitTestMode) return
        val properties = PropertiesComponent.getInstance(project)
        if (properties.getBoolean(DISMISSED)) return
        val missing = missingModules(project)
        if (missing.isEmpty()) return

        NotificationGroupManager.getInstance()
            .getNotificationGroup("i18n Support Plus")
            .createNotification(
                PluginBundle.message("nuxtLayers.notification.title"),
                PluginBundle.message("nuxtLayers.notification.content", missing.size),
                NotificationType.INFORMATION,
            )
            .addAction(NotificationAction.createSimpleExpiring(PluginBundle.message("nuxtLayers.notification.action.add")) {
                if (!project.isDisposed) WizardChoices(layerModules = missing).applyTo(Settings.getInstance(project))
            })
            .addAction(NotificationAction.createSimpleExpiring(PluginBundle.message("nuxtLayers.notification.action.dismiss")) {
                properties.setValue(DISMISSED, true)
            })
            .notify(project)
    }

    companion object {
        private const val DISMISSED = "i18n.nuxtLayers.dismissed"

        /** The modules of the project's Nuxt layers with catalogues that no configured module covers. */
        internal fun missingModules(project: Project): List<ModuleConfig> {
            val base = File(project.basePath ?: return emptyList())
            val configs = VueI18nConfig.NUXT_FILE_NAMES.filter { File(base, it).isFile }
            if (configs.isEmpty()) return emptyList()
            val configured = Settings.getInstance(project).config().modules
            val layers = layersOf(project, base, configs)
            if (layers.isEmpty()) return emptyList()
            val paths = TranslationFileScanner.folderNamesFor(setOf("vue-i18n"))
                .let { TranslationFileScanner.scan(base, it) { ProgressManager.checkCanceled() } }
            return NuxtLayerModules.missing(layers, paths, configured)
        }

        /**
         * The layers as the wizard reads them: the ones `extends` names and the folders under
         * `layers/`, then the ones those extend, each with the catalogues' folder its own `nuxt.config`
         * states, else the module's default.
         */
        private fun layersOf(project: Project, base: File, configs: List<String>): List<WizardPlan.Layer> = runReadAction {
            val auto = File(base, VueI18nConfig.AUTO_LAYERS_DIR).listFiles { file -> file.isDirectory }.orEmpty()
                .map { "${VueI18nConfig.AUTO_LAYERS_DIR}/${it.name}" }.sorted()
            val own = configs.firstNotNullOfOrNull { name -> readConfig(project, base, name) }
            val cache = mutableMapOf<String, Pair<String, VueI18nConfig?>?>()
            fun configOf(folder: String) = cache.getOrPut(folder) {
                VueI18nConfig.NUXT_FILE_NAMES.map { "$folder/$it" }.firstOrNull { File(base, it).isFile }
                    ?.let { name -> name to readConfig(project, base, name) }
            }
            VueI18nConfig.layerFolders(own?.layers.orEmpty() + auto) { configOf(it)?.second?.layers.orEmpty() }
                .mapNotNull { folder ->
                    val (configName, stated) = configOf(folder) ?: (null to null)
                    VueI18nConfig.layerTranslationsRoot(folder, stated) { File(base, it).isDirectory }
                        ?.let { WizardPlan.Layer(it, configName ?: folder) }
                }
        }

        private fun readConfig(project: Project, base: File, name: String): VueI18nConfig? {
            val file: VirtualFile = LocalFileSystem.getInstance().findFileByIoFile(File(base, name)) ?: return null
            val psi = PsiManager.getInstance(project).findFile(file) ?: return null
            return CodeSettingsReader.all().firstNotNullOfOrNull { it.wizardVueConfig(psi, name) { dir -> File(base, dir).isDirectory } }
        }
    }
}
