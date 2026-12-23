package com.ibrahimdans.i18n.plugin.ide.diff.git

import com.ibrahimdans.i18n.plugin.ide.diff.LocalTranslationChanges
import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChanges
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import git4idea.GitUtil
import git4idea.changes.GitChangeUtils
import git4idea.history.GitHistoryUtils
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager

/**
 * The translations the working tree changes against a branch: everything a branch adds to its
 * base, committed or not — what *Show Translation Changes* no longer sees once it is committed.
 *
 * Declared in `gitConfig.xml` only, so nothing of Git4Idea is loaded without the Git plugin.
 */
object BranchTranslationChanges {

    /**
     * The branches to compare with, one name per branch however many repositories hold it, local
     * ones and remote ones (`origin/main`) alike.
     */
    fun branchNames(project: Project): List<String> =
        GitRepositoryManager.getInstance(project).repositories.flatMap(::namesOf).distinct().sorted()

    /**
     * The branch offered first: the main line a branch is usually compared with, before the
     * current branch's own upstream — which only holds what was not pushed yet.
     */
    fun defaultBase(names: List<String>, tracked: String?): String? =
        PREFERRED_BASES.firstOrNull { it in names } ?: tracked?.takeIf { it in names } ?: names.firstOrNull()

    /** The upstream of the current branch of the first repository, as [branchNames] spells it. */
    fun trackedBranch(project: Project): String? {
        val repository = GitRepositoryManager.getInstance(project).repositories.firstOrNull() ?: return null
        return repository.currentBranch?.findTrackedBranch(repository)?.nameForLocalOperations
    }

    /**
     * The translation changes of the working tree since it left [branch], in every repository holding
     * it: what [branch] itself changed since is not a change of the working tree. Runs `git`: call it off the EDT and outside any read action, which it takes itself.
     */
    fun collect(project: Project, branch: String): TranslationChanges {
        val changes = GitRepositoryManager.getInstance(project).repositories
            .filter { branch in namesOf(it) }
            .flatMap { GitChangeUtils.getDiffWithWorkingTree(it, startOf(project, it.root, branch), false).orEmpty() }
        val loaded = LocalTranslationChanges.withTextsBefore(project, changes)
        return ReadAction.compute<TranslationChanges, RuntimeException> { LocalTranslationChanges.collect(project, loaded) }
    }

    /** The commit the repository at [root] left [branch] at, or [branch] when they share none, as in a shallow clone. */
    internal fun startOf(project: Project, root: VirtualFile, branch: String): String =
        try {
            GitHistoryUtils.getMergeBase(project, root, GitUtil.HEAD, branch)?.rev
        } catch (_: VcsException) {
            null
        } ?: branch

    private val PREFERRED_BASES = listOf("origin/main", "origin/master", "origin/develop", "main", "master", "develop")

    private fun namesOf(repository: GitRepository): List<String> =
        repository.branches.localBranches.map { it.name } + repository.branches.remoteBranches.map { it.nameForLocalOperations }
}
