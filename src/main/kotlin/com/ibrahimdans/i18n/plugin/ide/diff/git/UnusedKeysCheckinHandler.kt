package com.ibrahimdans.i18n.plugin.ide.diff.git

import com.ibrahimdans.i18n.plugin.ide.actions.CleanupUnusedKeysAction
import com.ibrahimdans.i18n.plugin.ide.actions.Orphan
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.usages.CodeSite
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexer
import com.ibrahimdans.i18n.plugin.ide.usages.PrefixedSite
import com.ibrahimdans.i18n.plugin.ide.usages.TextSite
import com.ibrahimdans.i18n.plugin.tree.ContextKey
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ui.BooleanCommitOption
import com.intellij.openapi.vcs.CheckinProjectPanel
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.CommitContext
import com.intellij.openapi.vcs.checkin.CheckinHandler
import com.intellij.openapi.vcs.checkin.CheckinHandlerFactory
import com.intellij.openapi.vcs.checkin.CommitCheck
import com.intellij.openapi.vcs.checkin.CommitInfo
import com.intellij.openapi.vcs.checkin.CommitProblem
import com.intellij.openapi.vcs.checkin.CommitProblemWithDetails
import com.intellij.openapi.vcs.ui.RefreshableOnComponent
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiFileFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Gives each commit of the project the *Check for translation keys left unused* option. */
class UnusedKeysCheckinHandlerFactory : CheckinHandlerFactory() {
    override fun createHandler(panel: CheckinProjectPanel, commitContext: CommitContext): CheckinHandler =
        UnusedKeysCheckinHandler(panel.project)
}

/**
 * *Check for translation keys left unused*, an option of the commit: when the code it removes was the
 * last to use a key, the commit stops and names the key, with *Review* (the preview of *Clean Up Keys
 * with No Reference*, on these keys alone) and *Commit Anyway*. A key unused before the commit is not
 * its doing, and is not reported.
 *
 * Off by default, remembered per project, like [TranslationCheckinHandler]'s.
 */
class UnusedKeysCheckinHandler(private val project: Project) : CheckinHandler(), CommitCheck {

    override fun getExecutionOrder() = CommitCheck.ExecutionOrder.LATE

    override fun isEnabled(): Boolean = CommitUnusedKeysCheck.isEnabled(project)

    override fun getBeforeCheckinConfigurationPanel(): RefreshableOnComponent =
        BooleanCommitOption.create(
            project, this, true, PluginBundle.message("diff.commit.unused.option"),
            { CommitUnusedKeysCheck.isEnabled(project) },
            { CommitUnusedKeysCheck.setEnabled(project, it) },
        )

    override suspend fun runCheck(commitInfo: CommitInfo): CommitProblem? {
        if (!isEnabled()) return null
        val changes = CommitUnusedKeysCheck.codeChanges(commitInfo.committedChanges)
        if (changes.isEmpty()) return null
        // A before-content comes from the VCS (`git show`): read it off any read action.
        val texts = withContext(Dispatchers.IO) {
            CommitUnusedKeysCheck.refresh(changes)
            changes.mapNotNull { CommitUnusedKeysCheck.beforeOf(it) }
        }
        val sites = smartReadAction(project) { texts.flatMap { (name, text) -> CommitUnusedKeysCheck.sitesOf(project, name, text) } }
        // The usage index takes its own read actions, in steps: never held for the whole count.
        val unused = withContext(Dispatchers.Default) { CommitUnusedKeysCheck.leftUnused(project, sites) }
        return if (unused.isEmpty()) null else UnusedKeysProblem(unused)
    }
}

/** The commit-side half of [UnusedKeysCheckinHandler], without the platform's commit machinery. */
internal object CommitUnusedKeysCheck {

    private const val ENABLED_KEY = "com.ibrahimdans.i18n.commit.checkUnusedKeys"

    fun isEnabled(project: Project): Boolean = PropertiesComponent.getInstance(project).getBoolean(ENABLED_KEY, false)

    fun setEnabled(project: Project, enabled: Boolean) =
        PropertiesComponent.getInstance(project).setValue(ENABLED_KEY, enabled, false)

    /** The changes of [changes] that edit or delete a code file the plugin reads keys from. */
    fun codeChanges(changes: Collection<Change>): List<Change> =
        changes.filter { change -> change.beforeRevision?.file?.let { CodeUsageIndexService.isCodeType(it.fileType) } == true }

    /**
     * Has the IDE read the files of [changes] again. The VCS commits what is on disk: a call removed from a
     * terminal, by an AI agent for instance, still counted as a use until the IDE noticed. Off any read action.
     */
    fun refresh(changes: Collection<Change>) {
        val files = changes.mapNotNull { (it.afterRevision ?: it.beforeRevision)?.file?.virtualFile }
        if (files.isNotEmpty()) VfsUtil.markDirtyAndRefresh(false, false, false, *files.toTypedArray())
    }

    /** The name and the text of [change]'s file before the commit; null when the VCS cannot give it. */
    fun beforeOf(change: Change): Pair<String, String>? {
        val before = change.beforeRevision ?: return null
        return before.content?.let { before.file.name to it }
    }

    /** The keys the file [name] used when it read [text]. Needs a read action, in smart mode. */
    fun sitesOf(project: Project, name: String, text: String): List<CodeSite> {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
        val file = PsiFileFactory.getInstance(project).createFileFromText(name, type, text)
        return CodeUsageIndexer(project, Settings.getInstance(project).config(), emptySet()).sitesOf(file)
    }

    /** The keys [before] — the code as it was — used and that nothing uses now. From a background thread. */
    fun leftUnused(project: Project, before: List<CodeSite>): List<Orphan> {
        if (before.isEmpty()) return emptyList()
        val config = Settings.getInstance(project).config()
        val used = before.filter { it.path.isNotEmpty() }.groupBy { it.path }
        return ModuleSources.scopes(config.modules).flatMap { module ->
            val rows = ReadAction.compute<_, RuntimeException> { TableViewModel().loadRows(project, module) }
            CleanupUnusedKeysAction().unused(project, rows.filter { usedBy(it.key, used, config) }, module)
        }
    }

    /** Whether one of the sites [used], by path, reads [key], itself or as a form of its plural or context. */
    private fun usedBy(key: String, used: Map<List<String>, List<CodeSite>>, config: Config): Boolean {
        val path = KeySpelling.segmentsOf(key, config)
        val group = PluralKey.stripSuffix(path.last(), config.pluralSeparator)
        val namespaces = KeySpelling.namespaceOf(key)?.let(::listOf) ?: config.defaultNamespaces()
        fun sites(name: String) = used[path.dropLast(1) + name].orEmpty().filter { reads(it, namespaces) }
        return setOf(path.last(), group).any { sites(it).isNotEmpty() } ||
            ContextKey.split(group)?.let { (base, value) -> sites(base).any { it is PrefixedSite && ContextKey.reads(it.context, value) } } == true
    }

    /** Whether [site] may read a key of [namespaces]: one it names or its hook declares; any, when nothing says. */
    private fun reads(site: CodeSite, namespaces: List<String>): Boolean {
        val named = when (site) {
            is TextSite -> site.namespace?.let(::listOf) ?: site.declared
            is PrefixedSite -> site.namespaces
            else -> null
        }
        return named.isNullOrEmpty() || named.any { it in namespaces }
    }
}

/** Keys whose last use is removed by the commit. */
internal class UnusedKeysProblem(val unused: List<Orphan>) : CommitProblemWithDetails {

    override val text: String
        get() {
            val keys = unused.map { it.second.key }.distinct().sorted()
            val more = keys.size - KEYS_SHOWN
            val shown = keys.take(KEYS_SHOWN).joinToString(", ")
            return PluginBundle.message("diff.commit.unused.problem", keys.size, if (more > 0) shown + " " + PluginBundle.message("toolwindow.table.delete.orphans.more", more) else shown)
        }

    override val showDetailsAction: String
        get() = PluginBundle.message("diff.commit.check.review")

    override fun showDetails(project: Project) = CleanupUnusedKeysAction().review(project, unused)

    override fun showModalSolution(project: Project, commitInfo: CommitInfo): CheckinHandler.ReturnResult =
        askReview(project, PluginBundle.message("diff.commit.unused.title"))

    private companion object {
        /** How many keys the message names before counting the rest. */
        const val KEYS_SHOWN = 3
    }
}
