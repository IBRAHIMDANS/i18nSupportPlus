package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.extensions.technology.angulari18n.AngularI18nIdRename
import com.ibrahimdans.i18n.extensions.localization.properties.PropertiesTranslationPsi
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.references.code.I18nReference
import com.ibrahimdans.i18n.plugin.ide.references.code.keyReference
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.settings.searchScope
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewMove
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.ide.TitledHandler
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.rename.RenameHandler
import java.util.Collections

/**
 * Handles Shift+F6 rename refactoring for i18n keys.
 *
 * When the cursor is on an i18n key literal (e.g. 'common:button.save'), this handler renames the
 * last key segment everywhere the key lives:
 *  1. every code literal naming this very key — the one under the caret and all the others,
 *     however it is written (`common:button.save`, `button.save` under a hook namespace, `save`
 *     under a key prefix);
 *  2. the matching property in every translation file, JSON and YAML, plural forms included
 *     (`item_one` / `item_other` follow `item`).
 *
 * It used to rewrite the caret's literal and the JSON properties only: every other call site kept
 * the old name and broke, YAML files and plural forms were left behind, and `.` was hard-coded.
 *
 * With the caret on an intermediate segment of the key (`button` in `common:button.save`), or on a
 * property holding other keys in a translation file, the whole level is renamed instead: see
 * [KeyLevelRename].
 *
 * The reviews of the renamed keys ([ReviewMigration]) follow them in the same command, in every
 * locale and module that has reviews on: the values do not change, so an approval still holds.
 *
 * A new name is refused, nothing written, when it is taken next to the key (a second `cancel` in the
 * same object), when it holds the key or namespace separator (a literal `a.b` property no call reads
 * back), or when it holds a quote or a backslash that would break a file or a call site it rewrites.
 * A level is checked the same way.
 *
 * On the name of a constant passed to a translation call (`save` in `t(KEYS.save)`), the key the
 * constant holds is renamed, from its declaration's literal, as if the caret were there: the
 * platform would rename the JavaScript property instead, leaving the key as it was.
 *
 * There, WebStorm's own *Rename in a dialog* is available too, and the platform lets the user
 * choose between the two by title ([TitledHandler]): without one, the choice showed this class's
 * `toString()`, and sorted it after WebStorm's entry. The platform sorts the choice by title, in
 * sentence case, and preselects the first: the title is its own message, worded in each language
 * to come before the IDE's *Rename in a dialog*, translated or not (`Renommer la clé i18n` came
 * after both).
 */
class RenameI18nKeyHandler : RenameHandler, TitledHandler {

    override fun getActionTitle(): String = PluginBundle.message("action.rename.chooser.title")

    /** One text replacement, gathered under a read action and applied in the write action. */

    /**
     * What a rename writes: the text [edits], and the [reviews] following the renamed keys. Nothing
     * when the new name is taken next to the key ([conflict]): two keys are never merged. [platformCalls] are
     * the calls of a resource bundle's key that are not rewritten, [fallbacks] the default files of the bundle
     * still holding its old name.
     */
    private data class Collected(
        val edits: List<KeyEdits.Edit>,
        val reviews: List<ReviewMove>,
        val conflict: Boolean = false,
        val platformCalls: List<String> = emptyList(),
        val fallbacks: Map<String, List<String>> = emptyMap(),
    )

    override fun isAvailableOnDataContext(dataContext: DataContext): Boolean {
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return false
        val psiFile = CommonDataKeys.PSI_FILE.getData(dataContext) ?: return false
        return findI18nReference(editor, psiFile) != null || paraglideMessage(editor, psiFile) != null ||
            levelInTranslationFile(editor, psiFile) != null || AngularI18nIdRename.idAt(editor, psiFile) != null ||
            constantKeyReference(editor, psiFile) != null
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile, dataContext: DataContext) {
        // An Angular message id is one key, renamed whole in the markers and the XLIFF units.
        AngularI18nIdRename.idAt(editor, file)?.let { return AngularI18nIdRename.rename(project, it) }
        // Paraglide's `m.hello` holds no I18nReference: its key is renamed as the leaf it names.
        paraglideMessage(editor, file)?.let { return renameLevel(project, it, leaf = true) }
        val config = Settings.getInstance(project).config()
        val ref = findI18nReference(editor, file)
        val level = if (ref != null) levelInCode(ref, editor, config) else levelInTranslationFile(editor, file)
        if (level != null) return renameLevel(project, level)
        // `t(KEYS.save)`: the key of the constant's literal, renamed as its leaf — the caret is not in that literal.
        renameKey(project, ref ?: constantKeyReference(editor, file) ?: return, config)
    }

    /** Asks for the new last segment of the key [ref] names, then renames it everywhere once confirmed. */
    private fun renameKey(project: Project, ref: I18nReference, config: Config) {
        val currentKey = ref.element.text.unQuote()
        val lastSegment = lastSegmentOf(currentKey, config)
        val title = PluginBundle.message("action.rename.title")
        inheritingFiles(ref).takeIf { it.isNotEmpty() }?.let { files ->
            return Messages.showErrorDialog(project, PluginBundle.message("action.key.inherited", currentKey, files.joinToString()), title)
        }

        ReadAction.compute<List<String>, RuntimeException> { TranslationKeyDeletion.filesWithout(ref) { it.renaming } }.takeIf { it.isNotEmpty() }?.let { files ->
            return Messages.showErrorDialog(project, PluginBundle.message("action.key.format.unsupported", files.joinToString()), title)
        }

        val newSegment = Messages.showInputDialog(
            project,
            PluginBundle.message("action.rename.prompt", currentKey),
            title,
            Messages.getQuestionIcon(),
            lastSegment,
            null
        ) ?: return // cancelled

        if (newSegment.isBlank() || newSegment == lastSegment) return
        if (refusedName(project, newSegment, config, title)) return

        // The search walks the project's sources: off the EDT, under a progress the user can cancel.
        val collected = ProgressManager.getInstance().runProcessWithProgressSynchronously<Collected, RuntimeException>(
            { ReadAction.compute<Collected, RuntimeException> { collectEdits(project, ref, lastSegment, newSegment, config) } },
            title,
            true,
            project
        )
        if (collected.conflict) {
            return Messages.showErrorDialog(project, PluginBundle.message("action.rename.key.conflict", newSegment, lastSegment), title)
        }
        if (refusedChar(project, newSegment, collected.edits.map { it.document.getText(it.range) }, title)) return
        if (collected.platformCalls.isNotEmpty() && !confirmsPlatformCalls(project, collected.platformCalls, title)) return

        if (KeyEdits.apply(project, collected.edits, title, collected.reviews)) tellFallbacks(project, collected.fallbacks, title)
    }

    /** Says which default files of a resource bundle still hold the old name, if any. */
    private fun tellFallbacks(project: Project, fallbacks: Map<String, List<String>>, title: String) {
        if (fallbacks.isNotEmpty()) Messages.showInfoMessage(project, TranslationKeyDeletion.fallbackMessage(fallbacks), title)
    }

    /** Whether to rename a resource bundle's key although [calls] are not rewritten. */
    private fun confirmsPlatformCalls(project: Project, calls: List<String>, title: String): Boolean = Messages.showYesNoDialog(
        project, platformCallsMessage(calls), title, PluginBundle.message("action.rename.anyway"), Messages.getCancelButton(), Messages.getWarningIcon(),
    ) == Messages.YES

    private fun platformCallsMessage(calls: List<String>): String =
        PluginBundle.message("action.rename.platform.calls", calls.joinToString("\n") { "  $it" })

    /** The files where the key [ref] names is written under another one: renaming it there would rename it for every key inheriting it. */
    private fun inheritingFiles(ref: I18nReference): List<String> = ReadAction.compute<List<String>, RuntimeException> {
        val found = ref.references.map { it.reference }.filter { it.unresolved.isEmpty() }.mapNotNull { it.element }
        TranslationPsi.fileNames(found.filter { it.isInherited() }.map { it.value() })
    }

    /** True, once the user is told why, when [name] holds a key or namespace separator: a rename keeps a key at its level. */
    private fun refusedName(project: Project, name: String, config: Config, title: String): Boolean {
        val separator = KeyLevelRename.separatorIn(name, config) ?: return false
        Messages.showErrorDialog(project, PluginBundle.message("action.rename.separator", name, separator), title)
        return true
    }

    /** True, once the user is told why, when [name] holds a character that would break one of the [originals] it rewrites. */
    private fun refusedChar(project: Project, name: String, originals: List<String>, title: String): Boolean {
        val char = KeyLevelRename.unwritableChar(name, originals) ?: return false
        Messages.showErrorDialog(project, PluginBundle.message("action.rename.unwritable", name, char.toString()), title)
        return true
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext) {
        // Not used — rename is always initiated from the editor
    }

    // --- Level rename ---

    /**
     * The level under the caret when it sits on an intermediate segment of [ref]'s key — not its
     * namespace, not its last segment, which the plain rename handles.
     */
    private fun levelInCode(ref: I18nReference, editor: Editor, config: Config): KeyLevelRename? {
        if (config.usesFlatKeys() || config.keySeparator.isEmpty()) return null
        val literal = ref.element
        val project = literal.project
        val (fullKey, namespaces) = ReadAction.compute<Pair<FullKey, List<String>>?, RuntimeException> {
            fullKeyOf(literal)?.let { key ->
                // None at all when no file is named after a default one (`locales/en.json`): the key is then read from every file.
                key to readNamespaces(key, literal).ifEmpty {
                    config.defaultNamespaces().takeIf { project.service<LocalizationSourceService>().findSources(it, literal).isNotEmpty() }.orEmpty()
                }
            }
        } ?: return null
        val text = literal.text
        val quoted = text.length > 1 && text.first() in QUOTES && text.last() == text.first()
        val key = if (quoted) text.substring(1, text.length - 1) else text
        val nsPart = if (fullKey.ns != null && config.nsSeparator.isNotEmpty() && key.contains(config.nsSeparator)) key.substringBefore(config.nsSeparator) + config.nsSeparator else ""
        val caret = editor.caretModel.offset - literal.textRange.startOffset - (if (quoted) 1 else 0) - nsPart.length
        if (caret < 0) return null
        val segments = key.removePrefix(nsPart).split(config.keySeparator)
        var start = 0
        val writtenIndex = segments.indexOfFirst { segment ->
            val end = start + segment.length
            (caret in start..end).also { start = end + config.keySeparator.length }
        }
        if (writtenIndex < 0 || writtenIndex == segments.size - 1) return null
        val path = fullKey.keyPrefix.map { it.text } + segments.take(writtenIndex + 1)
        return KeyLevelRename(project, namespaces, path, config, literal)
    }

    /**
     * The key [ref] names, seen as a level — its whole path, which the parsed key already starts with
     * its hook's key prefix — to ask whether a new name is taken next to it. Null when the literal
     * reads no key (a constant's). Needs a read action.
     */
    private fun leafLevel(ref: I18nReference, config: Config): KeyLevelRename? {
        val literal = ref.element
        val fullKey = fullKeyOf(literal) ?: return null
        val path = fullKey.compositeKey.map { it.text }
        if (path.isEmpty()) return null
        // A key read from i18next's `fallbackNS` is renamed there; taken in its own namespace, the new name
        // would be read from that one instead.
        val own = fullKey.allNamespaces()
        val read = readNamespaces(fullKey, literal)
        val namespaces = if (read == own) own else own.ifEmpty { config.defaultNamespaces() } + read
        return KeyLevelRename(literal.project, namespaces, path, config, literal)
    }

    /** Where the key [literal] writes is read from: its own namespaces, none when it has none, or the fallback holding it; needs a read action. */
    private fun readNamespaces(fullKey: FullKey, literal: PsiElement): List<String> =
        literal.project.service<LocalizationSourceService>().readNamespaces(fullKey, literal)

    /** The key [literal] is read as, or null; needs a read action. */
    private fun fullKeyOf(literal: PsiElement): FullKey? =
        Extensions.LANG.extensionList.firstNotNullOfOrNull { it.extractRawKey(literal) }?.let { RawKeyParser(literal.project).parse(it, literal) }

    /** The level under the caret in a translation file: a property holding other keys, not a value. */
    private fun levelInTranslationFile(editor: Editor, file: PsiFile): KeyLevelRename? {
        TranslationFileScope.sourceOf(file) ?: return null
        val element = file.findElementAt(editor.caretModel.offset) ?: return null
        val property = TranslationPsi.propertyOf(element, strict = false) ?: return null
        val entry = TranslationPsi.entryOf(property) ?: return null
        if (!PsiTreeUtil.isAncestor(entry.keyElement, element, false)) return null
        // A leaf is left to the platform's rename, but in a Paraglide project, whose `m.hello` calls must follow.
        if (entry.literal != null && !KeyLevelRename.isParaglideProject(file)) return null
        return KeyLevelRename.inTranslationFile(property)
    }

    /** The Paraglide message the caret is on — `m.hello`, `m["a.b"]` — as the leaf to rename, or null. */
    private fun paraglideMessage(editor: Editor, file: PsiFile): KeyLevelRename? =
        file.findElementAt(editor.caretModel.offset)?.let(KeyLevelRename::ofParaglideMember)

    /**
     * Asks for the new name of [level], [suggested] filled in, then renames it everywhere once
     * confirmed. A [leaf] — a key holding a value — is asked for as a key, not as a level.
     */
    internal fun renameLevel(project: Project, level: KeyLevelRename, suggested: String = level.levelName, leaf: Boolean = false) {
        val title = PluginBundle.message(if (leaf) "action.rename.title" else "action.rename.level.title")
        val prompt = if (leaf) PluginBundle.message("action.rename.key.prompt", level.path.joinToString("."))
            else PluginBundle.message("action.rename.level.prompt", level.path.joinToString("."))
        val newName = Messages.showInputDialog(
            project,
            prompt,
            title,
            Messages.getQuestionIcon(),
            suggested,
            null
        )?.trim() ?: return
        if (newName.isEmpty() || newName == level.levelName) return
        if (refusedName(project, newName, Settings.getInstance(project).config(), title)) return

        val plan =ProgressManager.getInstance().runProcessWithProgressSynchronously<KeyLevelRename.Plan, RuntimeException>(
            { ReadAction.compute<KeyLevelRename.Plan, RuntimeException> { level.plan(newName) } },
            title,
            true,
            project
        )
        when {
            plan.conflict -> return Messages.showErrorDialog(project, PluginBundle.message("action.rename.level.conflict", newName, level.levelName), title)
            plan.unsupported.isNotEmpty() ->
                return Messages.showErrorDialog(project, PluginBundle.message("action.key.format.unsupported", plan.unsupported.joinToString()), title)
            plan.files == 0 -> {
                val name = level.path.joinToString(".")
                val inheriting = ReadAction.compute<List<String>, RuntimeException> { level.inheritingFiles() }
                val reason = if (inheriting.isEmpty()) PluginBundle.message("action.rename.level.notFound", name)
                    else PluginBundle.message("action.key.inherited", name, inheriting.joinToString())
                return Messages.showInfoMessage(project, reason, title)
            }
        }
        if (refusedChar(project, newName, plan.edits.map { it.document.getText(it.range) }, title)) return
        val dynamic = if (plan.dynamicUsages.isEmpty()) ""
            else "\n\n" + PluginBundle.message("action.rename.level.dynamic", plan.dynamicUsages.joinToString("\n") { "  $it" })
        val split = if (plan.splitPrefixes.isEmpty()) ""
            else "\n\n" + PluginBundle.message("action.rename.level.splitPrefix", level.path.joinToString("."), plan.splitPrefixes.joinToString("\n") { "  $it" })
        val platform = if (plan.platformCalls.isEmpty()) "" else "\n\n" + platformCallsMessage(plan.platformCalls)
        val confirmed = Messages.showYesNoDialog(
            project,
            PluginBundle.message("action.rename.level.confirm", level.levelName, newName, plan.files, plan.callSites) + dynamic + split + platform,
            title,
            Messages.getQuestionIcon()
        ) == Messages.YES
        if (!confirmed) return
        val edits = plan.edits.map { KeyEdits.Edit(it.document, it.range, it.text) }
        if (KeyEdits.apply(project, edits, title, plan.reviews)) tellFallbacks(project, plan.fallbacks, title)
    }

    // --- Collection (read action) ---

    private fun collectEdits(
        project: Project,
        ref: I18nReference,
        lastSegment: String,
        newSegment: String,
        config: Config,
    ): Collected {
        // The same refusal as a level's and the MCP rename's: `save` never becomes an existing `cancel`.
        if (leafLevel(ref, config)?.isTaken(newSegment) == true) return Collected(emptyList(), emptyList(), conflict = true)
        val translations = ref.multiResolve(false).mapNotNull { it.element }.toSet()
        val codeEdits = codeUsages(project, ref, translations, lastSegment, config).mapNotNull { literal ->
            renamedLiteral(literal, lastSegment, newSegment, config)
        }
        val translationEdits = translations.flatMap { renamedProperties(it, lastSegment, newSegment, config) }
        // Each translation moves its own review, plural forms included: `item_one` → `product_one`.
        val reviews = translations.mapNotNull { translation ->
            ReviewMigration.moveOf(translation) { path ->
                val renamed = path.lastOrNull()?.let { renamedName(it, lastSegment, newSegment, config) }
                if (renamed == null) path else path.dropLast(1) + renamed
            }
        }
        val properties = translations.filter(TranslationPsi::isProperties).mapNotNull(TranslationPsi::deletableOf)
        return Collected(
            (codeEdits + translationEdits).distinct(), reviews.distinct(),
            platformCalls = KeyCallSites.platformCallsOf(properties), fallbacks = TranslationPsi.fallbacksLeft(properties),
        )
    }

    /**
     * The code literals whose reference resolves to the very translations [ref] resolves to.
     *
     * Found by searching the last segment as a word — every way of writing the key contains it —
     * then kept only when the literal's own reference lands on the same translation elements. That
     * check is what keeps `other:button.save`, a different key sharing the word, out of the rename.
     *
     * The search hands files to several threads at once, so the processor runs concurrently: the
     * usages go into a synchronized set, which a plain one cannot survive (adds racing a resize
     * corrupt it, and reading it back then throws at random). Its order no longer means anything,
     * which is fine: the edits are applied per document, from the end of the file backwards.
     */
    private fun codeUsages(
        project: Project,
        ref: I18nReference,
        translations: Set<PsiElement>,
        lastSegment: String,
        config: Config,
    ): List<PsiElement> {
        val usages: MutableSet<PsiElement> = Collections.synchronizedSet(linkedSetOf(ref.element))
        val languages = Extensions.LANG.extensionList
        PsiSearchHelper.getInstance(project).processElementsWithWord(
            { element, _ ->
                val (lang, literal) = languages.firstNotNullOfOrNull { lang -> lang.resolveLiteral(element)?.let { lang to it } }
                    ?: return@processElementsWithWord true
                val reference = listOfNotNull(literal, literal.parent)
                    .firstNotNullOfOrNull { candidate -> lang.references(candidate).filterIsInstance<I18nReference>().firstOrNull() }
                if (reference != null && reference.multiResolve(false).any { it.element in translations }) {
                    usages += reference.element
                }
                true
            },
            config.searchScope(project),
            lastSegment,
            UsageSearchContext.ANY,
            true
        )
        return usages.toList()
    }

    /** The edit renaming [literal]'s last segment, or null when it does not end with [lastSegment]. */
    private fun renamedLiteral(literal: PsiElement, lastSegment: String, newSegment: String, config: Config): KeyEdits.Edit? {
        val document = documentOf(literal) ?: return null
        val original = literal.text
        val quoted = original.length > 1 && original.first() in QUOTES && original.last() == original.first()
        val key = if (quoted) original.substring(1, original.length - 1) else original
        val renamed = renameLastSegment(key, lastSegment, newSegment, config) ?: return null
        val text = if (quoted) "${original.first()}$renamed${original.last()}" else renamed
        return KeyEdits.Edit(document, literal.textRange, text)
    }

    /**
     * The edits renaming the property holding [translation] (a value node), plural suffix kept; none
     * when that property is not named after [lastSegment]. A Symfony XLIFF unit names its key twice,
     * in its `resname` and its `<source>`: both are renamed, as is every line of a resource bundle writing the key.
     */
    private fun renamedProperties(translation: PsiElement, lastSegment: String, newSegment: String, config: Config): List<KeyEdits.Edit> {
        if (TranslationPsi.isProperties(translation)) {
            return PropertiesTranslationPsi.namesOf(translation).mapNotNull { (name, key) ->
                val document = documentOf(name) ?: return@mapNotNull null
                renamedName(key, lastSegment, newSegment, config)
                    ?.let { KeyEdits.Edit(document, name.textRange, PropertiesTranslationPsi.spelled(it, name.text)) }
            }
        }
        return TranslationPsi.nameElementsOf(translation).mapNotNull { renamedKeyElement(it, lastSegment, newSegment, config) }
    }

    /** The edit renaming the key [nameElement] writes, or null when it is not named after [lastSegment]. */
    private fun renamedKeyElement(nameElement: PsiElement, lastSegment: String, newSegment: String, config: Config): KeyEdits.Edit? {
        val document = documentOf(nameElement) ?: return null
        val raw = nameElement.text
        val quote = raw.firstOrNull()?.takeIf { it in QUOTES && raw.length > 1 && raw.last() == it }
        val renamed = renamedName(raw.unQuote(), lastSegment, newSegment, config) ?: return null
        val text = if (quote != null) "$quote$renamed$quote" else renamed
        return KeyEdits.Edit(document, nameElement.textRange, text)
    }

    // --- Helpers ---

    /** The property [name] renamed from [lastSegment] to [newSegment], plural suffix kept, or null when it is not named after it. */
    private fun renamedName(name: String, lastSegment: String, newSegment: String, config: Config): String? = when {
        name == lastSegment -> newSegment
        PluralKey.stripSuffix(name, config.pluralSeparator) == lastSegment -> newSegment + name.removePrefix(lastSegment)
        // A key written whole (`flat.key`, a Symfony catalogue read flattened): its last segment only.
        config.keySeparator.isNotEmpty() && !config.usesFlatKeys() && name.endsWith(config.keySeparator + lastSegment) ->
            name.dropLast(lastSegment.length) + newSegment
        else -> null
    }

    /**
     * [key] with its last segment [lastSegment] replaced by [newSegment], or null when the key does
     * not end with that segment. The segment must stand whole: after the key separator, after the
     * namespace separator, or alone (a key written under a hook's key prefix).
     */
    private fun renameLastSegment(key: String, lastSegment: String, newSegment: String, config: Config): String? {
        if (key == lastSegment) return newSegment
        val boundaries = listOfNotNull(
            config.keySeparator.takeUnless { config.usesFlatKeys() || it.isEmpty() },
            config.nsSeparator.takeIf { it.isNotEmpty() }
        )
        return boundaries.firstNotNullOfOrNull { separator ->
            if (key.endsWith(separator + lastSegment)) key.dropLast(lastSegment.length) + newSegment else null
        }
    }

    /** The segment a rename replaces: the key path's last level, or the whole path for flat keys. */
    private fun lastSegmentOf(key: String, config: Config): String {
        val path = if (config.nsSeparator.isNotEmpty() && key.contains(config.nsSeparator)) key.substringAfter(config.nsSeparator) else key
        if (config.usesFlatKeys() || config.keySeparator.isEmpty()) return path
        return path.substringAfterLast(config.keySeparator)
    }

    private fun documentOf(element: PsiElement): Document? =
        element.containingFile?.let { PsiDocumentManager.getInstance(element.project).getDocument(it) }

    /**
     * The key reference of the literal behind the constant whose name is under the caret, when a
     * translation call reads a key through it: `'common:button.save'` for `save` in `t(KEYS.save)`.
     *
     * A language reads the key at the call ([com.ibrahimdans.i18n.Lang.extractRawKey]) only when the
     * constant holds one string; its declaration is then reached through the IDE's own references
     * (an import followed, at most [MAX_HOPS] of them), and its literal must carry exactly one key
     * reference. Anything else — a qualifier, a variable, a constant no call reads — is null, and
     * left to the platform's rename.
     */
    private fun constantKeyReference(editor: Editor, psiFile: PsiFile): I18nReference? {
        val argument = psiFile.findElementAt(editor.caretModel.offset)?.parent ?: return null
        if (Extensions.LANG.extensionList.none { it.extractRawKey(argument) != null }) return null
        var target = argument.reference?.resolve()
        repeat(MAX_HOPS) {
            val declaration = target?.navigationElement ?: return null
            SyntaxTraverser.psiTraverser(declaration)
                .mapNotNull { element -> element.keyReference() }
                .distinctBy { it.element }
                .let { found -> if (found.isNotEmpty()) return found.singleOrNull() }
            // An import specifier is a reference of its own, to the declaration it imports.
            val next = (declaration as? PsiPolyVariantReference)?.multiResolve(false)?.firstNotNullOfOrNull { it.element }
                ?: declaration.reference?.resolve()
            if (next == null || next == declaration) return null
            target = next
        }
        return null
    }

    /**
     * Finds the I18nReference on the PSI element at the caret position, if any.
     */
    private fun findI18nReference(editor: Editor, psiFile: PsiFile): I18nReference? {
        val offset = editor.caretModel.offset
        val element = psiFile.findElementAt(offset) ?: return null
        // The reference is on the parent literal element
        val literal = element.parent ?: element
        return literal.keyReference()
            ?: element.keyReference()
            // A key whose token asks no reference contributor (Twig): the language gives its reference.
            ?: Extensions.LANG.extensionList.firstNotNullOfOrNull { lang ->
                lang.resolveLiteral(element)?.let { lang.references(it).filterIsInstance<I18nReference>().firstOrNull() }
            }
    }

    private companion object {
        val QUOTES = setOf('"', '\'', '`')

        /** Imports and re-exports followed from a constant's name to its declaration. */
        const val MAX_HOPS = 8
    }
}
