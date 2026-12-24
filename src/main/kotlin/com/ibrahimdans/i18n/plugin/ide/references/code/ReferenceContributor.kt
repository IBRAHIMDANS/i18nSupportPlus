package com.ibrahimdans.i18n.plugin.ide.references.code

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.plugin.factory.ReferenceAssistant
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.parser.RawKeyParser
import com.ibrahimdans.i18n.plugin.tree.CompositeKeyResolver
import com.ibrahimdans.i18n.plugin.tree.PropertyReference
import com.ibrahimdans.i18n.plugin.utils.LocaleSpellings
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.ibrahimdans.i18n.plugin.utils.LocaleMatching
import com.ibrahimdans.i18n.plugin.utils.isQuoted
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.ibrahimdans.i18n.plugin.utils.whenMatches
import com.intellij.openapi.components.service
import com.intellij.openapi.util.TextRange
import com.intellij.psi.*
import com.intellij.util.ProcessingContext

/**
 * Data class
 */
data class ReferenceDescriptor(val reference: PropertyReference<PsiElement>, val host: PsiElement?)

/**
 * I18nReference to translation
 */
class I18nReference(element: PsiElement, textRange: TextRange, val references: List<ReferenceDescriptor>) : PsiReferenceBase<PsiElement>(element, textRange), PsiPolyVariantReference {

    private fun filterMostResolved(): List<ReferenceDescriptor> {
        val mostResolved = references.maxByOrNull {it.reference.path.size}?.reference?.path?.size
        return references.filter {it.reference.path.size == mostResolved}
    }

    // Distinct: a file both found by name and declared in a configuration would be listed twice.
    private fun findProperties(): List<PsiElement> =
        filterMostResolved().mapNotNull(::targetOf).distinct()

    /**
     * The targets in the translation files of [locale], in no particular order; empty when that locale
     * lacks the key. What Ctrl+click opens, so it does not ask which locale to go to.
     */
    fun targetsIn(locale: String): List<PsiElement> {
        val resolved = filterMostResolved()
        // `en` designates `en-GB` when the project has no plain `en` — see LocaleMatching.
        val label = LocaleMatching.pick(locale, resolved.map { it.reference.localizationSource.localeLabel() })
        return resolved
            .filter { LocaleSpellings.same(it.reference.localizationSource.localeLabel(), label) }
            .mapNotNull(::targetOf)
            .distinct()
    }

    /**
     * The element [item] points to, or null when it no longer stands in its file: a reference is cached
     * with its literal, so an edit of the translation file since then leaves its value detached, without
     * a parent (NPE reported from PhpStorm 2026.2 on 1.21.0).
     */
    private fun targetOf(item: ReferenceDescriptor): PsiElement? = item.reference.element?.let {
        val value = it.value().takeIf(PsiElement::isValid) ?: return null
        val res = if (it.isTree()) {
            val parent = value.parent ?: return null
            (parent as? PsiFile) ?: parent.firstChild
        } else value
        item.host ?: res
    }

    override fun resolve(): PsiElement? = multiResolve(false).whenMatches {it.size==1}?.first()?.element

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> =
        findProperties().map(::PsiElementResolveResult).toTypedArray()
}

/**
 * The key [this] names, resolved in the translations as they are now, or null.
 *
 * [PsiElement.getReferences] may answer from a cache a JavaScript literal keeps until its own file changes:
 * a translation file edited since then leaves it with targets that are gone, or with no reference, and an
 * action looking for the calls of a key would miss this one. So the key is read again, as the annotator
 * reads it, where a literal writes it in quotes: `t(KEYS.save)` reads a key it does not write, and the
 * token inside a literal is not a second one. Anything else keeps its own reference.
 */
internal fun PsiElement.keyReference(): I18nReference? =
    takeIf { it.firstChild != null && it.text.isQuoted() }
        ?.let { literal -> Extensions.LANG.extensionList.firstNotNullOfOrNull { it.extractRawKey(literal) } }
        ?.let { RawKeyParser(project).parse(it, this) }
        ?.takeIf { it.source in text }
        ?.let { KeyReferences.of(this, it) }
        ?: references.filterIsInstance<I18nReference>().firstOrNull()

/**
 * The key [this], the element of an [I18nReference], writes, or null when it writes none (a constant's). PHP refers to
 * a key from the whole literal, and reads it from the token between its quotes.
 */
internal fun PsiElement.writtenKey(): FullKey? =
    (sequenceOf(this) + generateSequence(firstChild) { it.nextSibling }.filter { it.text == text.unQuote() })
        .firstNotNullOfOrNull { written -> Extensions.LANG.extensionList.firstNotNullOfOrNull { it.extractRawKey(written) } }
        ?.let { RawKeyParser(project).parse(it, this) }

/** Builds the reference of an element naming a key. */
private object KeyReferences : CompositeKeyResolver<PsiElement> {

    /** The reference of [element], naming [fullKey], or null when no translation file holds any of its path. */
    fun of(element: PsiElement, fullKey: FullKey): I18nReference? {
        val sourceService = element.project.service<LocalizationSourceService>()
        val pluralSeparator = Settings.getInstance(element.project).config().pluralSeparator
        return sourceService
            .findReadSources(fullKey, element)
            .flatMap { source -> resolve(fullKey, source, pluralSeparator).map { ReferenceDescriptor(it, source.host) } }
            .filter { it.reference.path.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.let { I18nReference(element, keyRange(element, fullKey.source), it) }
    }

    /**
     * Where [source] stands in [element], from the key to the closing quote. A key not written as such in
     * the element (an escaped character the parser reads unescaped) takes the element's value range: an
     * `indexOf` of -1 used to start the range at 0, over the opening quote.
     */
    private fun keyRange(element: PsiElement, source: String): TextRange {
        val start = element.text.unQuote().indexOf(source)
        return if (start < 0) ElementManipulators.getValueTextRange(element)
        else TextRange(1 + start, element.textLength - 1)
    }
}

/**
 * Provides navigation from i18n key to it's value in translation
 */
abstract class ReferenceContributorBase(private val referenceContributor: ReferenceAssistant): PsiReferenceContributor() {
    override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
        registrar.registerReferenceProvider(
            referenceContributor.pattern(),
            object : PsiReferenceProvider() {
                override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> =
                    listOfNotNull(referenceContributor.extractKey(element)?.let { KeyReferences.of(element, it) }).toTypedArray()
            }
        )
    }
}
