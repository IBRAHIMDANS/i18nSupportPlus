package com.ibrahimdans.i18n.plugin.ide.browser

import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads and writes the translations of a key for the running application, where
 * [BrowserLinkPreference.editing] allows it. Only a key the project already has: a page can neither
 * add one nor learn which exist without naming it.
 */
internal object BrowserKeyEditor {

    sealed interface Answer {
        /** The value of each locale of the project, null where it has none; [reference] is the one translated from. */
        data class Values(val values: Map<String, String?>, val reference: String?) : Answer
        data object Written : Answer

        /** The file no longer holds the value the page showed: nothing was written. */
        data object Changed : Answer

        /** A dialog is open in the IDE, or it is indexing: nothing was written, nor will be. */
        data object Busy : Answer
        data object NotFound : Answer

        /** The token is right, but the project lets the page open keys only. */
        data object NotAllowed : Answer
        data object Refused : Answer
    }

    /** The translations of the key asked. Reads the files: never on the EDT. */
    fun read(request: OpenKeyRequest?): Answer = allowed(request) { project, asked ->
        val found = BrowserKeyOpener.find(project, asked) ?: return@allowed Answer.NotFound
        val locales = TranslationDataLoader.discoverLocales(project, found.module)
        Answer.Values((locales + found.values.keys).distinct().associateWith { found.values[it] }, found.reference)
    }

    /**
     * Writes the value asked in its locale, in one command of the IDE's undo, then saves the file: the
     * development server reads the disk. Waits for the IDE: never on the EDT.
     */
    fun write(request: OpenKeyRequest?, waitSeconds: Long = WAIT_SECONDS): Answer = allowed(request) { project, asked ->
        val edit = asked.edit ?: return@allowed Answer.Refused
        val found = BrowserKeyOpener.find(project, asked) ?: return@allowed Answer.NotFound
        // The locale as `read` gave it: a value is never written in one that merely looks like it.
        val locale = asked.locale?.takeIf { it in found.values || it in TranslationDataLoader.discoverLocales(project, found.module) }
            ?: return@allowed Answer.NotFound
        if (found.values[locale] != edit.expected) return@allowed Answer.Changed
        if (edit.value == edit.expected) return@allowed Answer.Written

        writeWithin(
            TimeUnit.SECONDS.toMillis(waitSeconds),
            { ApplicationManager.getApplication().invokeLater(it, ModalityState.nonModal(), project.disposed) },
        ) { if (DumbService.isDumb(project)) Answer.Busy else writeNow(project, found, locale, edit) }
    }

    /**
     * What [write] answers once [post] has run it; [Answer.Busy] when it has not started after
     * [waitMillis], and it then never will. Started, it is waited for: the page is told what happened.
     */
    internal fun writeWithin(waitMillis: Long, post: (Runnable) -> Unit, write: () -> Answer): Answer {
        // Taken by one side only: the write that starts, or the wait that gives up.
        val claimed = AtomicBoolean()
        val written = CompletableFuture<Answer>()
        post(Runnable {
            if (!claimed.compareAndSet(false, true)) return@Runnable
            try {
                written.complete(write())
            } catch (e: Throwable) {
                // The waiting side must not wait for ever.
                written.completeExceptionally(e)
                throw e
            }
        })
        return try {
            written.get(waitMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            if (claimed.compareAndSet(false, true)) Answer.Busy else written.join()
        }
    }

    private fun allowed(request: OpenKeyRequest?, answer: (Project, OpenKeyRequest) -> Answer): Answer {
        val project = BrowserKeyOpener.projectOf(request)
        if (request == null || project == null) return Answer.Refused
        if (!BrowserLinkPreference(project).editing) return Answer.NotAllowed
        // While the IDE indexes, a key the project has would read as absent.
        if (DumbService.isDumb(project)) return Answer.Busy
        return try {
            answer(project, request)
        } catch (_: IndexNotReadyException) {
            Answer.Busy
        }
    }

    private fun writeNow(project: Project, found: BrowserKeyOpener.Found, locale: String, edit: ValueEdit): Answer {
        MachineFill.write(
            project, found.module, mapOf(locale to mapOf(found.key to edit.value)),
            replaced = edit.expected?.let { mapOf(locale to mapOf(found.key to it)) }.orEmpty(),
            command = PluginBundle.message("browser.edit.command"),
        )
        val now = TranslationDataLoader.loadAllTranslations(project, found.module)[found.key]?.get(locale)
        if (now != edit.value) return Answer.Changed
        fileOf(project, found, locale)?.let { file ->
            val documents = FileDocumentManager.getInstance()
            documents.getCachedDocument(file)?.let(documents::saveDocument)
        }
        return Answer.Written
    }

    private fun fileOf(project: Project, found: BrowserKeyOpener.Found, locale: String): VirtualFile? =
        ReadAction.compute<VirtualFile?, RuntimeException> { TableViewModel().locate(project, found.key, locale, found.module)?.first }

    private const val WAIT_SECONDS = 5L
}
