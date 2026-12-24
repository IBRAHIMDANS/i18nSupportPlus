package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.IdeI18nRegistry
import com.ibrahimdans.i18n.Lang
import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.extensions.localization.arb.ArbMetadata
import com.ibrahimdans.i18n.extensions.localization.properties.PropertiesTranslationPsi
import com.ibrahimdans.i18n.extensions.technology.paraglide.ParaglideOutdir
import com.ibrahimdans.i18n.extensions.technology.paraglide.ParaglideTechnology
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import com.ibrahimdans.i18n.plugin.ide.references.code.I18nReference
import com.ibrahimdans.i18n.plugin.ide.references.code.keyReference
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.settings.searchScope
import com.ibrahimdans.i18n.plugin.ide.toolwindow.KeySpelling
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationFileRouting
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.review.ReviewMigration
import com.ibrahimdans.i18n.plugin.review.ReviewMove
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.FallbackNamespaces
import com.ibrahimdans.i18n.plugin.utils.IdeWorkspace
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.ModulePresets
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlElement
import java.util.concurrent.ConcurrentHashMap

/**
 * Renames an intermediate level of a key path — `button` in `button.save`, so that every key under
 * `button.*` moves to `actions.*` — in every locale and at every call site, in one undo.
 *
 * A level is [path] in [namespaces] (the key's own, or the default ones for a key naming none). What
 * changes:
 *  - the property at [path] in every translation file of those namespaces — in a `.properties` file, whose
 *    keys are written whole, every key below it. When the format of one of them has no name to rewrite,
 *    nothing is renamed ([Plan.unsupported]);
 *  - each code literal whose key resolves under that property, rewritten at that one segment, however
 *    it is written: `common:button.save`, `button.save` under `useTranslation('common')`;
 *  - a hook's `keyPrefix` going through the level (`useTranslation('common', { keyPrefix: 'button' })`),
 *    so the `t('save')` calls under it keep resolving without being touched — also when the hook
 *    reads the level from i18next's `fallbackNS`, unless the level exists in another namespace it
 *    reads: no single prefix suits its calls then, and it is listed in the confirmation ([Plan.splitPrefixes]).
 * Nothing else: `other:button.save` and `form.button.save` resolve elsewhere and are left alone.
 *
 * Keys built at runtime (`` t(`button.${action}`) ``) cannot be rewritten: they are listed in the
 * confirmation. A level whose new name already exists next to it is refused rather than merged.
 *
 * The reviews of every key under the level follow it ([Plan.reviews]), per locale and module.
 *
 * A level naming a plural group (`itemCount` for `itemCount_one` / `itemCount_other`) moves every
 * form, suffixes kept. Where keys are flat, a level is a whole key (`home.title`): it is never cut
 * at the key separator.
 */
internal class KeyLevelRename(
    private val project: Project,
    private val namespaces: List<String>,
    val path: List<String>,
    private val config: Config,
    private val caller: PsiElement,
    /** The files to rename the level in, when the caller has them; else those of [namespaces] as [caller] reads them. */
    given: List<LocalizationSource>? = null,
) {

    /** One text replacement, gathered under a read action and applied in the write action. */
    data class Edit(val document: Document, val range: TextRange, val text: String)

    /**
     * What renaming the level to a new name does, or why it cannot. [reviews] moves the reviews of
     * the keys under the level, to be applied in the same command as [edits]. [splitPrefixes] are the
     * key prefixes whose calls read the level from several namespaces: some of them lose their key.
     * [unsupported]: the files holding the level in a format that cannot rename it, for which there are no edits.
     * [platformCalls]: the calls of a resource bundle's keys that are not rewritten ([KeyCallSites.platformCallsOf]).
     * [fallbacks]: the default files of a resource bundle still holding the old names ([TranslationPsi.fallbacksLeft]).
     */
    data class Plan(
        val edits: List<Edit>,
        val files: Int,
        val callSites: Int,
        val dynamicUsages: List<String>,
        val conflict: Boolean,
        val reviews: List<ReviewMove> = emptyList(),
        val splitPrefixes: List<String> = emptyList(),
        val unsupported: List<String> = emptyList(),
        val platformCalls: List<String> = emptyList(),
        val fallbacks: Map<String, List<String>> = emptyMap(),
    )

    val levelName: String get() = path.last()

    private val sources: List<LocalizationSource> by lazy { given ?: project.service<LocalizationSourceService>().findSources(namespaces, caller) }

    /**
     * The level's property value in each source holding it: the nodes the rename moves. None when a source
     * inherits it: the name is then written under another key, and every key inheriting it would change.
     */
    private val levelNodes: List<PsiElement> by lazy {
        if (levelTrees.any { it.isInherited() }) emptyList() else levelTrees.map { it.value() }
    }

    /** The names of each `.properties` key the rename moves, with the key: the whole of it, see [PropertiesTranslationPsi.namesOf]. */
    private val propertyNames: Map<PsiElement, List<Pair<PsiElement, String>>> by lazy {
        levelNodes.filter(TranslationPsi::isProperties)
            .associateWith { PropertiesTranslationPsi.namesOf(it, path.joinToString(separator.orEmpty()), separator.orEmpty()) }
    }

    private val renamedProperties: Set<PsiElement> by lazy {
        propertyNames.values.flatten().mapNotNullTo(mutableSetOf()) { (name, _) -> name.parent }
    }

    private val parentNodes: Set<PsiElement> by lazy {
        if (path.size < 2) emptySet() else sources.flatMap { treesAt(it, path.dropLast(1)) }.mapTo(mutableSetOf()) { it.value() }
    }

    private val levelTrees: List<Tree<PsiElement>> by lazy { sources.flatMap { source -> treesAt(source, path) } }

    /** The files inheriting the level: why a [plan] renames nothing. Needs a read action. */
    fun inheritingFiles(): List<String> = TranslationPsi.fileNames(levelTrees.filter { it.isInherited() }.map { it.value() })

    /** The separator a written key is cut at, or null when keys are flat and a key is one segment. */
    private val separator: String? = config.keySeparator.takeUnless { config.usesFlatKeys() || it.isEmpty() }

    /**
     * Whether [newName] is already taken next to the level — a key, a level or a plural group of that
     * name — in one of its sources: a rename to it would merge two keys. Needs a read action.
     */
    fun isTaken(newName: String): Boolean = sources.any { treesAt(it, path.dropLast(1) + newName).isNotEmpty() }

    /** Builds the plan for [newName]; needs a read action. */
    fun plan(newName: String): Plan {
        val conflict = isTaken(newName)
        if (conflict || levelNodes.isEmpty()) return Plan(emptyList(), levelNodes.size, 0, emptyList(), conflict)
        val editsByNode = levelNodes.associateWith { renamedNames(it, newName) }
        val unsupported = TranslationPsi.fileNames(editsByNode.filterValues { it.isEmpty() }.keys)
        if (unsupported.isNotEmpty()) return Plan(emptyList(), 0, 0, emptyList(), false, unsupported = unsupported)
        val fileEdits = editsByNode.values.flatten() + levelNodes.mapNotNull { renamedArbBlock(it, newName) }
        val found = codeEdits(newName)
        return Plan(
            (fileEdits + found.edits).distinct(), fileEdits.map { it.document }.distinct().size, found.edits.size, found.dynamic, false,
            reviewMoves(newName), found.splitPrefixes, platformCalls = KeyCallSites.platformCallsOf(renamedProperties),
            fallbacks = TranslationPsi.fallbacksLeft(renamedProperties),
        )
    }

    /** The node at [keyPath] in [source], or the forms of the plural group it names. */
    private fun treesAt(source: LocalizationSource, keyPath: List<String>): List<Tree<PsiElement>> =
        Resolver.resolve(keyPath.map { Literal(it) }, source, config.pluralSeparator)
            .filter { it.unresolved.isEmpty() }
            .mapNotNull { it.element }

    /** The moves of the reviews of the renamed keys; a `.properties` key is filed whole. */
    private fun reviewMoves(newName: String): List<ReviewMove> {
        val (bundles, others) = levelNodes.partition(TranslationPsi::isProperties)
        val nested = others.mapNotNull { node ->
            ReviewMigration.moveOf(node) { it.dropLast(1) + (renamed(it.last(), newName) ?: it.last()) }
        }
        val whole = bundles.flatMap { propertyNames[it].orEmpty() }.mapNotNull { (name, key) ->
            ReviewMigration.moveOf(name) { it.dropLast(1) + (renamed(key, newName) ?: key) }
        }
        return (nested + whole).distinct()
    }

    /**
     * The key [name] of the level renamed: the level's own, or one of its plural forms, suffix kept, after the
     * levels it is written with where keys are whole (`flat.key`). Null when it is not named after the level.
     */
    private fun renamed(name: String, newName: String): String? {
        val levels = path.dropLast(1)
        val start = levels.indices.map { levels.drop(it).joinToString("") { level -> level + separator.orEmpty() } }
            .firstOrNull { name.startsWith(it + levelName) }.orEmpty()
        if (!name.startsWith(start + levelName)) return null
        return start + newName + name.substring(start.length + levelName.length)
    }

    /**
     * The edits renaming the level where [node], its value in one file, is named; none when its format has no
     * name to rewrite, or writes the level inside whole keys, which are not all known here.
     */
    private fun renamedNames(node: PsiElement, newName: String): List<Edit> {
        if (TranslationPsi.isProperties(node)) {
            return propertyNames[node].orEmpty().mapNotNull { (name, key) ->
                val document = documentOf(name) ?: return@mapNotNull null
                renamed(key, newName)?.let { Edit(document, name.textRange, PropertiesTranslationPsi.spelled(it, name.text)) }
            }
        }
        // A level written inside whole keys (`home.title: …`) has the value of the level above it, whose name is not its own.
        if (node in parentNodes) return emptyList()
        return TranslationPsi.nameElementsOf(node).mapNotNull { renamedName(it, newName) }
    }

    private fun renamedName(nameElement: PsiElement, newName: String): Edit? {
        val document = documentOf(nameElement) ?: return null
        val raw = nameElement.text
        val quote = raw.firstOrNull()?.takeIf { it in QUOTES && raw.length > 1 && raw.last() == it }
        val name = if (quote != null) raw.substring(1, raw.length - 1) else raw
        val written = if (nameElement is XmlElement) StringUtil.escapeXmlEntities(newName) else newName
        // An escape spells the name another way: the level is known to be this one.
        val renamed = (if ('\\' in name) written else renamed(name, written)) ?: return null
        // `home.title` is one key of the level `home`: renaming it alone would split the level.
        if (separator != null && renamed.substringAfterLast(written, "").startsWith(separator)) return null
        return Edit(document, nameElement.textRange, if (quote != null) "$quote$renamed$quote" else renamed)
    }

    /** The `@key` block of a Flutter ARB key renamed with it, or null when the key has none. */
    private fun renamedArbBlock(node: PsiElement, newName: String): Edit? {
        val key = TranslationPsi.propertyOf(node, strict = false) ?: return null
        val block = ArbMetadata.blockOf(key) ?: return null
        val document = documentOf(block.nameElement) ?: return null
        val renamed = renamed(TranslationPsi.nameOf(key) ?: return null, newName) ?: return null
        return Edit(document, block.nameElement.textRange, "\"${ArbMetadata.renamedBlock(renamed)}\"")
    }

    private class Found(val edits: List<Edit>, val dynamic: List<String>, val splitPrefixes: List<String>)

    /**
     * The code literals and key prefixes to rewrite, found by searching the level's name as a word —
     * every spelling of a key under the level writes it, as does a key prefix going through it.
     */
    private fun codeEdits(newName: String): Found {
        // Concurrent sets: the search calls the processor from several threads at once.
        val edits: MutableSet<Edit> = ConcurrentHashMap.newKeySet()
        val dynamic: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val splitPrefixes: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val fallbacks = FallbackNamespaces.of(IdeWorkspace(project), config, IdeI18nRegistry)
        val languages = Extensions.LANG.extensionList
        val sites = languages.mapNotNull { it.renameSites() }
        val parser = RawKeyParser(project)
        PsiSearchHelper.getInstance(project).processElementsWithWord(
            { element, _ ->
                // Paraglide's generated code names every message: rewritten at its next compilation, never edited.
                if (element.containingFile?.virtualFile?.let(ParaglideOutdir::contains) == true) return@processElementsWithWord true
                // Paraglide's `m.hello` holds no reference: its key, read from the member, is rewritten in place.
                sites.firstNotNullOfOrNull { it.messageMemberAt(element) }?.let { member ->
                    memberEdit(member, newName, sites)?.let(edits::add)
                    return@processElementsWithWord true
                }
                // A key prefix is no key: no language resolves it as one, so it is looked at as found.
                sites.firstNotNullOfOrNull { it.keyPrefixAt(element, path, newName, config) }?.let { prefix ->
                    val own = prefix.namespace?.let { listOf(it) } ?: config.defaultNamespaces()
                    val readsLevel = own.any { it in namespaces } || prefix.namespace == null && namespaces.isEmpty()
                    if (!readsLevel && fallbacks.none { it in namespaces }) return@let
                    val split = namespaces.isNotEmpty() && (own + fallbacks).any { it !in namespaces && holdsLevel(it) }
                    if (readsLevel || !split) editOf(prefix.rewrite)?.let(edits::add)
                    if (split) splitPrefixes += locationOf(prefix.rewrite.element)
                }
                val literal = languages.firstNotNullOfOrNull { it.resolveLiteral(element) }
                if (literal != null) {
                    val reference = listOfNotNull(literal, literal.parent)
                        .firstNotNullOfOrNull { candidate -> candidate.keyReference() }
                        // A key whose token asks no reference contributor (Twig): the language gives its reference.
                        ?: languages.firstNotNullOfOrNull { it.references(literal).filterIsInstance<I18nReference>().firstOrNull() }
                    if (reference != null) {
                        if (reference.element.text.contains(DYNAMIC)) {
                            if (writesLevel(reference.element.text.unQuote())) dynamic += locationOf(reference.element)
                        } else if (reference.multiResolve(false).any { result -> result.element?.let(::underLevel) == true }) {
                            literalEdit(reference.element, newName, languages, parser)?.let(edits::add)
                        }
                    }
                }
                true
            },
            config.searchScope(project),
            searchWord,
            UsageSearchContext.ANY,
            true
        )
        return Found(edits.toList(), dynamic.sorted(), splitPrefixes.sorted())
    }

    /**
     * The word the code search looks for: the level's name, or its longest word when it holds
     * other characters — a flat key such as `home.title` is no word of the index.
     */
    private val searchWord: String get() = levelName.split(NON_WORD).maxByOrNull { it.length }?.takeIf { it.isNotEmpty() } ?: levelName

    /** Whether [namespace], not a renamed one, holds a level of the same path. */
    private fun holdsLevel(namespace: String): Boolean =
        project.service<LocalizationSourceService>().findSources(listOf(namespace), caller)
            .any { source -> treesAt(source, path).any { it.value() !in levelNodes } }

    private fun underLevel(element: PsiElement): Boolean =
        if (TranslationPsi.isProperties(element)) element in renamedProperties || element.parent in renamedProperties
        else levelNodes.any { PsiTreeUtil.isAncestor(it, element, false) }

    /** True when a dynamic key's static text spells the level at its place: `button.${action}`. */
    private fun writesLevel(key: String): Boolean {
        val bare = if (config.nsSeparator.isNotEmpty() && key.contains(config.nsSeparator)) key.substringAfter(config.nsSeparator) else key
        val segments = separator?.let { bare.split(it) } ?: listOf(bare)
        return segments.size > path.size - 1 && segments.take(path.size) == path
    }

    /**
     * The edit rewriting [literal]'s segment at the level, or null when the level is not written in
     * it — under a key prefix going through the level, the prefix is what changes.
     */
    private fun literalEdit(literal: PsiElement, newName: String, languages: List<Lang>, parser: RawKeyParser): Edit? {
        val rawKey = languages.firstNotNullOfOrNull { it.extractRawKey(literal) } ?: return null
        val fullKey = parser.parse(rawKey, literal) ?: return null
        val prefixSize = fullKey.keyPrefix.size
        val levelIndex = path.size - 1
        // The parsed key starts with its hook's key prefix already.
        val fullPath = fullKey.compositeKey.map { it.text }
        if (fullPath.size <= levelIndex || fullPath.take(path.size) != path || levelIndex < prefixSize) return null

        val text = literal.text
        val quoted = text.length > 1 && text.first() in QUOTES && text.last() == text.first()
        val key = if (quoted) text.substring(1, text.length - 1) else text
        val nsPart = writtenNamespaceOf(key, fullKey, config)
        val written = key.removePrefix(nsPart)
        val segments = (separator?.let { written.split(it) } ?: listOf(written)).toMutableList()
        val writtenIndex = levelIndex - prefixSize
        if (segments.getOrNull(writtenIndex) != levelName) return null
        segments[writtenIndex] = newName
        val renamed = nsPart + segments.joinToString(separator ?: "")
        val document = documentOf(literal) ?: return null
        return Edit(document, literal.textRange, if (quoted) "${text.first()}$renamed${text.last()}" else renamed)
    }

    /**
     * The edit rewriting the message member [member] when its key goes through the level — Paraglide's
     * `m.hello` → `m.greeting` — in the form the language spells it; null when the level is not in it.
     */
    private fun memberEdit(member: PsiElement, newName: String, sites: List<KeyRenameSites>): Edit? {
        val key = sites.firstNotNullOfOrNull { it.messageKeyOf(member) } ?: return null
        val segments = if (config.keySeparator.isEmpty()) mutableListOf(key) else key.split(config.keySeparator).toMutableList()
        if (segments.size < path.size || segments.take(path.size) != path) return null
        segments[path.size - 1] = newName
        val renamed = segments.joinToString(config.keySeparator)
        return sites.firstNotNullOfOrNull { it.messageMemberRewrite(member, renamed) }?.let(::editOf)
    }

    private fun editOf(rewrite: KeyRenameSites.Rewrite): Edit? =
        documentOf(rewrite.element)?.let { Edit(it, rewrite.element.textRange, rewrite.text) }

    private fun documentOf(element: PsiElement): Document? =
        element.containingFile?.let { PsiDocumentManager.getInstance(element.project).getDocument(it) }

    private fun locationOf(element: PsiElement): String {
        val file = element.containingFile
        val line = documentOf(element)?.getLineNumber(element.textRange.startOffset)?.plus(1)
        return if (line != null) "${file.name}:$line" else file.name
    }

    private object Resolver : CompositeKeyResolver<PsiElement>

    companion object {
        private val QUOTES = setOf('"', '\'', '`')
        private const val DYNAMIC = "\${"
        private val NON_WORD = Regex("[^A-Za-z0-9_$]+")
        private const val PARAGLIDE = "paraglide"

        /**
         * The key or namespace separator [name] holds, or null. A rename changes one segment: a new
         * name holding a separator would be written as one literal property that no call reads back.
         * Flat keys hold separators as plain characters, so nothing is refused there.
         */
        fun separatorIn(name: String, config: Config): String? =
            if (config.usesFlatKeys()) null
            else listOf(config.keySeparator, config.nsSeparator).firstOrNull { it.isNotEmpty() && name.contains(it) }

        /**
         * The namespace [key], read as [fullKey], starts with, its separator included: `common:`, or Laravel's
         * `messages.`, written like a level of the key. Empty when the key writes none.
         */
        fun writtenNamespaceOf(key: String, fullKey: FullKey, config: Config): String {
            val namespace = fullKey.ns?.text ?: return ""
            val separator = config.keySeparator
            if (separator.isNotEmpty() && !config.usesFlatKeys() && key.startsWith(namespace + separator) &&
                // Under a hook's namespace `button`, `button.save` may be a level of that name.
                key.split(separator).size > fullKey.compositeKey.size - fullKey.keyPrefix.size
            ) return namespace + separator
            return if (config.nsSeparator.isNotEmpty() && key.contains(config.nsSeparator)) key.substringBefore(config.nsSeparator) + config.nsSeparator else ""
        }

        /**
         * The first character of [name] that would break one of the texts a rename rewrites, given as
         * they are written now ([originals]): a backslash, read as an escape, or a quote — the one
         * closing a quoted text, any of them in a bare one (a YAML key, a JavaScript property name).
         * Null when [name] can be written as is everywhere.
         */
        fun unwritableChar(name: String, originals: Collection<String>): Char? {
            val forbidden = originals.flatMapTo(mutableSetOf('\\')) { original ->
                val quote = original.firstOrNull()?.takeIf { it in QUOTES && original.length > 1 && original.last() == it }
                if (quote != null) setOf(quote) else QUOTES
            }
            return name.firstOrNull { it in forbidden }
        }

        /** The leaf the message member at [element] names (Paraglide's `m.key`), to rename; null off a member. */
        fun ofParaglideMember(element: PsiElement): KeyLevelRename? {
            val sites = Extensions.LANG.extensionList.mapNotNull { it.renameSites() }
            val member = sites.firstNotNullOfOrNull { it.messageMemberAt(element) } ?: return null
            val key = sites.firstNotNullOfOrNull { it.messageKeyOf(member) } ?: return null
            val config = Settings.getInstance(member.project).config()
            val path = if (config.keySeparator.isEmpty()) listOf(key) else key.split(config.keySeparator)
            // A message file has no namespace: an empty list lets the lookup reach every message file.
            return KeyLevelRename(member.project, emptyList(), path, config, member)
        }

        /** Whether [file] belongs to a Paraglide project: its module's preset says so, or an inlang project exists. */
        fun isParaglideProject(file: PsiFile): Boolean =
            ModulePresets.presetOf(file) == PARAGLIDE || ParaglideTechnology.projects(file.project).isNotEmpty()

        /**
         * The level [property] stands for — a key-value of a translation file, holding other keys or
         * a value — in that file's namespace, or null when the file is no translation source.
         * [plural] names the group of a plural form instead: `itemCount` for `itemCount_one`.
         */
        fun inTranslationFile(property: PsiElement, plural: Boolean = false): KeyLevelRename? {
            val file = property.containingFile ?: return null
            val source = TranslationFileScope.sourceOf(file) ?: return null
            val config = Settings.getInstance(file.project).config()
            val path = TranslationFileKeys.pathOf(property).takeIf { it.isNotEmpty() }
                ?.let { if (plural) it.dropLast(1) + PluralKey.stripSuffix(it.last(), config.pluralSeparator) else it } ?: return null
            // A Paraglide message file is named after its locale, not a namespace: every locale's file must follow.
            if (isParaglideProject(file)) return KeyLevelRename(file.project, emptyList(), path, config, file)
            val namespace = TranslationDataLoader.extractNamespace(source, config.defaultNamespaces().first())
            return KeyLevelRename(file.project, listOf(namespace), path, config, file)
        }

        /**
         * The level [key] names, a key or a group of keys as the table spells it, in the files of its namespace
         * among [sources]; null when none writes it. [plural] names the group of a plural form instead.
         */
        fun ofKey(project: Project, sources: List<LocalizationSource>, key: String, plural: Boolean = false): KeyLevelRename? {
            val config = Settings.getInstance(project).config()
            val path = KeySpelling.segmentsOf(key, config)
                .let { if (plural) it.dropLast(1) + PluralKey.stripSuffix(it.last(), config.pluralSeparator) else it }
            val candidates = TranslationFileRouting.filesOf(key, sources, config)
            val (source, file) = candidates.firstNotNullOfOrNull { source ->
                Resolver.resolve(path.map { Literal(it) }, source, config.pluralSeparator)
                    .firstOrNull { it.unresolved.isEmpty() && it.element?.isInherited() == false }
                    ?.element?.value()?.containingFile?.let { source to it }
            } ?: return null
            if (isParaglideProject(file)) return KeyLevelRename(project, emptyList(), path, config, file)
            val default = config.defaultNamespaces().first()
            val namespace = TranslationDataLoader.extractNamespace(source, default)
            val given = candidates.filter { TranslationDataLoader.extractNamespace(it, default) == namespace }
            return KeyLevelRename(project, listOf(namespace), path, config, file, given)
        }
    }
}
