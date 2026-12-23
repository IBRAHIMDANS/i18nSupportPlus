package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.plugin.history.Freshness
import com.ibrahimdans.i18n.plugin.history.GitStaleKeys
import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewLocation
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor

/**
 * Flags a translation whose reference value changed in git after the translation was last
 * changed: `fr.json: "save": "Enregistrer"` written from `Save`, the reference having read
 * `Save and close` since a later commit. Needs no configuration — the history says it
 * ([GitStaleTranslations]) — and no reviews.
 *
 * Silent where the module keeps reviews: [StaleTranslationInspection] reports the same translations
 * from the review's recorded source, and the two would double. Silent too while the history is
 * being read (the read restarts the highlighting), without the Git plugin, outside a repository, for
 * the reference file, and for a value edited since the last commit — the edit is the update. A key
 * the history cannot settle (renamed, shallow clone) is never reported. Runs no `git`.
 */
class GitStaleTranslationInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = SHORT_NAME

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val project = holder.project
        if (DumbService.isDumb(project) || GitStaleTranslations.of(project) == null) return PsiElementVisitor.EMPTY_VISITOR
        val file = holder.file
        val source = TranslationFileScope.sourceOf(file) ?: return PsiElementVisitor.EMPTY_VISITOR
        val config = Settings.getInstance(project).config()
        val module = ModuleSources.owner(config.modules, TranslationDataLoader.projectPathOf(source))
        if (ReviewLocation.rootOf(project, module)?.let { ReviewStore.getInstance(project).isEnabled(it) } == true) return PsiElementVisitor.EMPTY_VISITOR
        val pair = GitStaleKeys.pairOf(file) ?: return PsiElementVisitor.EMPTY_VISITOR
        val states = GitStaleKeys.cachedRowKeys(project, pair) ?: return PsiElementVisitor.EMPTY_VISITOR
        if (states.none { it.value.status == Freshness.STALE }) return PsiElementVisitor.EMPTY_VISITOR

        val defaults = config.defaultNamespaces()
        val referenceLocale = TranslationFileScope.referenceLocaleFor(file, source)
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val entry = TranslationPsi.entryOf(element) ?: return
                val literal = entry.literal ?: return
                val value = entry.text?.takeIf { it.isNotEmpty() } ?: return
                val state = states[ReviewKey(pair.namespace, TranslationFileKeys.keyOf(literal)).spelling(defaults)] ?: return
                if (state.status != Freshness.STALE || state.value != value) return
                holder.registerProblem(
                    literal,
                    PluginBundle.message("inspection.stale.git.message", referenceLocale, state.commit.orEmpty().take(8), state.oldSource.orEmpty(), state.newSource.orEmpty()),
                    *RetranslateValueFix.of(literal),
                )
            }
        }
    }

    internal companion object {
        const val SHORT_NAME = "I18nGitStaleTranslation"
    }
}
