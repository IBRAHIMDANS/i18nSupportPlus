package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.context.KeyNotes
import com.ibrahimdans.i18n.plugin.ide.dialog.MachineTranslationPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.dialog.ProofreadPreviewDialog
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.review.EngineRemark
import com.ibrahimdans.i18n.plugin.review.Review
import com.ibrahimdans.i18n.plugin.review.ReviewEdits
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewSource
import com.ibrahimdans.i18n.plugin.review.ReviewSources
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.review.ShownReview
import com.ibrahimdans.i18n.plugin.review.shown
import com.ibrahimdans.i18n.plugin.review.ui.ReviewActions
import com.ibrahimdans.i18n.plugin.translate.KeyNote
import com.ibrahimdans.i18n.plugin.translate.MachineTranslationSettings
import com.ibrahimdans.i18n.plugin.translate.ProofreadEntry
import com.ibrahimdans.i18n.plugin.translate.ProofreadOutcome
import com.ibrahimdans.i18n.plugin.translate.ProofreadRemark
import com.ibrahimdans.i18n.plugin.translate.ProofreadRequest
import com.ibrahimdans.i18n.plugin.translate.Proofreader
import com.ibrahimdans.i18n.plugin.translate.TranslatedBy
import com.ibrahimdans.i18n.plugin.translate.asCancellation
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.PluginCoroutineScope
import com.ibrahimdans.i18n.plugin.utils.PluginNotifications
import com.ibrahimdans.i18n.plugin.utils.ReferenceLocale
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/**
 * *Proofread Translations*: the translations of a locale read again by the LLM engines the project translates
 * with, the doubtful ones listed with a reason and a proposal, and each one kept added to its review thread.
 *
 * Never writes a translation: a proposal is applied from its thread, by a person. Needs an LLM engine — DeepL,
 * Google and LibreTranslate only translate — and reviews on for the module, which it never turns on.
 */
class ProofreadTranslationsAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null && proofreader(project) != null
        // A disabled entry says what it lacks.
        e.presentation.description =
            if (e.presentation.isEnabled) templatePresentation.description else PluginBundle.message("action.proofread.disabled")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val title = PluginBundle.message("action.proofread.title")
        val proofreader = proofreader(project) ?: return
        val module = (chooseModuleScope(project, title) ?: return).config
        val root = ReviewActions.enabledRoot(project, module) ?: run {
            Messages.showInfoMessage(project, PluginBundle.message("action.proofread.noReviews"), title)
            return
        }
        val locales = TranslationDataLoader.discoverLocales(project, module)
        val reference = ReferenceLocale.of(module, Settings.getInstance(project).config(), locales) ?: return
        val targets = locales.filter { it != reference }.toTypedArray()
        if (targets.isEmpty()) {
            PluginNotifications.notify(project, PluginBundle.message("action.proofread.noTarget", reference), title = title)
            return
        }
        val target = Messages.showEditableChooseDialog(
            PluginBundle.message("action.proofread.target", reference), title, null, targets, targets.first(), null
        )?.takeIf { it in targets } ?: return
        Proofreading.run(project, module, root, reference, target, proofreader)
    }

    companion object {
        /** The project's LLM engines, null when it has none or has not opted in; a test swaps it. */
        internal var proofreader: (Project) -> Proofreader? = { MachineTranslationSettings.getInstance(it).proofreader() }
    }
}

/** The steps of *Proofread Translations*, apart from its menu entry. */
internal object Proofreading {

    /**
     * What a pass sends: [entries], how many translations are [left] out, already remarked on as they are, and the
     * keys whose translation a person [approved] as it is.
     */
    data class Plan(val entries: List<ProofreadEntry>, val left: Int, val approved: Set<String> = emptySet())

    /** A [remark] and the [engine] that made it. */
    data class Found(val remark: ProofreadRemark, val engine: TranslatedBy)

    /**
     * What a pass gave: [found], the number of translations [read], those that were not, by reason ([failures]),
     * and how many remarks named nothing that was sent ([ignored]).
     */
    data class Result(val found: List<Found>, val read: Int, val failures: Map<String, Int>, val ignored: Int)

    /** Asks before anything is sent, with [confirmMessage]; a test swaps it. */
    internal var confirm: (Project, String) -> Boolean = { project, message ->
        Messages.showOkCancelDialog(
            project, message, PluginBundle.message("action.proofread.title"),
            PluginBundle.message("action.proofread.send"), Messages.getCancelButton(), Messages.getQuestionIcon()
        ) == Messages.OK
    }

    /** Shows the remarks and returns those to keep, null when cancelled; a test swaps it. */
    internal var preview: (Project, String, Result, Set<String>) -> List<Found>? = { project, target, result, approved ->
        val dialog = ProofreadPreviewDialog(project, target, result, approved)
        if (dialog.showAndGet()) dialog.kept() else null
    }

    /**
     * The translations of [target] in [module] proofread against [reference]: planned, sent once the user agreed,
     * previewed, then the remarks kept added to the reviews under [root]. Its job, cancelled with the progress.
     */
    fun run(project: Project, module: ModuleConfig?, root: VirtualFile, reference: String, target: String, proofreader: Proofreader): Job =
        PluginCoroutineScope.of(project).launch {
            val title = PluginBundle.message("action.proofread.title")
            val plan = withBackgroundProgress(project, title, cancellable = true) {
                coroutineToIndicator {
                    planOf(
                        TranslationDataLoader.loadAllTranslations(project, module), ReviewStore.getInstance(project).reviews(root, target),
                        KeyNotes.spelled(project, module), reference, target, Settings.getInstance(project).config()
                    )
                }
            }
            if (plan.entries.isEmpty()) {
                PluginNotifications.notify(
                    project, listOfNotNull(PluginBundle.message("action.proofread.nothing", target), leftOut(plan)).joinToString(" "), title = title
                )
                return@launch
            }
            if (!withContext(Dispatchers.EDT) { confirm(project, confirmMessage(plan, target, proofreader.engines)) }) return@launch
            // Null when the user cancelled: nothing is then shown, nor recorded.
            val result = withBackgroundProgress(project, title, cancellable = true) {
                coroutineToIndicator { indicator -> proofread(plan.entries, proofreader, reference, target, indicator) }
            } ?: return@launch
            if (result.found.isEmpty()) {
                val complete = result.failures.isEmpty() && result.ignored == 0
                val lines = listOf(PluginBundle.message("action.proofread.clean", result.read, target)) + notesOf(result)
                PluginNotifications.notify(
                    project, lines.joinToString("<br>") { StringUtil.escapeXmlEntities(it) },
                    if (complete) NotificationType.INFORMATION else NotificationType.WARNING, title
                )
                return@launch
            }
            withContext(Dispatchers.EDT) {
                val kept = preview(project, target, result, plan.approved) ?: return@withContext
                val written = write(project, module, root, reference, target, kept)
                if (written == null) {
                    Messages.showErrorDialog(
                        project, PluginBundle.message("review.write.failed", target), PluginBundle.message("review.write.failed.title")
                    )
                } else if (written < kept.size) {
                    PluginNotifications.notify(project, PluginBundle.message("action.proofread.changed", kept.size - written), title = title)
                }
            }
        }

    /**
     * The translations of [target] in [translations] (`key -> locale -> value`) that have a source text, sorted by
     * key — but those an engine already remarked on, source and value unchanged since: [ReviewEdits.isRemarked].
     */
    fun planOf(
        translations: Map<String, Map<String, String>>, reviews: Map<ReviewKey, Review>, notes: Map<String, KeyNote>,
        reference: String, target: String, config: Config,
    ): Plan {
        val defaultNamespace = config.defaultNamespaces().first()
        var left = 0
        val approved = mutableSetOf<String>()
        val entries = translations.entries.sortedBy { it.key }.mapNotNull { (key, values) ->
            val value = values[target]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val source = ReviewSources.sourceTextOf(key, config.pluralSeparator) { translations[it]?.get(reference) }
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val review = reviews[ReviewKey.fromSpelling(key, defaultNamespace)]
            if (ReviewEdits.isRemarked(review, source, value)) {
                left++
                return@mapNotNull null
            }
            if (shown(review, value, ReviewSource.of(reference, source)) == ShownReview.APPROVED) approved += key
            ProofreadEntry(key, source, value, KeyNotes.noteFor(notes, key, config.pluralSeparator)?.sentence().orEmpty())
        }
        return Plan(entries, left, approved)
    }

    /** What is about to be sent, to which [engines], and what is not counted. */
    fun confirmMessage(plan: Plan, target: String, engines: List<TranslatedBy>): String = listOfNotNull(
        PluginBundle.message("action.proofread.confirm", plan.entries.size, target, plan.entries.sumOf { it.characters }),
        engines.joinToString("\n") { "• " + MachineTranslationPreviewDialog.engineLabel(it) },
        PluginBundle.message("action.proofread.confirm.order").takeIf { engines.size > 1 },
        PluginBundle.message("action.proofread.confirm.note"),
        leftOut(plan),
    ).joinToString("\n")

    private fun leftOut(plan: Plan): String? =
        PluginBundle.message("action.proofread.confirm.left", plan.left).takeIf { plan.left > 0 }

    /** What a [result] leaves unsaid by its remarks: the translations not proofread, by reason, and the remarks left out. */
    fun notesOf(result: Result): List<String> =
        result.failures.map { (reason, count) -> PluginBundle.message("action.proofread.failed", count, reason) } +
            listOfNotNull(PluginBundle.message("action.proofread.ignored", result.ignored).takeIf { result.ignored > 0 })

    /**
     * [entries] proofread in requests of [Proofreader.batches], [MachineFill.PARALLEL_REQUESTS] at a time. After
     * [MachineFill.FAILED_CALLS_BEFORE_STOP] failures in a row the requests left are not sent, and count as failed.
     * Null when [indicator] was cancelled.
     */
    fun proofread(entries: List<ProofreadEntry>, proofreader: Proofreader, reference: String, target: String, indicator: ProgressIndicator?): Result? {
        val batches = Proofreader.batches(entries)
        val executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("I18n proofreading", MachineFill.PARALLEL_REQUESTS)
        val failures = FailuresInARow()
        try {
            val futures: List<Future<ProofreadOutcome>> = batches.map { batch ->
                executor.submit<ProofreadOutcome> {
                    val stopped = failures.stopReason()
                    when {
                        indicator?.isCanceled == true -> ProofreadOutcome.Failed("")
                        stopped != null -> ProofreadOutcome.Failed(PluginBundle.message("action.proofread.stopped", stopped))
                        else -> proofreader.proofread(ProofreadRequest(batch, reference, target), indicator?.asCancellation()).also(failures::record)
                    }
                }
            }
            val found = mutableListOf<Found>()
            val failed = linkedMapOf<String, Int>()
            var read = 0
            var ignored = 0
            futures.forEachIndexed { index, future ->
                indicator?.fraction = index.toDouble() / batches.size
                val outcome = try {
                    future.get()
                } catch (e: ExecutionException) {
                    if (e.cause is ProcessCanceledException) return null
                    ProofreadOutcome.Failed(e.cause?.message.orEmpty())
                }
                when (outcome) {
                    is ProofreadOutcome.Failed -> failed.merge(outcome.reason, batches[index].size, Int::plus)
                    is ProofreadOutcome.Read -> {
                        read += batches[index].size
                        ignored += outcome.ignored
                        found += outcome.remarks.map { Found(it, outcome.engine) }
                    }
                }
            }
            return if (indicator?.isCanceled == true) null else Result(found, read, failed, ignored)
        } finally {
            executor.shutdownNow()
        }
    }

    /** Counts the requests that failed in a row, as they end. */
    private class FailuresInARow {
        private var count = 0
        private var lastReason = ""

        @Synchronized
        fun record(outcome: ProofreadOutcome) {
            if (outcome is ProofreadOutcome.Failed) {
                count++
                lastReason = outcome.reason
            } else {
                count = 0
            }
        }

        @Synchronized
        fun stopReason(): String? = lastReason.takeIf { count >= MachineFill.FAILED_CALLS_BEFORE_STOP }
    }

    /**
     * [kept] added to the review threads of [target] under [root], in one command: how many were, a translation
     * changed since it was sent being left out; null when the review file cannot be written. A proposal is only
     * recorded when it can be applied: [ProofreadRemark.isApplicable].
     */
    fun write(project: Project, module: ModuleConfig?, root: VirtualFile, reference: String, target: String, kept: List<Found>): Int? {
        val now = TranslationDataLoader.loadAllTranslations(project, module)
        val current = kept.filter { now[it.remark.entry.key]?.get(target) == it.remark.entry.translation }
        if (current.isEmpty()) return 0
        val defaultNamespace = ReviewActions.defaultNamespace(project)
        val remarks = current.associate { (remark, engine) ->
            val entry = remark.entry
            ReviewKey.fromSpelling(entry.key, defaultNamespace) to EngineRemark(
                entry.translation, entry.source, reference, engine.name, remark.problem, remark.proposal?.takeIf { remark.isApplicable(target) }
            )
        }
        return if (ReviewActions.remark(project, root, target, remarks)) current.size else null
    }
}
