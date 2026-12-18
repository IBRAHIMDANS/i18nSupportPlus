package com.ibrahimdans.i18n.plugin.history.git

import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.history.KeyFreshness
import com.ibrahimdans.i18n.plugin.history.TranslationHistoryLoader
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import kotlinx.coroutines.launch
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * [GitStaleTranslations] on the repository of the project. A question the loader has no result
 * for starts one background, cancellable computation (one per file pair at a time); when it ends,
 * the highlighting restarts and [GitStaleTranslations.READ] tells the table; a project without git, or a file outside a repository, never asks.
 */
class GitStaleTranslationService(private val project: Project) : GitStaleTranslations {

    private val reader = GitCommandHistoryReader(project)
    private val loader = TranslationHistoryLoader(reader, checkCancelled = { ProgressManager.checkCanceled() })
    private val running = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    override fun cachedFreshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>? {
        val files = FilePair.of(reader, translation, reference) ?: return null
        loader.cached(files.root, files.reference, files.translation)?.let { return it }
        if (running.add(translation.path to reference.path)) start(translation, reference, files)
        return null
    }

    override fun freshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness> {
        val files = FilePair.of(reader, translation, reference) ?: return emptyMap()
        return loader.freshness(files.root, files.reference, files.translation)
    }

    override fun contentBefore(file: VirtualFile, epochMillis: Long): String? {
        val path = runCatching { file.toNioPath() }.getOrNull() ?: return null
        val root = reader.rootOf(path) ?: return null
        val relative = root.relativize(path).toString().replace('\\', '/')
        val commit = reader.commitBefore(root, relative, epochMillis) ?: return null
        return reader.contentAt(root, commit, relative)
    }

    private fun start(translation: VirtualFile, reference: VirtualFile, files: FilePair) {
        PluginCoroutineScope.of(project).launch {
            try {
                withBackgroundProgress(project, PluginBundle.message("stale.git.progress"), cancellable = true) {
                    coroutineToIndicator { loader.freshness(files.root, files.reference, files.translation) }
                }
                DaemonCodeAnalyzer.getInstance(project).restart()
                project.messageBus.syncPublisher(GitStaleTranslations.READ).historyRead()
            } finally {
                running.remove(translation.path to reference.path)
            }
        }
    }

    private class FilePair(val root: Path, val reference: String, val translation: String) {
        companion object {
            fun of(reader: GitCommandHistoryReader, translation: VirtualFile, reference: VirtualFile): FilePair? {
                val translationPath = runCatching { translation.toNioPath() }.getOrNull() ?: return null
                val referencePath = runCatching { reference.toNioPath() }.getOrNull() ?: return null
                val root = reader.rootOf(translationPath)?.takeIf { referencePath.startsWith(it) } ?: return null
                return FilePair(root, root.relativize(referencePath).toString().replace('\\', '/'), root.relativize(translationPath).toString().replace('\\', '/'))
            }
        }
    }
}
