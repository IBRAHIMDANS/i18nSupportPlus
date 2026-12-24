package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import javax.swing.JComponent

/**
 * *Settings | Tools | i18n Support Plus | Machine Translation*.
 *
 * Unlike the main page, which writes as it is typed, this one edits a copy: an opt-in that sends
 * text to a third party is only switched on by *Apply*, and *Cancel* leaves it off. API keys go to
 * the password safe on *Apply*, never into `.idea/`.
 */
class MachineTranslationConfigurable(private val project: Project) : SearchableConfigurable {

    private var working: MachineTranslationSettings.Settings? = null
    private var panel: MachineTranslationPanel? = null

    override fun getId(): String = "preference.i18nPlugin.machineTranslation"

    override fun getDisplayName(): String = PluginBundle.message("settings.translate.title")

    override fun createComponent(): JComponent {
        val copy = MachineTranslationSettings.getInstance(project).copy()
        working = copy
        return MachineTranslationPanel(copy, ::readKey, ::test).also { panel = it }
    }

    override fun isModified(): Boolean =
        working != MachineTranslationSettings.getInstance(project).state || panel?.keys?.isNotEmpty() == true

    override fun apply() {
        val copy = working ?: return
        val settings = MachineTranslationSettings.getInstance(project)
        val typed = panel?.keys.orEmpty().mapNotNull { (id, key) -> copy.engines.firstOrNull { it.id == id }?.let { it.copy() to key } }
        typed.firstOrNull { (engine, key) -> key.isNotEmpty() && originOf(engine.url) == null }?.let { (engine, _) ->
            throw ConfigurationException(PluginBundle.message("settings.translate.key.badUrl", engine.name))
        }
        val entered = copy.engines.filter { engine -> panel?.entered(engine) == true && typed.none { it.first.id == engine.id } }.map { it.copy() }
        val removed = settings.state.engines.map { it.id } - copy.engines.map { it.id }.toSet() - idsInOtherProjects()
        // Detached: the form stays open on `copy`, and what is typed next waits for the next Apply.
        settings.loadState(copy.detached())
        panel?.keys?.clear()
        if (typed.isEmpty() && removed.isEmpty() && entered.isEmpty()) return
        keyStorage.execute {
            removed.forEach { PasswordSafeApiKeys.forgetEngine(it) }
            typed.forEach { (engine, key) -> engine.bindKey(PasswordSafeApiKeys, key) }
            entered.forEach { it.bindAddress(PasswordSafeApiKeys) }
        }
    }

    /** The engines of the other open projects: a copy of the same project shares its ids, hence its keys. */
    private fun idsInOtherProjects(): Set<String> =
        ProjectManager.getInstance().openProjects.filter { it != project && !it.isDisposed }
            .flatMap { MachineTranslationSettings.getInstance(it).state.engines }.mapTo(mutableSetOf()) { it.id }

    override fun disposeUIResources() {
        panel = null
        working = null
    }

    /** Reads a stored key off the EDT, where the password safe refuses to be read. */
    private fun readKey(engine: EngineState, report: (KeyAccess) -> Unit) =
        offEdt(keyStorage, { engine.keyAccess(PasswordSafeApiKeys) }, report)

    /** Translates a sample off the EDT, then reports on it. */
    private fun test(engine: EngineConfig, key: String, report: (String) -> Unit) = offEdt(AppExecutorUtil.getAppExecutorService(), {
        testMessage(HttpTranslationProvider(engine, key, IdeHttpTransport).apply { glossaryWarnings = IdeGlossaryWarning })
    }, report)

    private fun <T> offEdt(executor: Executor, compute: () -> T, report: (T) -> Unit) {
        executor.execute {
            val result = compute()
            ApplicationManager.getApplication().invokeLater({ report(result) }, ModalityState.any())
        }
    }

    companion object {
        /** One task at a time, in order: a key read after *Apply* is the one just written. */
        internal val keyStorage: ExecutorService = AppExecutorUtil.createBoundedApplicationPoolExecutor("i18n API keys", 1)

        /** What *Test* shows: the sample's translation, or why there is none. */
        internal fun testMessage(provider: TranslationProvider): String =
            when (val result = provider.translate(TranslationRequest(listOf("Hello {{name}}"), "en", "fr", "a greeting")).single()) {
                is Translation.Done -> PluginBundle.message("settings.translate.test.done", result.text)
                is Translation.Failed -> result.reason
            }
    }
}
