package com.ibrahimdans.i18n.plugin.ide.inspection

import com.ibrahimdans.i18n.extensions.localization.arb.ArbCatalogues
import com.ibrahimdans.i18n.plugin.format.PropertiesBundle
import com.ibrahimdans.i18n.extensions.localization.json.JsonElementTree
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewStore
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.deletePropertyAndSeparator
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.json.psi.JsonProperty
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiRecursiveElementWalkingVisitor

class UnusedTranslationKeyInspection : LocalInspectionTool() {

    override fun getGroupDisplayName(): String = "i18n Support Plus"
    override fun getShortName(): String = "I18nUnusedKey"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (DumbService.isDumb(holder.project)) return PsiElementVisitor.EMPTY_VISITOR
        if (!mayHoldTranslations(holder.file)) return PsiElementVisitor.EMPTY_VISITOR
        // Nothing is reported before the code's usages are read: a half-read project leaves live keys at zero.
        if (!TranslationKeyUsages.readyForHighlighting(holder.project)) return PsiElementVisitor.EMPTY_VISITOR

        // The whole file at once: one question to the index for every key, where one per key cost as much again each.
        val unused by lazy { unusedOf(holder.file) }

        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val key = unused[element] ?: return
                val anchor = TranslationPsi.entryOf(element)?.keyElement ?: return
                holder.registerProblem(anchor, MESSAGE, DeleteUnusedKeyFix(), KeepKeyQuickFix(key))
            }
        }
    }

    /**
     * The leaf keys of [file] nothing refers to, each with its key: no call site naming it, under a key
     * prefix or an `ns` option included, no rule of the project's [KeepList] keeping it, no resolving
     * reference held by the element carrying its name, no reference the platform finds on its
     * declaration, and no dynamic key reaching it.
     */
    private fun unusedOf(file: PsiFile): Map<PsiElement, String> {
        val named = ReadAction.compute<Map<PsiElement, PsiElement>, RuntimeException> { namedLeavesOf(file) }
        if (named.isEmpty()) return emptyMap()
        val counts = TranslationKeyUsages.indirectCounts(named.values.toList())
        val unnamed = named.filterValues { name ->
            counts[name] == 0 && !TranslationKeyUsages.kept(name) &&
                ReadAction.compute<Boolean, RuntimeException> { TranslationKeyUsages.count(name, limit = 1) == 0 }
        }
        val reached = TranslationKeyUsages.reachedDynamically(unnamed.values.toList())
        val config = Settings.getInstance(file.project).config()
        return ReadAction.compute<Map<PsiElement, String>, RuntimeException> {
            unnamed.filterValues { it !in reached }.mapValues { (_, name) -> TranslationKeyUsages.keyOf(name, config) }
        }
    }

    /**
     * The leaf keys of [file], each with the element carrying its name: JSON references sit on the
     * property's name, YAML ones on the key-value itself. Root metadata (Paraglide's `$schema`, an ARB
     * `@key`) is no key, so never an unused one.
     */
    private fun namedLeavesOf(file: PsiFile): Map<PsiElement, PsiElement> {
        val found = linkedMapOf<PsiElement, PsiElement>()
        file.accept(object : PsiRecursiveElementWalkingVisitor() {
            override fun visitElement(element: PsiElement) {
                val entry = TranslationPsi.entryOf(element)
                if (entry?.literal != null && !(element is JsonProperty && JsonElementTree.isRootMetadata(element))) {
                    found[element] = if (TranslationPsi.isYaml(element)) element else entry.keyElement
                }
                super.visitElement(element)
            }
        })
        return found
    }

    /**
     * Whether [file] may be a translation file: a source the plugin reads, or — in a project that
     * does not say where its translations are — any JSON or YAML file but a tool's configuration.
     *
     * The other translation inspections require a source ([TranslationFileScope.sourceOf]); this one
     * also checks the files a namespace names (`test.json` for `t('test:greeting')`) with no locale
     * in their path. It used to check every file, which a headless run — Qodana, `inspect.sh` — made
     * plain: every key of `package.json` and `tsconfig.json` reported as an unused translation.
     */
    private fun mayHoldTranslations(file: PsiFile): Boolean {
        // An inlang project's `project.inlang/settings.json` (Paraglide) configures, it translates nothing.
        if (file.originalFile.virtualFile?.parent?.name == INLANG_PROJECT) return false
        // Flutter reads an ARB key as a getter of its generated class, which no search here sees.
        if (ArbCatalogues.isArb(file.originalFile.virtualFile)) return false
        // A resource bundle's unused keys are reported by the platform's own *Unused property* inspection,
        // which a second warning here would duplicate; any other `.properties` file is configuration.
        if (file.originalFile.virtualFile?.extension == PropertiesBundle.EXTENSION) return false
        if (TranslationFileScope.sourceOf(file) != null) return true
        if (TOOL_CONFIGURATION.matches(file.name)) return false
        val config = Settings.getInstance(file.project).config()
        // `./` names no root, as the scan reads it: such a project is checked like one without a root.
        return config.normalizedTranslationsRoot().isEmpty() && config.modules.isEmpty()
    }

    private companion object {
        val MESSAGE: String get() = PluginBundle.message("inspection.unused.message")

        const val INLANG_PROJECT = "project.inlang"

        /** The configuration files of the JavaScript and PHP tools, which hold keys that are not translations. */
        val TOOL_CONFIGURATION = Regex(
            """(package(-lock)?|composer|[tj]sconfig(\..+)?|.+\.config|\.?(eslintrc|prettierrc|babelrc|stylelintrc)(\..+)?|angular|nx|lerna|turbo|vercel|renovate)\.(json|ya?ml)"""
        )
    }
}

/**
 * Deletes the unused key and its review in that file's locale ([ReviewMigration]) in one command,
 * so one Ctrl+Z restores both. A module without `.i18n-reviews/` has no review file touched.
 * Other locales keep their key, so they keep their review.
 */
private class DeleteUnusedKeyFix : LocalQuickFix {

    override fun getName(): String = PluginBundle.message("inspection.unused.fix.name")
    override fun getFamilyName(): String = getName()

    /**
     * The preview deletes the property in the file's copy and nothing else: applied to the copy,
     * [applyFix] would rewrite the real review file, which [ReviewMigration] finds from the original.
     */
    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo {
        deletePropertyAndSeparator(targetOf(previewDescriptor.psiElement ?: return IntentionPreviewInfo.EMPTY))
        return IntentionPreviewInfo.DIFF
    }

    // The write action is opened here: global or not depends on the key having a review.
    override fun startInWriteAction(): Boolean = false

    /**
     * Without a review, deletes the key in the command the platform opened for the quick fix, as it
     * always did.
     *
     * With one, the key and its review go in a command of their own, global and undone without a
     * confirmation, like the tool window's deletions: one Ctrl+Z restores both. That command cannot
     * nest in the platform's: a nested command keeps the outer one's confirmation policy (the
     * default), and a command touching two files is global, so that Ctrl+Z would ask "Undo …?".
     * It therefore runs right after the platform's command ends, which is left empty.
     */
    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val target = targetOf(descriptor.psiElement ?: return)
        // Before the deletion: the review's key is rebuilt from the property's PSI.
        val store = ReviewStore.getInstance(project)
        val reviews = ReviewMigration.spotsOf(listOf(target)).filter { store.isEnabled(it.root) }
        if (reviews.isEmpty()) {
            WriteCommandAction.runWriteCommandAction(project, getName(), null, { delete(target) }, target.containingFile)
            return
        }
        ApplicationManager.getApplication().invokeLater({
            if (!target.isValid) return@invokeLater
            WriteCommandAction.writeCommandAction(project, target.containingFile)
                .withName(getName())
                .withGlobalUndo()
                .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
                .run<RuntimeException> {
                    delete(target)
                    // The key may stay in the other locales: its notes do.
                    ReviewMigration.remove(project, reviews, everyLocale = false)
                }
        }, project.disposed)
    }

    /**
     * Removes the separating comma too: a bare JsonProperty.delete()
     * leaves `{,"b":…}` behind and corrupts the file.
     */
    private fun delete(target: PsiElement) {
        if (target.isValid) deletePropertyAndSeparator(target)
    }

    /** The property holding the reported key name, or the reported element itself (a YAML key-value). */
    private fun targetOf(element: PsiElement): PsiElement {
        val parent = element.parent
        return if (parent != null && TranslationPsi.nameOf(parent) != null) parent else element
    }
}
