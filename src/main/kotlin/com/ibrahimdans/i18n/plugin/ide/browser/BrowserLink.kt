package com.ibrahimdans.i18n.plugin.ide.browser

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import org.jetbrains.annotations.TestOnly
import org.jetbrains.ide.BuiltInServerManager
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Whether the running application of a project may ask the IDE to open a key ([enabled]), and to read
 * and write its translations ([editing], nothing without [enabled]). Both off until asked for, and
 * kept in the workspace file: a project cannot turn it on for those who clone it.
 */
class BrowserLinkPreference(private val project: Project) {

    var enabled: Boolean
        get() = PropertiesComponent.getInstance(project).getBoolean(KEY)
        set(value) = PropertiesComponent.getInstance(project).setValue(KEY, value)

    var editing: Boolean
        get() = PropertiesComponent.getInstance(project).getBoolean(EDIT_KEY)
        set(value) = PropertiesComponent.getInstance(project).setValue(EDIT_KEY, value)

    private companion object {
        const val KEY = "com.ibrahimdans.i18n.openKeyFromBrowser"
        const val EDIT_KEY = "com.ibrahimdans.i18n.editFromBrowser"
    }
}

/**
 * The token a request must carry to open a key of this project. A new one each time the link opens:
 * one read once is worth nothing after the project closes.
 */
@Service(Service.Level.PROJECT)
internal class BrowserLink(private val project: Project) : Disposable {

    private var file = BrowserLinkFile()

    @Volatile
    private var token: String? = null

    /** Opens or closes the link, as [BrowserLinkPreference] says. Waits for the IDE's server: never on the EDT. */
    fun refresh() = refresh { BuiltInServerManager.getInstance().waitForStart().port }

    @Synchronized
    private fun refresh(port: () -> Int) {
        val path = project.basePath ?: return
        if (project.isDisposed || !BrowserLinkPreference(project).enabled) return close()
        if (token != null) return
        val fresh = ByteArray(TOKEN_BYTES).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        try {
            file.write(path, port(), fresh)
            token = fresh
        } catch (e: IOException) {
            LOG.warn("The browser cannot open keys: ${file.of(path)} was not written", e)
        }
    }

    /** Whether [candidate] is this project's token; compared in constant time. */
    fun accepts(candidate: String): Boolean =
        token?.let { MessageDigest.isEqual(it.toByteArray(), candidate.toByteArray()) } == true

    @Synchronized
    private fun close() {
        val held = token ?: return
        token = null
        project.basePath?.let { file.remove(it, held) }
    }

    override fun dispose() = close()

    @TestOnly
    fun refreshForTest(file: BrowserLinkFile, port: Int) {
        this.file = file
        refresh { port }
    }

    companion object {
        private const val TOKEN_BYTES = 32
        private val LOG = logger<BrowserLink>()

        fun getInstance(project: Project): BrowserLink = project.service()
    }
}

/** Opens the link of a project where it is on. */
class BrowserLinkStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (!ApplicationManager.getApplication().isUnitTestMode && BrowserLinkPreference(project).enabled) BrowserLink.getInstance(project).refresh()
    }
}
