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
            val own = runReadAction { configs.firstNotNullOfOrNull { NuxtLayers.config(project, base, it) } }
            val layers = NuxtLayers.of(project, base, own)
            if (layers.isEmpty()) return emptyList()
            val paths = TranslationFileScanner.folderNamesFor(setOf("vue-i18n"))
                .let { TranslationFileScanner.scan(base, it) { ProgressManager.checkCanceled() } }
            return NuxtLayerModules.missing(layers, paths, configured)
        }
    }
}
