package com.ibrahimdans.i18n.plugin.ide.browser

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import java.awt.Frame

/** Answers an [OpenKeyRequest]: finds the project its token belongs to, then the key in its files. */
internal object BrowserKeyOpener {

    /** All a page is told: nothing of the project, nor why a key was not found. [BUSY]: the IDE is indexing. */
    enum class Answer { OPENED, NOT_FOUND, REFUSED, BUSY }

    /** Opens the key asked in the project's window. Reads the translation files: never on the EDT. */
    fun answer(request: OpenKeyRequest?): Answer {
        val project = projectOf(request)
        if (request == null || project == null) return Answer.REFUSED
        // While the IDE indexes, a key the project has would read as absent.
        if (DumbService.isDumb(project)) return Answer.BUSY
        val (file, offset) = try {
            locate(project, request) ?: return Answer.NOT_FOUND
        } catch (_: IndexNotReadyException) {
            return Answer.BUSY
        }
        // Not over a dialog: opening waits for it to close rather than changing the file behind it.
        ApplicationManager.getApplication().invokeLater({
            if (file.isValid) {
                OpenFileDescriptor(project, file, offset).navigate(true)
                bringToFront(project)
            }
        }, ModalityState.nonModal(), project.disposed)
        return Answer.OPENED
    }

    /** The open project whose token [request] carries. */
    fun projectOf(request: OpenKeyRequest?): Project? = request?.let { projectOf(it.token) }

    /** The open project whose token is [token]; none once its link is off. */
    fun projectOf(token: String): Project? =
        ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed && BrowserLink.getInstance(it).accepts(token) }

    /** The browser is in front: the window comes up from behind it, or from the task bar. */
    private fun bringToFront(project: Project) {
        val frame = WindowManager.getInstance().getFrame(project) ?: return
        frame.extendedState = frame.extendedState and Frame.ICONIFIED.inv()
        frame.toFront()
    }

    /** The key asked, as [module]'s table spells it, with its [values] by locale. */
    class Found(val module: ModuleConfig?, val key: String, val values: Map<String, String>, val reference: String?)

    /** The key asked in the files of its application, null when no locale holds it. Never on the EDT. */
    fun find(project: Project, request: OpenKeyRequest): Found? {
        val config = Settings.getInstance(project).config()
        val module = moduleOf(config, project, request.directory)
        val translations = TranslationDataLoader.loadAllTranslations(project, module)
        val (key, values) = spellingsOf(request.namespace, request.key, config).firstNotNullOfOrNull { key -> translations[key]?.let { key to it } } ?: return null
        return Found(module, key, values, ReferenceLocale.of(module, config, values.keys))
    }

    /**
     * Where the key asked is written, in the locale displayed; in the reference locale when that one
     * lacks it — the application then shows the fallback —, else in any locale holding it.
     */
    fun locate(project: Project, request: OpenKeyRequest): Pair<VirtualFile, Int>? {
        val found = find(project, request) ?: return null
        val locale = request.locale?.let { LocaleMatching.pick(it, found.values.keys) ?: LocaleMatching.pick(it.substringBefore('-'), found.values.keys) }
            ?: found.reference
            ?: found.values.keys.firstOrNull() ?: return null
        return ReadAction.compute<Pair<VirtualFile, Int>?, RuntimeException> { TableViewModel().locate(project, found.key, locale, found.module) }
    }

    /** The module holding the application's code; null, the whole project, when none does. */
    fun moduleOf(config: Config, project: Project, directory: String?): ModuleConfig? {
        val inside = ModuleSources.FilePath.of(directory?.replace('\\', '/')?.trimEnd('/')?.plus("/_") ?: return null, project.basePath ?: "")
        return ModuleSources.scopes(config.modules).filterNotNull()
            .firstOrNull { ModuleSources.contains(it, inside) || ModuleSources.holdsCode(it, inside) }
    }

    /** The key as the loaded translations spell it: a default namespace is not written there. */
    fun spellingsOf(namespace: String?, key: String, config: Config): List<String> {
        if (namespace == null) return listOf(key)
        val prefixed = namespace + KeySpelling.NAMESPACE_SEPARATOR + key
        return if (namespace in config.defaultNamespaces()) listOf(key, prefixed) else listOf(prefixed)
    }
}
