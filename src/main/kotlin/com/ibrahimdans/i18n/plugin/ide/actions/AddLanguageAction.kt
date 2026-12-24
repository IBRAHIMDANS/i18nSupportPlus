package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.LocaleNames
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages

/**
 * *Add Language…*: the files of a language the module does not have yet, laid out as its reference
 * locale's and empty, then — with a translation engine configured — *Fill Missing Translations* on that
 * language, with its estimate and its preview. Without one, its keys simply show as missing.
 *
 * The files are those [GeneratePseudoLocaleAction.emptyLocaleFiles] lays out, in the formats that declare an
 * empty file; a file already there is never written over.
 */
class AddLanguageAction : AnAction() {

    /** What a module can be given a language from: its [locales], and the [reference] whose files are mirrored, when one is [creatable]. */
    internal data class Languages(val locales: List<String>, val reference: String?, val creatable: Boolean)

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val scope = chooseModuleScope(project, title()) ?: return
        val languages = reading(project) { languagesOf(project, scope.config) }
        val reference = languages.reference ?: run {
            notify(project, PluginBundle.message("action.add.language.noReference"), NotificationType.WARNING)
            return
        }
        if (!languages.creatable) {
            notify(project, PluginBundle.message("action.add.language.formats", reference), NotificationType.WARNING)
            return
        }
        val locale = Messages.showInputDialog(
            project, PluginBundle.message("action.add.language.prompt", languages.locales.joinToString(", ")), title(), null, "",
            object : InputValidatorEx {
                override fun getErrorText(input: String): String? = if (input.isBlank()) null else refusalOf(input, languages.locales)
                override fun checkInput(input: String): Boolean = input.isNotBlank() && getErrorText(input) == null
                override fun canClose(input: String): Boolean = checkInput(input)
            }
        )?.trim()?.takeIf { it.isNotEmpty() && refusalOf(it, languages.locales) == null } ?: return

        val written = create(project, scope.config, locale)
        if (written.isEmpty()) {
            notify(project, PluginBundle.message("action.add.language.formats", reference), NotificationType.WARNING)
            return
        }
        val files = written.joinToString("<br/>") { it.removePrefix("${project.basePath}/") }
        notify(project, PluginBundle.message("action.add.language.done", locale, files), NotificationType.INFORMATION)
        FillMissingTranslationsAction.machineTranslator(project)?.let { MachineFill.run(project, scope.config, reference, locale, it) }
    }

    internal companion object {

        /** Stands for the language to add when asking whether one can be. */
        private const val ANY_LOCALE = "xx"

        private fun title() = PluginBundle.message("action.add.language.title")

        private fun notify(project: Project, text: String, type: NotificationType) =
            PluginNotifications.notify(project, text, type, title())

        /** Why [input] cannot be added next to [locales] — not a locale code, or one of them, however it is spelled — or null. */
        fun refusalOf(input: String, locales: List<String>): String? {
            val code = input.trim()
            val present = locales.firstOrNull { LocaleSpellings.same(it, code) }
            return when {
                present != null -> PluginBundle.message("action.add.language.present", present)
                !LocaleNames.looksLikeLocale(code) -> PluginBundle.message("action.add.language.notLocale", code)
                else -> null
            }
        }

        /** Needs a read action. */
        fun languagesOf(project: Project, module: ModuleConfig?): Languages {
            val locales = TranslationDataLoader.discoverLocales(project, module)
            return Languages(
                locales, ReferenceLocale.of(module, Settings.getInstance(project).config(), locales),
                creatable = GeneratePseudoLocaleAction.emptyLocaleFiles(project, module, ANY_LOCALE).isNotEmpty(),
            )
        }

        /** Creates [locale]'s files in [module], in one command; the paths written, none when the reference has no file of a format that can be created. */
        fun create(project: Project, module: ModuleConfig?, locale: String): List<String> {
            val files = reading(project) { GeneratePseudoLocaleAction.emptyLocaleFiles(project, module, locale) }
            return GeneratePseudoLocaleAction.write(project, files, PluginBundle.message("action.add.language.command", locale), keepExisting = true)
        }

        /** [read] off the EDT, under a progress shown past a moment: a project's translation files are parsed. */
        private fun <T> reading(project: Project, read: () -> T): T =
            ProgressManager.getInstance().runProcessWithProgressSynchronously<T, RuntimeException>(
                { ReadAction.compute<T, RuntimeException> { read() } }, PluginBundle.message("action.add.language.progress"), false, project
            )
    }
}
