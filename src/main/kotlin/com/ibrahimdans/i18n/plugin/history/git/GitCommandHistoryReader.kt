package com.ibrahimdans.i18n.plugin.history.git

import com.ibrahimdans.i18n.plugin.history.GitHistoryReader
import com.ibrahimdans.i18n.plugin.history.RenameLog
import com.ibrahimdans.i18n.plugin.history.commitBeforeArguments
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import git4idea.util.GitFileUtils
import java.nio.file.Path

/** [GitHistoryReader] over Git4Idea's commands, so the IDE's configured `git` is the one that runs. */
class GitCommandHistoryReader(private val project: Project) : GitHistoryReader {

    override fun rootOf(file: Path): Path? =
        GitRepositoryManager.getInstance(project).repositories
            .map { it.root.toNioPath() }
            .filter { file.startsWith(it) }
            .maxByOrNull { it.nameCount }

    override fun head(root: Path): String? = repository(root)?.currentRevision

    override fun isShallow(root: Path): Boolean {
        val repository = repository(root) ?: return false
        val handler = GitLineHandler(project, repository.root, GitCommand.REV_PARSE)
        handler.addParameters("--is-shallow-repository")
        val result = Git.getInstance().runCommand(handler)
        return result.success() && result.output.firstOrNull()?.trim() == "true"
    }

    override fun commits(root: Path, paths: List<String>, limit: Int): List<String> {
        val repository = repository(root) ?: return emptyList()
        val handler = GitLineHandler(project, repository.root, GitCommand.LOG)
        handler.addParameters("--format=%H", "-n", limit.toString(), "--")
        handler.addParameters(paths)
        val result = Git.getInstance().runCommand(handler)
        return if (result.success()) result.output.map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
    }

    override fun previousPaths(root: Path, path: String, limit: Int): List<String> {
        val repository = repository(root) ?: return emptyList()
        val handler = GitLineHandler(project, repository.root, GitCommand.LOG)
        handler.addParameters("--follow", "--name-status", "--format=", "-n", limit.toString(), "--", path)
        val result = Git.getInstance().runCommand(handler)
        return if (result.success()) RenameLog.previousPaths(path, result.output) else emptyList()
    }

    override fun contentAt(root: Path, commit: String, path: String): String? {
        val repository = repository(root) ?: return null
        return try {
            String(GitFileUtils.getFileContent(project, repository.root, commit, path), Charsets.UTF_8)
        } catch (e: VcsException) {
            null // the file did not exist at that commit
        }
    }

    override fun commitBefore(root: Path, path: String, epochMillis: Long): String? {
        val repository = repository(root) ?: return null
        val handler = GitLineHandler(project, repository.root, GitCommand.LOG)
        handler.addParameters(commitBeforeArguments(path, epochMillis).drop(1))
        val result = Git.getInstance().runCommand(handler)
        return if (result.success()) result.output.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } else null
    }

    private fun repository(root: Path): GitRepository? =
        GitRepositoryManager.getInstance(project).repositories.firstOrNull { it.root.toNioPath() == root }
}
