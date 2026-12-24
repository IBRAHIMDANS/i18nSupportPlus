package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.inspection.KeepList
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.OrphanKeyDeleter
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.tree.ContextKey
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertiesAndSeparators
import com.ibrahimdans.i18n.plugin.utils.sourcesOf
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.psi.PsiElement

/**
 * Merges a key into another one saying the same thing: the calls of the first name the second, and
 * the first is deleted from every locale, in one command. Refused, with the reason, whenever the
 * application would not read the same text afterwards: values differing in some locale, a use of
 * the key that cannot be rewritten, or a file it cannot be deleted from.
 */
internal object KeyMerge {

    /** What merging a key does: the [edits] of the code, the [removed] properties, one per locale — or the [refusal] saying why not. */
    class Plan(val edits: List<KeyEdits.Edit> = emptyList(), val removed: List<PsiElement> = emptyList(), val refusal: String? = null)

    /** How many of the calls in the way a refusal names. */
    private const val BLOCKED_SHOWN = 5

    /**
     * Whether [a] and [b] say the same thing: the same values in the same locales, neither being a form
     * of a plural or the base of one — `item_one`, or `friend` beside `friend_male` —, read as a group.
     */
    fun sameEverywhere(translations: Map<String, Map<String, String>>, a: String, b: String, pluralSeparator: String): Boolean =
        translations[a] != null && translations[a] == translations[b] && listOf(a, b).none { isGrouped(it, translations.keys, pluralSeparator) }

    private fun isGrouped(key: String, keys: Set<String>, pluralSeparator: String): Boolean =
        PluralKey.stripSuffix(key, pluralSeparator) != key ||
            setOf(ContextKey.SEPARATOR, pluralSeparator).any { separator -> separator.isNotEmpty() && keys.any { it.startsWith(key + separator) } }

    /** Merges [removed] into [kept], both keys of [module] spelled as the table spells them, once the user confirmed. On the EDT. */
    fun merge(project: Project, module: ModuleConfig?, removed: String, kept: String) {
        val title = PluginBundle.message("action.merge.title")
        val plan = ProgressManager.getInstance().runProcessWithProgressSynchronously<Plan, RuntimeException>(
            { plan(project, module, removed, kept) }, title, true, project
        )
        if (plan.refusal != null) return Messages.showErrorDialog(project, plan.refusal, title)
        val files = plan.edits.map { it.document }.distinct().size
        val question = PluginBundle.message("action.merge.confirm", removed, kept, plan.edits.size, files, plan.removed.size)
        if (Messages.showYesNoDialog(project, question, title, PluginBundle.message("action.merge.ok"), Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.YES) return
        val fallbacks = ReadAction.compute<Map<String, List<String>>, RuntimeException> { TranslationPsi.fallbacksLeft(plan.removed) }
        if (apply(project, plan) && fallbacks.isNotEmpty()) {
            Messages.showInfoMessage(project, TranslationKeyDeletion.fallbackMessage(fallbacks), title)
        }
    }

    /** What merging [removed] into [kept] does. From a background thread, outside any read action. */
    fun plan(project: Project, module: ModuleConfig?, removed: String, kept: String): Plan {
        val config = Settings.getInstance(project).config()
        val translations = TranslationDataLoader.loadAllTranslations(project, module)
        if (!sameEverywhere(translations, removed, kept, config.pluralSeparator)) return refused("action.merge.differ", removed, kept)
        val index = CodeUsageIndexService.getInstance(project)
        if (KeepList.of(config).matches(removed) || index.dynamicallyReached(listOf(removed), module).isNotEmpty()) {
            return refused("action.merge.dynamic", removed)
        }
        val calls = KeyCallSites.rewrite(project, module, removed, kept)
        if (calls.blocked.isNotEmpty()) return blocked(removed, calls.blocked)
        return ReadAction.compute<Plan, RuntimeException> {
            val sources = ModuleSources.sourcesOf(project, module)
            if (TranslationKeyDeletion.sharedAmong(listOf(removed), sources, config).isNotEmpty()) {
                return@compute refused("action.merge.shared", removed)
            }
            val values = TranslationKeyDeletion.valuesOf(sources, removed, config)
            val undeletable = OrphanKeyDeleter.undeletableFilesOf(values)
            if (undeletable.isNotEmpty()) return@compute Plan(refusal = OrphanKeyDeleter.unsupportedMessage(undeletable))
            val properties = values.mapNotNull { TranslationPsi.deletableOf(it) }
            val platformCalls = KeyCallSites.platformCallsOf(properties)
            if (platformCalls.isEmpty()) Plan(calls.edits, properties) else blocked(removed, platformCalls)
        }
    }

    private fun blocked(key: String, calls: List<String>): Plan {
        val more = calls.size - BLOCKED_SHOWN
        val shown = calls.sorted().take(BLOCKED_SHOWN).joinToString("\n") { "  $it" }
        return refused("action.merge.blocked", key, if (more > 0) "$shown\n  " + PluginBundle.message("action.delete.key.used.more", more) else shown)
    }

    private fun refused(message: String, vararg arguments: Any) = Plan(refusal = PluginBundle.message(message, *arguments))

    /** Applies [plan] in one command: one Ctrl+Z restores the calls, the key and its reviews. Returns whether it was. On the EDT. */
    fun apply(project: Project, plan: Plan): Boolean {
        val reviews = ReadAction.compute<_, RuntimeException> { ReviewMigration.spotsOf(plan.removed) }
        val files = plan.removed.mapNotNull { it.containingFile?.virtualFile }
        return KeyEdits.apply(project, plan.edits, PluginBundle.message("action.merge.title"), emptyList(), files) {
            deletePropertiesAndSeparators(plan.removed)
            ReviewMigration.remove(project, reviews)
        }
    }
}
