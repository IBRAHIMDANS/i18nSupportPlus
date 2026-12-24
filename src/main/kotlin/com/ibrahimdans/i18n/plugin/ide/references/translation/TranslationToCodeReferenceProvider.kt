package com.ibrahimdans.i18n.plugin.ide.references.translation

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.extensions.technology.paraglide.ParaglideOutdir
import com.ibrahimdans.i18n.extensions.technology.symfony.SymfonyCatalogue
import com.ibrahimdans.i18n.extensions.technology.symfony.SymfonyTranslations
import com.ibrahimdans.i18n.Lang
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.tree.KeyComposer
import com.ibrahimdans.i18n.plugin.tree.Separators
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import com.ibrahimdans.i18n.plugin.utils.ownerOf
import com.ibrahimdans.i18n.plugin.utils.keyScopeOf
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.ibrahimdans.i18n.plugin.utils.usageScope
import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.ResolveResult
import com.intellij.psi.search.PsiSearchHelper
import com.ibrahimdans.i18n.plugin.ide.inspection.IndirectKeyUsages
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileScope
import java.util.Collections.synchronizedList
@Service
internal class TranslationToCodeReferenceProvider : KeyComposer<PsiElement> {

    /**
     * @param element PsiElement to get references of.
     * @param textRange TextRange to highlight
     */
    fun getReferences(element: PsiElement, textRange: TextRange, parents: List<String>): List<PsiReference> {
        val project = element.project
        val config = Settings.getInstance(project).config()
        symfonyDomainOf(element)?.let { domain -> return symfonyReferences(element, textRange, parents.drop(1), domain, config) }
        // A scope file (Transloco) is named after its locale: its keys are written `scope.key`.
        val scope = element.containingFile?.let(::keyScopeOf)
        val key = composeKey(
            if (scope != null) listOf(scope) + parents.drop(1) else parents,
            Separators(config.nsSeparator, config.keySeparator, config.pluralSeparator),
            config.defaultNamespaces() + Extensions.TECHNOLOGY.extensionList.flatMap {it.cfgNamespaces()},
            false,
            config.firstComponentNs || scope != null
        )
        // On every key: resolving reads the index of the code's usages, one look-up per key. It was
        // kept to the keys written in few files while each resolve searched the project for the
        // key's words, which left a popular key without Ctrl+click or Find Usages to its calls.
        return listOf(TranslationToCodeReference(element, textRange, key))
    }

    /** The domain of the Symfony catalogue holding [element], or null outside one. */
    private fun symfonyDomainOf(element: PsiElement): String? {
        val file = element.containingFile?.originalFile?.virtualFile ?: return null
        if (!SymfonyTranslations.isCatalogue(element.project, file)) return null
        return SymfonyCatalogue.parse(file.name)?.domain
    }

    /**
     * A Symfony call never writes the domain in the key — `trans('key', [], 'admin')` — so the bare key
     * is searched for, and the calls kept are those reading it from [domain].
     */
    private fun symfonyReferences(element: PsiElement, textRange: TextRange, path: List<String>, domain: String, config: Config): List<PsiReference> {
        val key = path.joinToString(config.keySeparator)
        if (key.isEmpty()) return emptyList()
        return listOf(TranslationToCodeReference(element, textRange, key, listOf(domain)))
    }
}

/**
 * Accumulates the call sites naming [key].
 *
 * [key] carries no namespace: what the call site writes before the namespace separator is
 * compared with [namespaces] instead, so an accumulator can tell `navigation:menu.profile`
 * from `common:menu.profile`. An empty [namespaces] switches that check off, which is what a
 * caller that cannot know the namespace passes. A call site under a hook also reaches the
 * [fallbacks] — i18next's `fallbackNS` — once its hook's namespaces lack the key.
 */
class ReferencesAccumulator(
    private val key: String,
    private val separators: Separators = Separators(":", ".", "."),
    private val namespaces: List<String> = emptyList(),
    private val fallbacks: List<String> = emptyList(),
) {

    private val res = synchronizedList(mutableListOf<PsiElement>())

    /**
     * Processing function for PsiSearchHelper
     */
    fun process() = {
        entry: PsiElement, _:Int ->
        // Paraglide's generated code names every message: never a use (see ParaglideOutdir).
        val generated = entry.containingFile?.virtualFile?.let(ParaglideOutdir::contains) == true
        val languages = Extensions.LANG.extensionList
        // An Angular marker names its key inside metadata (`:@@home.title:Welcome`): its id is compared.
        val angularId = languages.firstNotNullOfOrNull { it.metadataKeyOf(entry) }
        val text = angularId ?: entry.text.unQuote()
        if (!generated && namesKey(text) && underExpectedNamespace(entry, text, languages) &&
            entry.containingFile?.let(TranslationFileScope::isTranslationsInCode) != true) {
            if (angularId != null) res.add(entry)
            else languages.stream().map {lang -> lang.resolveLiteral(entry)}.filter {it!=null}.findFirst().ifPresent { res.add(it) }
        }
        true
    }

    /**
     * True when [text] names [key] — its own namespace, if it writes one, set aside.
     *
     * The match is a prefix one on purpose: a key naming an *object* (`menu`) is reached by
     * every call under it (`menu.home`), which is how navigation from a parent node finds its
     * children's call sites. What it must not do is cross a segment: `menu.home` used to match
     * `menu.homePage` and `menu.homeIcon`, so the *Usage* column counted calls to neighbouring
     * keys and a genuinely dead key could be reported as used. Whatever follows the prefix is
     * now required to start a new segment — or to be nothing at all.
     *
     * Only the key separator opens a segment. A plural suffix is deliberately *not* a
     * boundary: `processElementsWithWord` matches whole words, so a call site spelling the
     * form out (`t('cart.item_other')`) never reaches this filter in the first place — while
     * accepting the configured plural separator here would let `menu.home-page` back in
     * through the default `-`, which is the very hole this closes.
     */
    private fun namesKey(text: String): Boolean {
        val written = if (text.contains(separators.ns)) text.substringAfter(separators.ns) else text
        if (!written.startsWith(key)) return false
        val rest = written.substring(key.length)
        return rest.isEmpty() || rest.startsWith(separators.key)
    }

    /**
     * True when the call site works in one of [namespaces].
     *
     * The namespace it writes wins; with none written, the one its `useTranslation` declares
     * is read through [Lang.extractRawKey] — the same extraction annotation and completion go
     * through. A call site declaring nothing at all is accepted: reporting a live key as an
     * orphan is the error worth avoiding, and a file whose hook cannot be resolved would
     * otherwise lose every usage it holds.
     */
    private fun underExpectedNamespace(entry: PsiElement, text: String, languages: List<Lang>): Boolean {
        if (namespaces.isEmpty()) return true
        if (text.contains(separators.ns)) return text.substringBefore(separators.ns) in namespaces
        val declared = languages.firstNotNullOfOrNull { it.extractRawKey(entry)?.arguments?.ifEmpty { null } }
        return declared == null || declared.any { it in namespaces } || fallbacks.any { it in namespaces }
    }

    /**
     * Returns collected entries
     */
    fun entries(): Collection<PsiElement> = res
}

/**
 * Reference to key usage for translation file
 */
/**
 * [namespaces], when given, are those the call sites must read [composedKey] from, which then carries
 * none: a Symfony catalogue's domain, an argument of the call rather than a part of the key.
 */
class TranslationToCodeReference(
    element: PsiElement,
    textRange: TextRange,
    val composedKey: String,
    private val namespaces: List<String>? = null,
) : PsiReferenceBase<PsiElement>(element, textRange), PsiPolyVariantReference {

    /**
     * What uses [composedKey], read from the index of the code's usages ([CodeUsageIndexService])
     * and found again in their files: one look-up per key, where each resolve searched the project
     * for the key's words. The same places Code Vision counts — the calls naming it, those reading it
     * through a hook's key prefix, a key scope or an i18next context, and the translation values
     * linking to it —, so a key showing a usage leads to it. A Symfony key ([namespaces] given) is
     * read from its domain, an argument of the call: only the calls naming it are looked up.
     *
     * Before the index was ever built, on the event dispatch thread — a Ctrl+click in the
     * translation file opening the project —, the key's words are searched for instead: building
     * the index there would freeze the IDE for as long as reading the whole project takes.
     */
    fun findRefs(): Collection<PsiElement> {
        val project = element.project
        val config = Settings.getInstance(project).config()
        val separators = Separators(config.nsSeparator, config.keySeparator, config.pluralSeparator)
        // The composed key carries its namespace only when it is not a default one; a key composed
        // without a namespace is one of the defaults — which is what a bare call site works under.
        val namespace = composedKey.substringBefore(separators.ns, "")
        val (bareKey, readFrom) = if (namespaces != null) composedKey to namespaces
            else composedKey.substringAfter(separators.ns) to (if (namespace.isEmpty()) config.defaultNamespaces() else listOf(namespace))
        val index = CodeUsageIndexService.getInstance(project)
        if (!index.isBuilt && ApplicationManager.getApplication().isDispatchThread) {
            return if (fewOccurrences()) searchRefs(bareKey, separators, readFrom) else emptyList()
        }
        // In a monorepo, the code of the module owning this translation file only.
        val module = ModuleSources.ownerOf(project, element.containingFile?.virtualFile)
        val usages = if (namespaces != null) index.calls(bareKey, readFrom, module)
            else index.usages(listOf(composedKey), module)[composedKey]?.all.orEmpty()
        return index.elementsOf(usages).distinct()
    }

    /**
     * Whether the key's words are written in few files: the search on the event dispatch thread is
     * kept to them, a popular key's freezing the IDE for as long as it resolves every candidate.
     */
    @Suppress("DEPRECATION")
    private fun fewOccurrences(): Boolean {
        val project = element.project
        val scope = ModuleSources.usageScope(project, element.containingFile?.virtualFile)
        return PsiSearchHelper.getInstance(project).isCheapEnoughToSearch(composedKey, scope, null) ==
            PsiSearchHelper.SearchCostResult.FEW_OCCURRENCES
    }

    /** [findRefs] by a search of the key's words. */
    private fun searchRefs(bareKey: String, separators: Separators, readFrom: List<String>): Collection<PsiElement> =
        ProgressManager.getInstance().runProcess(
            Computable {
                val project = element.project
                val accumulator = ReferencesAccumulator(bareKey, separators, readFrom)
                PsiSearchHelper.getInstance(project).processElementsWithWord(
                    accumulator.process(),
                    ModuleSources.usageScope(project, element.containingFile?.virtualFile),
                    composedKey,
                    IndirectKeyUsages.keySearchContext(project),
                    true
                )
                accumulator.entries()
            },
            DaemonProgressIndicator()
        )

    override fun resolve(): PsiElement? = multiResolve(false).firstOrNull()?.element

    /**
     * Only a call site of the code is a target: a search for the references to a translation key —
     * Rename, the platform's usage search — meets this reference in every locale file writing the
     * key's words, and answers without reading the index nor finding each call again.
     */
    override fun isReferenceTo(target: PsiElement): Boolean {
        val type = target.containingFile?.fileType ?: return false
        return CodeUsageIndexService.isCodeType(type) && super.isReferenceTo(target)
    }

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> =
            findRefs()
                    .map {property -> PsiElementResolveResult(property) }
                    .toTypedArray()
}
