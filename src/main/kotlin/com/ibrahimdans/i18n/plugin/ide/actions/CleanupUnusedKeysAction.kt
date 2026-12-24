package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.dialog.CheckedRows
import com.ibrahimdans.i18n.plugin.ide.settings.Configurable
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationRow
import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JTable

/**
 * Scans the whole project for translation keys with no code usage and deletes
 * the selected ones from every locale file, in a single command
 * (one undo step for the entire cleanup).
 *
 * A key is only proposed for deletion when the scan behind the Table View's
 * "Scan Orphans" leaves it at zero — which covers both the text search for the
 * key itself and the guard against keys built at runtime, `t(`role.${'$'}{x}`)`,
 * that no search for a name can find. Better to keep a dead key than delete a
 * live one.
 *
 * That guard used to live here, as a second signal: no PSI reference on the key's
 * property or any of its ancestors. It never protected anything — the reference a
 * template literal carries resolves onto the property's *key literal*, while
 * `ReferencesSearch` on the property compares against the property itself, so the
 * answer was always "no reference". It is now [DynamicKeyUsages], asked once by the
 * scan, so the preview and the table agree on the same set of orphans.
 *
 * In a monorepo (two modules or more), the scan runs module by module: a key is an orphan of a
 * module when that module's code does not use it, whatever another module's code does, and it is
 * deleted from that module's files only.
 */
class CleanupUnusedKeysAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        cleanUp(project)
    }

    /**
     * Counts the usages of every key in the background, then says how many have none in a
     * notification, whose action opens the preview ([review]). Never the preview itself: the count
     * takes tens of seconds, and a dialog opening over whatever the user is typing in by then took
     * the next key press as its confirmation. Returns the job running it, launched in the project's
     * [PluginCoroutineScope] and cancelled with the progress.
     */
    internal fun cleanUp(project: Project): Job = PluginCoroutineScope.of(project).launch {
        LOG.info("Clean Up Keys with No Reference: started")
        val stamp = stampOf(project)
        val orphans = withBackgroundProgress(project, PluginBundle.message("action.cleanup.progress.title"), cancellable = true) {
            coroutineToIndicator { indicator ->
                indicator.text = PluginBundle.message("action.cleanup.progress.loading")
                orphans(project) { rows ->
                    indicator.text = PluginBundle.message("action.cleanup.progress.counting", rows)
                }
            }
        }
        LOG.info("Clean Up Keys with No Reference: ${orphans.size} keys with no reference found")
        if (orphans.isEmpty()) {
            notifyNone(project)
        } else {
            offer(project, orphans, stamp)
        }
    }

    /** The notification that opens the preview of [orphans], once the user asks for it. */
    private fun offer(project: Project, orphans: List<Orphan>, stamp: Any) {
        PluginNotifications.notify(
            project,
            PluginBundle.message("action.cleanup.found", orphans.size),
            title = PluginBundle.message("action.cleanup.title"),
            group = PluginNotifications.STICKY,
            actions = arrayOf(
                NotificationAction.createSimpleExpiring(PluginBundle.message("action.cleanup.review")) { review(project, orphans, stamp) }
            )
        )
    }

    /** Opens the preview of [orphans], just counted, and deletes the keys kept checked. */
    internal fun review(project: Project, orphans: List<Orphan>) = review(project, orphans, stampOf(project))

    /**
     * Opens the preview of [orphans], counted at [stamp], and deletes the keys kept checked. The
     * notification may be clicked long after the count: when the project changed since, the keys are
     * counted again first, so that one used meanwhile is not offered.
     */
    private fun review(project: Project, orphans: List<Orphan>, stamp: Any) {
        val now = stampOf(project)
        val current = if (now == stamp) orphans else recounted(project, orphans) ?: return
        if (current.isEmpty()) {
            notifyNone(project)
            return
        }
        val dialog = CleanupPreviewDialog(project, candidates(project, current))
        if (dialog.showAndGet()) {
            delete(project, dialog.selected().map { it.orphan })
        } else if (dialog.settingsRequested) {
            // Offered again rather than reopened: the settings may be a window that does not block.
            offer(project, current, now)
            ShowSettingsUtil.getInstance().showSettingsDialog(project, Configurable::class.java)
        }
    }

    /**
     * Deletes [selected] in one command around each module's own: a single undo restores them all. The keys
     * of a format without deletion are left, and told apart, as are those another key refers to the anchor of,
     * and those the default file of their resource bundle still holds.
     */
    internal fun delete(project: Project, selected: List<Orphan>) {
        var entries = 0
        var deleted = 0
        val left = mutableListOf<List<String>>()
        val anchored = mutableListOf<Pair<String, List<String>>>()
        val fallbacks = mutableMapOf<String, List<String>>()
        CommandProcessor.getInstance().executeCommand(project, {
            selected.groupBy({ it.first }, { it.second.key }).forEach { (module, keys) ->
                val deletion = TranslationKeyDeletion.delete(project, keys, module)
                entries += deletion.entries
                deleted += deletion.deleted.size
                left += deletion.left.values
                anchored += deletion.anchored.toList()
                fallbacks += deletion.fallbacks
            }
        }, PluginBundle.message("action.cleanup.command"), null)
        LOG.info("Clean Up Keys with No Reference: $deleted keys deleted, $entries locale entries, ${left.size + anchored.size} keys left")
        if (deleted > 0) {
            PluginNotifications.notify(
                project,
                PluginBundle.message("action.cleanup.done", deleted, entries),
                title = PluginBundle.message("action.cleanup.title")
            )
        }
        if (anchored.isNotEmpty()) {
            PluginNotifications.notify(
                project,
                TranslationKeyDeletion.anchoredMessage(anchored.map { it.first }, anchored.flatMap { it.second }),
                NotificationType.WARNING,
                PluginBundle.message("action.cleanup.title")
            )
        }
        if (fallbacks.isNotEmpty()) {
            PluginNotifications.notify(
                project,
                TranslationKeyDeletion.fallbackMessage(fallbacks).replace("\n", "<br/>"),
                NotificationType.WARNING,
                PluginBundle.message("action.cleanup.title")
            )
        }
        if (left.isNotEmpty()) {
            PluginNotifications.notify(
                project,
                PluginBundle.message("action.cleanup.left", left.size, left.flatten().distinct().sorted().joinToString()),
                NotificationType.WARNING,
                PluginBundle.message("action.cleanup.title")
            )
        }
    }

    private fun notifyNone(project: Project) {
        PluginNotifications.notify(project, PluginBundle.message("action.cleanup.none"), title = PluginBundle.message("action.cleanup.title"))
    }

    /** What a count depends on: the code, the translations and the settings (the kept keys). */
    private fun stampOf(project: Project): Any =
        PsiModificationTracker.getInstance(project).modificationCount to Settings.getInstance(project).config()

    /** [stillOrphans] under a modal progress; null when the user cancels it. */
    private fun recounted(project: Project, orphans: List<Orphan>): List<Orphan>? = try {
        ProgressManager.getInstance().runProcessWithProgressSynchronously<List<Orphan>, RuntimeException>(
            { stillOrphans(project, orphans) }, PluginBundle.message("action.cleanup.progress.title"), true, project
        )
    } catch (_: ProcessCanceledException) {
        null
    }

    /** One preview row per orphan; a key orphaned in several modules is told apart by its module. */
    internal fun candidates(project: Project, orphans: List<Orphan>): List<CleanupCandidate> {
        val config = Settings.getInstance(project).config()
        return orphans.map { orphan ->
            val (module, row) = orphan
            val reference = ReferenceLocale.of(module, config, row.values.keys)
            CleanupCandidate(
                orphan,
                label = if (module == null) row.key else "${row.key} — ${module.name}",
                reference = reference?.let(row.values::get).orEmpty(),
                locales = row.values.keys.sortedBy { it != reference }
            )
        }.sortedBy { it.label }
    }

    // ── Detection (read actions) ──────────────────────────────────────────────

    /**
     * The keys no code uses, each with the module it was scanned in: every module with a root
     * directory in a monorepo, the whole project (a null module) otherwise. [counting] is told how
     * many rows are about to be counted.
     */
    internal fun orphans(
        project: Project,
        viewModel: TableViewModel = TableViewModel(),
        counting: (Int) -> Unit = {},
    ): List<Orphan> {
        return ModuleSources.scopes(Settings.getInstance(project).config().modules).flatMap { module ->
            val rows = viewModel.loadRows(project, module)
            counting(rows.size)
            unused(project, rows, module)
        }
    }

    /** Those of [orphans] that still exist and that no code uses, their values read again. */
    internal fun stillOrphans(project: Project, orphans: List<Orphan>): List<Orphan> =
        orphans.groupBy({ it.first }, { it.second.key }).flatMap { (module, keys) ->
            val wanted = keys.toSet()
            unused(project, TableViewModel().loadRows(project, module).filter { it.key in wanted }, module)
        }

    /** The keys of [rows], in [module], no code uses. */
    internal fun unused(project: Project, rows: List<TranslationRow>, module: ModuleConfig?): List<Orphan> =
        KeyUsageCounts.count(project, rows, module).filter { it.usageCount == 0 }.map { module to it }

    private companion object {
        val LOG = Logger.getInstance(CleanupUnusedKeysAction::class.java)
    }
}

/** A key no code uses, with the module it was scanned in (null: the whole project). */
internal typealias Orphan = Pair<ModuleConfig?, TranslationRow>

/** A row of the preview: the [reference] value tells what the key is, [locales] what the deletion touches. */
internal class CleanupCandidate(val orphan: Orphan, val label: String, val reference: String, val locales: List<String>)

/**
 * Mandatory preview: one row per orphan key, checked by default, with its reference value and the
 * locales it is deleted from. Unchecking a row keeps the key.
 *
 * *Cancel* has the focus and answers Enter: a deletion is never what a stray key press does.
 */
internal class CleanupPreviewDialog(
    project: Project,
    private val candidates: List<CleanupCandidate>,
) : DialogWrapper(project) {

    /** True when the dialog was closed to open the settings, where a key can be kept for good. */
    var settingsRequested = false
        private set

    private val rows = CheckedRows(
        listOf(
            PluginBundle.message("action.cleanup.preview.column.key"),
            PluginBundle.message("action.cleanup.preview.column.reference"),
            PluginBundle.message("action.cleanup.preview.column.deletedFrom")
        ),
        candidates.map { listOf(it.label, it.reference, it.locales.joinToString(", ")) },
        accessibleName = PluginBundle.message("action.cleanup.title"),
        headline = { checked, total -> PluginBundle.message("action.cleanup.preview.selected", checked, total) },
        onChange = ::refresh,
    )
    /** For the tests, which never show the dialog. */
    internal val table: JTable get() = rows.table

    private val consequence = JBLabel()

    init {
        title = PluginBundle.message("action.cleanup.title")
        // Before init(), which creates the buttons.
        okAction.putValue(DEFAULT_ACTION, null)
        cancelAction.putValue(DEFAULT_ACTION, true)
        init()
        refresh()
    }

    fun selected(): List<CleanupCandidate> = rows.checked().map(candidates::get)

    /** Checks or unchecks every row. */
    fun check(checked: Boolean) = rows.check(checked)

    private fun refresh() {
        val selected = selected()
        consequence.text = PluginBundle.message("action.cleanup.preview.consequence", selected.sumOf { it.locales.size })
        setOKButtonText(PluginBundle.message("action.cleanup.preview.delete", selected.size))
        isOKActionEnabled = selected.isNotEmpty()
    }

    internal val cancelButton: JButton? get() = getButton(cancelAction)
    internal val deleteButton: JButton? get() = getButton(okAction)

    override fun getPreferredFocusedComponent(): JComponent? = cancelButton

    override fun createCenterPanel(): JComponent = panel {
        row { cell(rows.selectAll) }
        row {
            comment(PluginBundle.message("action.cleanup.preview.keep"), NOTE_WIDTH) {
                settingsRequested = true
                doCancelAction()
            }
        }
        row { cell(rows.scrollPane(WIDTH, HEIGHT)).align(Align.FILL) }.resizableRow()
        row { cell(consequence) }
    }

    private companion object {
        const val WIDTH = 720
        const val HEIGHT = 300
        /** In characters: the note wraps instead of setting the width of the dialog. */
        const val NOTE_WIDTH = 100
    }
}
