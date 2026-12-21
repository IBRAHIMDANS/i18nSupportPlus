package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.check.BundleImportPlan
import com.ibrahimdans.i18n.plugin.check.BundleReport
import com.ibrahimdans.i18n.plugin.check.TranslationBundle
import com.ibrahimdans.i18n.plugin.check.TranslationBundleCheck
import com.ibrahimdans.i18n.plugin.check.TranslationBundleImport
import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.CommonBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.ui.Messages
import com.intellij.platform.ide.progress.withBackgroundProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path

/**
 * *Check Translation Bundle…*: a folder or a zip exported by a translation platform, checked against
 * the project before it is imported ([TranslationBundleCheck]). Checking writes nothing in the project;
 * the report, a tab of the I18n tool window, offers to import what is sound ([BundleReportPanel]). Waits for the indexes: the keys
 * the code uses are searched.
 */
class CheckTranslationBundleAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null && !DumbService.isDumb(project)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val title = PluginBundle.message("action.bundle.title")
        val scope = chooseModuleScope(project, title) ?: return
        val descriptor = FileChooserDescriptor(true, true, true, true, false, false)
            .withFileFilter { it.extension?.lowercase() == "zip" }
            .withTitle(PluginBundle.message("action.bundle.chooser.title"))
        val path = FileChooser.chooseFile(descriptor, project, null)?.toNioPath() ?: return

        PluginCoroutineScope.of(project).launch {
            var error: String? = null
            val checked = withBackgroundProgress(project, PluginBundle.message("action.bundle.progress"), cancellable = true) {
                coroutineToIndicator {
                    try {
                        check(project, scope.config, path)
                            ?: null.also { error = PluginBundle.message("action.bundle.noReference") }
                    } catch (ex: IOException) {
                        null.also { error = PluginBundle.message("action.bundle.error.read", ex.message.orEmpty()) }
                    } catch (ex: IllegalArgumentException) {
                        null.also { error = PluginBundle.message("action.bundle.error.read", ex.message.orEmpty()) }
                    }
                }
            }
            withContext(Dispatchers.EDT) {
                when {
                    checked == null -> Messages.showErrorDialog(project, error.orEmpty(), title)
                    checked.report.locales.isEmpty() -> Messages.showInfoMessage(project, PluginBundle.message("action.bundle.noFile"), title)
                    // Every key unknown: an export of another project, or of another module, rather than 700 problems to read.
                    checked.sharedKeys == 0 && Messages.showYesNoDialog(
                        project, PluginBundle.message("action.bundle.noSharedKey", checked.exportedKeys), title,
                        PluginBundle.message("action.bundle.showAnyway"), CommonBundle.getCancelButtonText(), Messages.getWarningIcon(),
                    ) != Messages.YES -> Unit
                    else -> BundleReportContent.show(project, path, checked, scope)
                }
            }
        }
    }

    internal companion object {
        private val LOG = Logger.getInstance(CheckTranslationBundleAction::class.java)

        /** The export at [path], checked for [module]; null when the project has no reference locale. Off the EDT, outside a read action. */
        fun check(project: Project, module: ModuleConfig?, path: Path): CheckedBundle? {
            val started = System.nanoTime()
            fun elapsed() = (System.nanoTime() - started) / 1_000_000
            val config = Settings.getInstance(project).config()
            val translations = TranslationDataLoader.loadAllTranslations(project, module)
            val loaded = elapsed()
            val locales = translations.values.flatMap { it.keys }.distinct()
            val reference = ReferenceLocale.of(module, config, locales) ?: return null
            val bundle = TranslationBundle.read(path, config, translations.keys.mapNotNullTo(HashSet(), KeySpelling::namespaceOf))
                .attachedTo(translations.keys)
            val read = elapsed()
            val index = IdeKeyUsageIndex(project, module)
            val aliases = config.localeAliasMap()
            val report = TranslationBundleCheck.run(
                bundle, translations, reference,
                usedByCode = { keys -> index.usageCounts(keys).filterValues { it > 0 }.keys + index.dynamicallyReached(keys) },
                pluralLocale = { aliases[it] ?: it },
            )
            val importable = TranslationBundleImport.plan(bundle, translations, report)
            val checked = CheckedBundle(
                report, importable,
                exportedKeys = bundle.translations.size, sharedKeys = bundle.translations.keys.count { it in translations },
                conflicts = BundleConflicts.find(project, module, importable, bundle.exportedAt),
            )
            LOG.info(
                "Check Translation Bundle: ${translations.size} project keys loaded in $loaded ms, ${bundle.translations.size} exported keys " +
                    "read in ${read - loaded} ms, ${report.problems.size} problems and ${checked.importable.size} values to import (${checked.conflicts.size} changed since the export) " +
                    "in ${elapsed() - read} ms",
            )
            return checked
        }
    }
}

/**
 * What checking an export gives: the [report], the [importable] values it finds nothing to say about, and how many of
 * its [exportedKeys] the project has ([sharedKeys]): none, and the export was made for another project. [conflicts] are
 * the values the project changed after the export ([BundleConflicts]).
 */
internal class CheckedBundle(
    val report: BundleReport,
    val importable: BundleImportPlan,
    val exportedKeys: Int,
    val sharedKeys: Int,
    val conflicts: Map<Pair<String, String>, String> = emptyMap(),
)
