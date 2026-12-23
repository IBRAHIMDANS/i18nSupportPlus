package com.ibrahimdans.i18n.plugin.review.ui

import com.ibrahimdans.i18n.plugin.ide.dialog.CheckedRows
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.swing.JComponent

/**
 * *Clean Up Orphan Reviews*: lists the reviews whose key no longer holds a value in their locale —
 * a key renamed or deleted outside the plugin, by hand or by a merge — and deletes them once the
 * person has seen the list. Never on its own: [ReviewMigration.orphans] finds nothing when the
 * translations of a module load empty or fail to load, rather than offer every review for deletion.
 *
 * In the *Tools → i18n* menu, next to *Cleanup Unused Keys*: like it, it covers every module of the
 * project at once, which the tool window — showing one module — does not.
 */
class CleanupReviewsAction : AnAction() {

    /** Orphans found under one module's reviews folder. */
    internal data class Found(val root: VirtualFile, val module: String?, val orphans: List<ReviewMigration.Orphan>)

    /** What the scan found, and the modules whose translations could not be loaded, left alone. */
    internal data class Scan(val found: List<Found>, val skipped: List<String>) {
        val count: Int get() = found.sumOf { it.orphans.size }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        run(project)
    }

    internal companion object {

        private val LOG = Logger.getInstance(CleanupReviewsAction::class.java)

        /**
         * [scan] in the background, then the notification or the preview and the deletion on the EDT.
         * Its job, cancelled with the progress: cancelling the scan opens nothing and deletes nothing.
         */
        fun run(project: Project, scan: (Project) -> Scan = ::scan): Job = PluginCoroutineScope.of(project).launch {
            val title = PluginBundle.message("action.cleanup.reviews.title")
            val found = withBackgroundProgress(project, title, cancellable = true) {
                coroutineToIndicator { scan(project) }
            }
            withContext(Dispatchers.EDT) {
                val skipped = if (found.skipped.isEmpty()) ""
                    else "\n\n" + PluginBundle.message("action.cleanup.reviews.skipped", found.skipped.joinToString(", "))
                if (found.count == 0) {
                    // A notification is HTML: the blank line of the dialog note becomes a <br/>.
                    PluginNotifications.notify(project, PluginBundle.message("action.cleanup.reviews.none") + skipped.replace("\n", "<br/>"), title = title)
                    return@withContext
                }
                val dialog = CleanupReviewsDialog(project, found, skipped)
                if (!dialog.showAndGet()) return@withContext
                val deleted = delete(project, dialog.selected())
                PluginNotifications.notify(project, PluginBundle.message("action.cleanup.reviews.done", deleted), title = title)
            }
        }

        /** The orphan reviews of every module with reviews on. Off the EDT. */
        fun scan(project: Project): Scan {
            val config = Settings.getInstance(project).config()
            val modules: List<ModuleConfig?> = config.modules.ifEmpty { listOf(null) }
            val store = ReviewStore.getInstance(project)
            val found = mutableListOf<Found>()
            val skipped = mutableListOf<String>()
            val seen = mutableSetOf<VirtualFile>()
            for (module in modules) {
                val root = ReviewActions.enabledRoot(project, module) ?: continue
                if (!seen.add(root)) continue
                val locales = ReadAction.compute<List<String>, RuntimeException> {
                    ReviewLocation.directoryOf(root)?.children.orEmpty()
                        .filter { !it.isDirectory && it.extension == "json" }
                        .map { it.nameWithoutExtension }
                }
                val reviews = locales.associateWith { store.reviews(root, it) }.filterValues { it.isNotEmpty() }
                if (reviews.isEmpty()) continue
                val translations = try {
                    TranslationDataLoader.loadAllTranslations(project, module)
                } catch (e: ProcessCanceledException) {
                    throw e
                } catch (e: Exception) {
                    LOG.warn("Clean Up Orphan Reviews: translations of ${module?.name ?: root.path} could not be loaded", e)
                    emptyMap()
                }
                // The guard: an empty load deletes nothing, it is reported instead.
                if (translations.isEmpty()) {
                    skipped += module?.name ?: root.name
                    continue
                }
                val orphans = ReviewMigration.orphans(reviews, translations, config.defaultNamespaces())
                if (orphans.isNotEmpty()) found += Found(root, module?.name, orphans)
            }
            return Scan(found, skipped)
        }

        /**
         * Deletes the reviews of [scan], one command for all of them (one Ctrl+Z restores them).
         * On the EDT. Returns how many were deleted.
         */
        fun delete(project: Project, scan: Scan): Int {
            val store = ReviewStore.getInstance(project)
            var deleted = 0
            WriteCommandAction.writeCommandAction(project)
                .withName(PluginBundle.message("action.cleanup.reviews.command"))
                .withGlobalUndo()
                .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
                .run<RuntimeException> {
                    scan.found.forEach { found ->
                        found.orphans.groupBy { it.locale }.forEach { (locale, orphans) ->
                            val keys = orphans.map { it.key }.toSet()
                            if (store.update(found.root, locale) { reviews -> reviews - keys }) deleted += keys.size
                        }
                    }
                }
            return deleted
        }
    }
}

/**
 * The mandatory preview: every review the cleanup deletes — module, locale, key, state — checked at
 * first. As in *Clean Up Keys with No Reference*, *Cancel* has the focus and answers Enter.
 */
internal class CleanupReviewsDialog(
    project: Project,
    scan: CleanupReviewsAction.Scan,
    private val note: String = "",
) : DialogWrapper(project) {

    private val candidates = scan.found.flatMap { found -> found.orphans.map { found to it } }

    private val rows = CheckedRows(
        listOf(
            PluginBundle.message("action.cleanup.reviews.preview.column.module"),
            PluginBundle.message("action.cleanup.reviews.preview.column.locale"),
            PluginBundle.message("action.cleanup.reviews.preview.column.key"),
            PluginBundle.message("action.cleanup.reviews.preview.column.state")
        ),
        candidates.map { (found, orphan) -> listOf(found.module.orEmpty(), orphan.locale, orphan.key.stored, orphan.review.state.id) },
        accessibleName = PluginBundle.message("action.cleanup.reviews.title"),
        headline = { checked, total -> PluginBundle.message("action.cleanup.reviews.preview.selected", checked, total) },
        onChange = ::refresh,
    )

    init {
        title = PluginBundle.message("action.cleanup.reviews.title")
        // Before init(), which creates the buttons.
        okAction.putValue(DEFAULT_ACTION, null)
        cancelAction.putValue(DEFAULT_ACTION, true)
        init()
        refresh()
    }

    /** What is left to delete: the reviews still checked, under their module. */
    fun selected(): CleanupReviewsAction.Scan = CleanupReviewsAction.Scan(
        rows.checked().map(candidates::get).groupBy({ it.first }, { it.second }).map { (found, orphans) -> found.copy(orphans = orphans) },
        emptyList()
    )

    /** Checks or unchecks every row. */
    fun check(checked: Boolean) = rows.check(checked)

    private fun refresh() {
        val checked = rows.checked().size
        setOKButtonText(PluginBundle.message("action.cleanup.reviews.preview.ok", checked))
        isOKActionEnabled = checked > 0
    }

    override fun getPreferredFocusedComponent(): JComponent? = getButton(cancelAction)

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row { cell(rows.scrollPane(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
        row { comment(PluginBundle.message("action.cleanup.reviews.preview.note") + note.replace("\n", " ")) }
    }

    private companion object {
        const val WIDTH = 720
        const val HEIGHT = 300
    }
}
