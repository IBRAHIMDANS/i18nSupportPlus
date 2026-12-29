package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.ide.dialog.Mode
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.preview.EditorRefresh
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.PluralGroup
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlAttributeValue

/**
 * Opens the translation dialog on the i18n key under the caret, in the code (`t('menu.home')`) or in a
 * translation file: a key the code builds at runtime has no other way in from the editor (#1174).
 *
 * Correcting a translation meant leaving the code for the JSON file or the tool window. A key that
 * resolves opens in EDIT mode, every locale's value filled in; a key no file holds yet opens in
 * CREATE mode, as the *Create i18n key* quick fix does. Once a value is written, the open editors
 * are refreshed so folding, inlay hints and hints show it at once.
 *
 * The hint popup (Ctrl+hover) offers the same through its *Edit* link, see [HintProvider].
 */
class EditTranslationAtCaretAction : AnAction() {

    /** What the dialog opens on: [fullKey] in [mode], scoped to the module of [caller], or to [module] from a translation file. */
    internal data class Target(val fullKey: FullKey, val mode: Mode, val caller: PsiFile?, val module: ModuleConfig? = null)

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    /** Shown on an i18n key of the code or of a translation file only: elsewhere there is nothing to edit. */
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = elementAtCaret(e)?.let(::targetAt) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val element = elementAtCaret(e) ?: return
        edit(project, element)
    }

    private fun elementAtCaret(e: AnActionEvent): PsiElement? {
        val file = e.getData(CommonDataKeys.PSI_FILE) ?: return null
        val offset = e.getData(CommonDataKeys.EDITOR)?.caretModel?.offset ?: return null
        // The caret right after the closing quote is still on the key for the user.
        return file.findElementAt(offset) ?: file.findElementAt(offset - 1)
    }

    internal companion object : CompositeKeyResolver<PsiElement> {

        /**
         * Opens the dialog and returns whether a value was written. A test swaps it for something
         * headless — a `DialogWrapper` cannot be shown in a test container.
         */
        var opener: (Project, Target) -> Boolean = { project, target ->
            TranslationDialog(project, target.fullKey, target.mode, target.caller, target.module).showAndGet()
        }

        /** Opens the dialog on the key [element] belongs to, then refreshes the editors. Runs on the EDT. */
        fun edit(project: Project, element: PsiElement) {
            val target = ReadAction.compute<Target?, RuntimeException> { targetAt(element) } ?: return
            if (opener(project, target)) EditorRefresh.afterSettingsChange(project)
        }

        /**
         * The code literal [element] belongs to and the key it holds: the leaf of a JS string is
         * the key itself, an attribute value's (`<Trans i18nKey="…">`) is not — its key is the
         * [XmlAttributeValue] above. Null outside an i18n call. Needs a read action.
         */
        fun keyAt(element: PsiElement): Pair<PsiElement, FullKey>? {
            val functionNames = Extensions.TECHNOLOGY.extensionList.flatMap { it.translationFunctionNames() }
            val candidates = listOfNotNull(element, element.parent as? XmlAttributeValue)
            val (literal, lang) = candidates.firstNotNullOfOrNull { candidate ->
                Extensions.LANG.extensionList.firstOrNull { it.canExtractKey(candidate, functionNames) }?.let { candidate to it }
            } ?: return null
            val rawKey = lang.extractRawKey(literal) ?: return null
            val fullKey = RawKeyParser(element.project).parse(rawKey, literal) ?: return null
            return literal to fullKey
        }

        /**
         * What the dialog opens on for [element], or null when it is on no key the dialog can
         * write: outside an i18n call and a translation file, or on a key only known at runtime
         * (`` t(`status.${kind}`) ``).
         * Needs a read action.
         */
        fun targetAt(element: PsiElement): Target? {
            val (literal, fullKey) = keyAt(element) ?: return translationTargetAt(element)
            if (fullKey.isDynamic || fullKey.compositeKey.isEmpty()) return null
            val caller = literal.containingFile
            val resolved = resolvedTranslation(literal, fullKey)
                ?: return Target(fullKey, Mode.CREATE, caller)
            return Target(editedKey(fullKey, resolved.first, resolved.second), Mode.EDIT, caller)
        }

        /**
         * The key [element] sits on in a translation file, as the tool window opens it: in the module of the
         * file. Null on a group of keys, on a list and on what the file holds besides its translations.
         */
        private fun translationTargetAt(element: PsiElement): Target? {
            val file = element.containingFile ?: return null
            val source = TranslationFileScope.sourceOf(file) ?: return null
            val path = (TranslationPsi.ownPathOf(element) ?: TranslationFileKeys.pathOf(element)).takeIf { it.isNotEmpty() }?.map(::Literal) ?: return null
            val value = resolveCompositeKey(path, source)?.takeIf { it.unresolved.isEmpty() }?.element?.value() ?: return null
            if (!TranslationPsi.isText(value) && !TranslationPsi.isNull(value)) return null
            val config = Settings.getInstance(file.project).config()
            val spelled = DeleteI18nKeyAction.spelledKey(element, config) ?: return null
            // The path as the file holds it: a name holding the separator would be split again.
            val fullKey = KeysSynchronizer().buildFullKey(spelled, config).copy(compositeKey = path)
            return Target(fullKey, Mode.EDIT, null, ModuleSources.ownerOf(file.project, file.originalFile.virtualFile))
        }

        /** The translation the hint shows for [fullKey], with the file holding it; null when none does. */
        private fun resolvedTranslation(literal: PsiElement, fullKey: FullKey): Pair<LocalizationSource, PsiElement>? {
            val project = literal.project
            val pluralSeparator = Settings.getInstance(project).config().pluralSeparator
            return project.service<LocalizationSourceService>().findReadSources(fullKey, literal)
                .firstNotNullOfOrNull { source ->
                    resolve(fullKey, source, pluralSeparator).asSequence()
                        .filter { it.unresolved.isEmpty() }
                        .mapNotNull { PluralGroup.displayableValue(it.element) }
                        .firstOrNull()
                        ?.let { source to it.value() }
                }
        }

        /**
         * The key as the dialog reads it: the path of the translation found — a plural `t('item')`
         * resolves to `item_one`, a `keyPrefix` is part of the path — in the namespace of its file
         * when the code took it from its hook (`useTranslation('dashboard')`) rather than writing
         * it, or when it was found in a fallback namespace. The dialog only reads the key's own
         * namespace, so without it every file was offered.
         */
        private fun editedKey(fullKey: FullKey, source: LocalizationSource, translation: PsiElement): FullKey {
            val path = TranslationFileKeys.pathOf(translation)
            val compositeKey = if (path.isEmpty()) fullKey.compositeKey else path.map(::Literal)
            val config = Settings.getInstance(translation.project).config()
            val ns = fullKey.ns ?: TranslationDataLoader.extractNamespace(source, config.defaultNamespaces().first())
                .takeIf { fullKey.allNamespaces().isNotEmpty() || it in fullKey.fallbackNamespaces }
                ?.let(::Literal)
            return fullKey.copy(ns = ns, compositeKey = compositeKey)
        }
    }
}
