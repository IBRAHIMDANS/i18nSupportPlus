package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.intellij.openapi.project.Project

/**
 * One reading of the translations of [project] — of [moduleConfig] when given — for the views a refresh
 * reloads together: the first to ask reads, on its own thread, and the others wait for what it read.
 *
 * One per refresh, never kept: the next refresh reads again. One shared between threads is not to be asked
 * from a read action: a write would wait for the thread waiting here, and the reading for that write.
 */
class TranslationLoad(private val project: Project, private val moduleConfig: ModuleConfig? = null) {

    /** See [TranslationDataLoader.loadAllTranslations]. */
    val translations: Map<String, Map<String, String>> by lazy { TranslationDataLoader.loadAllTranslations(project, moduleConfig) }

    /** See [TranslationDataLoader.fuzzyTranslations]. */
    val fuzzy: Map<String, Set<String>> by lazy { TranslationDataLoader.fuzzyTranslations(project, moduleConfig) }

    /** See [TranslationDataLoader.discoverLocales]. */
    val locales: List<String> by lazy { TranslationDataLoader.discoverLocales(project, moduleConfig) }
}
