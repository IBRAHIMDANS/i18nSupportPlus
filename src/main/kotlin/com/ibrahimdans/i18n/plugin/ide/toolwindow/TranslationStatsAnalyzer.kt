package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.intellij.openapi.project.Project

/**
 * Analyzes translation coverage per locale of a project: [TranslationDataLoader] reads the flat
 * key -> (locale -> value) map, [TranslationCoverage] computes the statistics from it.
 */
object TranslationStatsAnalyzer {

    /**
     * Analyzes coverage for each locale found in the project (or in a specific module).
     * Returns a list of [LocaleStats] sorted by locale name.
     */
    fun analyze(project: Project, moduleConfig: ModuleConfig? = null): List<LocaleStats> =
        TranslationCoverage.analyze(TranslationDataLoader.translatedValues(TranslationLoad(project, moduleConfig)), Settings.getInstance(project).config()::parentLocale)

    /** The coverage report of the project (or of a specific module), from what [load] reads; see [CoverageReport]. */
    fun report(
        project: Project,
        moduleConfig: ModuleConfig? = null,
        load: TranslationLoad = TranslationLoad(project, moduleConfig),
    ): CoverageReport =
        TranslationCoverage.report(TranslationDataLoader.translatedValues(load), Settings.getInstance(project).config()::parentLocale)
}
