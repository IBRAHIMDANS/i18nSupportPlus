package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.Lang
import com.ibrahimdans.i18n.isOfLanguage
import com.ibrahimdans.i18n.extensions.lang.js.extractors.*
import com.ibrahimdans.i18n.plugin.factory.FoldingProvider
import com.ibrahimdans.i18n.plugin.ide.actions.KeyRenameSites
import com.ibrahimdans.i18n.plugin.factory.TranslationExtractor
import com.ibrahimdans.i18n.plugin.ide.settings.FrameworkDetector
import com.ibrahimdans.i18n.plugin.parser.KeyExtractor
import com.ibrahimdans.i18n.plugin.parser.RawKey
import com.ibrahimdans.i18n.plugin.rules.FrameworkPresets
import com.ibrahimdans.i18n.plugin.rules.RuleCalls
import com.ibrahimdans.i18n.plugin.rules.RuleDecision
import com.ibrahimdans.i18n.plugin.utils.ModulePresets
import com.ibrahimdans.i18n.plugin.utils.hostFile
import com.ibrahimdans.i18n.plugin.utils.type
import com.intellij.lang.javascript.patterns.JSPatterns
import com.intellij.openapi.fileTypes.FileType
import com.intellij.patterns.ElementPattern
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSThisExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import java.util.concurrent.ConcurrentHashMap

open class JsLang : Lang {

    /** JavaScript and TypeScript, and the templates JavaScript is injected into: HTML (so Angular and Svelte), Vue, Astro. */
    override fun indexes(type: FileType): Boolean = type.isOfLanguage(INDEXED_LANGUAGES)

    companion object {
        private val INDEXED_LANGUAGES = setOf("JavaScript", "HTML", "Vue", "Astro")

        private val REACT_INTL_EXTRACTOR = ReactIntlExtractor()

        private val FIRST_ARGUMENT_PATTERNS = ConcurrentHashMap<String, ElementPattern<*>>()

        /**
         * Extractors that recognise their own call syntax, so they answer before the
         * generic `translationFunctionNames` filtering instead of after it.
         *
         * Without that short-circuit they can never fire:
         *  - react-intl passes the key inside a descriptor (`formatMessage({ id: 'key' })`),
         *    where the generic extractors would happily match any string of the object,
         *    `defaultMessage` included;
         *  - a react-intl catalogue declares its descriptors under `defineMessages({ … })`,
         *    a call no `translationFunctionNames` entry ever names;
         *  - ngx-translate and Transloco service calls are always qualified
         *    (`translate.instant('key')`, `translocoService.translate('key')`), and
         *    [isDirectOrConfiguredCall] rejects qualified calls by design;
         *  - Transloco's `t` under `*transloco="let t; read: 'admin'"` takes the `read` prefix the
         *    generic `t` extraction knows nothing of;
         *  - svelte-i18n's `$_({ id: 'key' })` holds its key in a descriptor, and `$t` is vue-i18n's
         *    name too, read as svelte-i18n's only where the file imports it.
         *  - vue-i18n's `<i18n-t keypath>` and `v-t` directive hold the key in template markup,
         *    outside any call; its Composition API's `t` is i18next's name, read as vue-i18n's only
         *    where `useI18n()` returns it.
         *  - Paraglide's `m.hello()` holds no string at all: the key is the member's name.
         *  - typesafe-i18n's `LL.home.title()` neither: the key is the path of members after `LL`.
         *  - next-intl's `t.rich('key')`, `t.markup`, `t.raw` and `t.has` are qualified calls named
         *    after the method, not after `t`.
         *  - Angular's `` $localize`:@@id:text` `` is a tagged template, no call: the key is the custom
         *    id of its metadata block.
         */
        private val PARAGLIDE_MESSAGE = ParaglideMessageExtractor()

        private val TYPESAFE_I18N = TypesafeI18nExtractor()

        /** `t.has('key')`: read for its usages and references, never annotated — it tests existence. */
        private val NEXT_INTL_HAS = NextIntlMethodExtractor(setOf(NextIntlMethodExtractor.HAS))

        private val NEXT_INTL_RAW = NextIntlMethodExtractor(setOf(NextIntlMethodExtractor.RAW))

        /** vue-i18n's `tm`, of `useI18n()`, and the global `$tm`: the messages under a key. */
        private val VUE_OBJECT_FUNCTIONS = setOf("tm", "\$tm")

        private val SVELTE_I18N = SvelteI18nExtractor()

        private val SVELTE_I18N_JSON = SvelteI18nExtractor(setOf(SvelteI18nExtractor.JSON))

        private val FORMATTED_MESSAGE = FormattedMessageExtractor()

        private val I18N_KEY_ATTRIBUTE = XmlAttributeKeyExtractor()

        /** i18next's `t($ => $.button.save)`: the key is the path the arrow reads, matched by the call's name like a string. */
        private val SELECTOR = SelectorKeyExtractor()

        /** The pipes of an Angular template, whose code this language reads for the index of usages. */
        private val PIPES: List<KeyExtractor> = listOf(AngularTranslatePipeExtractor(), TranslocoPipeExtractor())

        private val SYNTAX_OWNED_EXTRACTORS: List<KeyExtractor> = listOf(
            REACT_INTL_EXTRACTOR,
            DefineMessagesExtractor(),
            NgxTranslateExtractor(),
            TranslocoExtractor(),
            TranslocoReadExtractor(),
            SVELTE_I18N,
            VueI18nKeypathExtractor(),
            VueTDirectiveExtractor(),
            VueI18nComposableExtractor(),
            PARAGLIDE_MESSAGE,
            TYPESAFE_I18N,
            NextIntlMethodExtractor(),
            LocalizeTaggedTemplateExtractor(),
        )
    }

    /** Extractors owning their syntax; JSX adds the tag- and attribute-based ones. */
    protected open fun syntaxOwnedExtractors(): List<KeyExtractor> = SYNTAX_OWNED_EXTRACTORS

    /**
     * The syntax-owned extractors of the frameworks a module preset leaves active for [element].
     * An extractor recognises one framework's syntax, so a preset naming another one silences it.
     */
    private fun activeExtractors(preset: String?): List<KeyExtractor> =
        syntaxOwnedExtractors().filter { ModulePresets.allows(preset, frameworkOf(it)) }

    override fun canExtractKey(element: PsiElement, translationFunctionNames: List<String>): Boolean =
        // `'status_'` of `t('status_' + code)` is a piece of a key: checked alone, it was reported missing.
        ComputedKeys.concatenationOf(element) == null && readsKeyAt(element, translationFunctionNames)

    override fun computedKeyOf(element: PsiElement): RawKey? {
        val literal = ComputedKeys.literalOf(element) ?: return null
        val expression = ComputedKeys.startedBy(literal) ?: return null
        val elements = ComputedKeys.keyElementsOf(expression, literal)
        val place = ComputedKeys.placeOf(expression)
        // `<Trans i18nKey={'errors.' + code}>`: the tag gives the namespaces and the key prefix.
        ComputedKeys.attributeOf(place)?.let { value ->
            val extractor = activeExtractors(ModulePresets.presetOf(value)).firstOrNull { it.canExtract(value) }
            if (extractor != null) return extractor.extract(value).copy(keyElements = elements)
        }
        val read = readsKeyAt(literal, Extensions.TECHNOLOGY.extensionList.flatMap { it.translationFunctionNames() }) ||
            ModulePresets.presetOf(literal).let { preset ->
                (activeExtractors(preset) + PIPES.filter { ModulePresets.allows(preset, frameworkOf(it)) })
                    .any { it is KeyArgumentReader && it.readsKeyAt(place) }
            }
        if (!read || jsRuleDecision(literal) == RuleDecision.EXCLUDE) return null
        return (extractRawKey(literal) ?: RawKey(emptyList())).copy(keyElements = elements)
    }

    /** Whether a string at [element]'s place is a key, whole or the piece of one. */
    private fun readsKeyAt(element: PsiElement, translationFunctionNames: List<String>): Boolean {
        val decision = jsRuleDecision(element)
        if (decision == RuleDecision.EXCLUDE) return false
        if (NEXT_INTL_HAS.canExtract(element)) return false
        // A module preset keeps its framework's calls only; a rule including a call still wins.
        val preset = ModulePresets.presetOf(element)
        if (activeExtractors(preset).any { it.canExtract(element) }) return true
        // A branch of `const titleKey = cond ? 'a' : 'b'` passed as `t(titleKey)`: the call stands for two keys.
        if (ConstantKeyResolver.declarationArgument(element, annotatedOnly = true) != null) return true
        // Claiming `id` is not enough: the descriptor's other properties would still reach
        // the generic path below, which matches any string literal of a first-argument
        // object — reporting `defaultMessage` as an unresolved key.
        if (REACT_INTL_EXTRACTOR.isInsideMessageDescriptor(element)) return false
        if (SVELTE_I18N.isInsideDescriptorBesidesId(element)) return false
        // `'not-found'` of `t($ => $.errors['not-found'])` is a segment of the selector's key.
        if (SELECTOR.isSegmentLiteral(element)) return false
        // A call a rule includes is matched by its method name, like a published one.
        val presetNames = ModulePresets.restrict(translationFunctionNames, preset)
        val names = if (decision == RuleDecision.INCLUDE) {
            presetNames + listOfNotNull(calleeOf(element)?.substringAfterLast('.'))
        } else presetNames
        val patterns = names.map(::firstArgumentPattern)
        if (patterns.none { it.accepts(element) }) {
            // Nothing below depends on the name, so it is walked once rather than once per name —
            // and not at all for an element outside any argument list, which is most of a file.
            // Asked of every PSI element by the annotator, inlays, gutter and references, these
            // walks to the file root, repeated for each translation function name, were nearly half
            // of the plugin's highlighting time in a JFR profile of `HighlightingPerformanceTest`.
            val argument = PsiTreeUtil.findFirstParent(element) { it.parent?.type() == "JS:ARGUMENT_LIST" } ?: return false
            if (isNestedInsideTemplateExpression(element) || isInsideConditionalCondition(element)) return false
            if (patterns.none { it.accepts(argument) }) return false
        }
        return isDirectOrConfiguredCall(element, presetNames) && extractRawKey(element) != null
    }

    /** `name(…)`'s first argument; built once per name, patterns being immutable. */
    private fun firstArgumentPattern(name: String): ElementPattern<*> =
        FIRST_ARGUMENT_PATTERNS.computeIfAbsent(name) { JSPatterns.jsArgument(it, 0) }

    private fun isNestedInsideTemplateExpression(element: PsiElement): Boolean {
        var current = element.parent
        while (current != null && current.type() != "JS:ARGUMENT_LIST") {
            if (current.type() == "JS:STRING_TEMPLATE_EXPRESSION") return true
            current = current.parent
        }
        return false
    }

    /**
     * Returns true if [element] is inside the condition part of a ternary expression
     * (i.e. before the '?'), not in a value branch.
     * Prevents false positives like 'remove' in: t(x === 'remove' ? 'key1' : 'key2')
     */
    private fun isInsideConditionalCondition(element: PsiElement): Boolean {
        var current = element.parent
        while (current != null && current.type() != "JS:ARGUMENT_LIST") {
            if (current.type() == "JS:CONDITIONAL_EXPRESSION") {
                val conditionNode = current.children.firstOrNull() ?: return false
                if (PsiTreeUtil.isAncestor(conditionNode, element, false)) return true
            }
            current = current.parent
        }
        return false
    }

    override fun extractRawKey(element: PsiElement): RawKey? {
        activeExtractors(ModulePresets.presetOf(element)).firstOrNull { it.canExtract(element) }?.let { return it.extract(element) }
        // `t(SAVE_KEY)`, `t(KEYS.save)`, `t(Keys.Save)`; before the literal extractors, which would read a
        // conditional's branch without its call.
        (ConstantKeyResolver.callKey(element) ?: ConstantKeyResolver.declarationKey(element, annotatedOnly = true))?.let { return it }
        return listOf(
                    SELECTOR,
                    ReactUseTranslationHookExtractor(),
                    TemplateKeyExtractor(),
                    LiteralKeyExtractor(),
                    StringLiteralKeyExtractor(),
                    XmlAttributeKeyExtractor()
            ).find {it.canExtract(element)}?.extract(element)
        }

    /**
     * next-intl's `t.raw('list')` returns the message as written, so it may be an object or an array;
     * svelte-i18n's `$json('nav')` returns the messages under its key; i18next's
     * `t('key', { returnObjects: true })` the object or array under its key, vue-i18n's `tm('key')` too.
     */
    override fun allowsObjectValue(element: PsiElement): Boolean = readsObject(element, OptionsExtractor::returnsObjects)

    override fun mayReadObject(element: PsiElement): Boolean = readsObject(element, OptionsExtractor::mayReturnObjects)

    private fun readsObject(element: PsiElement, returnsObjects: (PsiElement) -> Boolean): Boolean {
        // `t(KEY, …)`: the constant is the argument itself.
        val constant = (element as? JSReferenceExpression)?.takeIf { it.parent is JSArgumentList }
        val key: PsiElement = constant ?: ComputedKeys.literalOf(element) ?: return false
        // The call's other strings — `defaultValue: 'Menu'` — name nothing.
        val argument = constant ?: PsiTreeUtil.findFirstParent(key) { it.parent is JSArgumentList } ?: return false
        if ((argument.parent as JSArgumentList).arguments.firstOrNull() !== argument) return false
        return NEXT_INTL_RAW.canExtract(key) || SVELTE_I18N_JSON.canExtract(key) || returnsObjects(key) ||
            ((argument.parent.parent as? JSCallExpression)?.methodExpression as? JSReferenceExpression)?.referenceName in VUE_OBJECT_FUNCTIONS
    }

    override fun constantKeysOf(element: PsiElement): Map<PsiElement, RawKey> = ConstantKeyResolver.callKeys(element)

    override fun defaultTextOf(element: PsiElement): String? = OptionsExtractor.defaultValue(element)

    override fun fallbackKeysOf(element: PsiElement): List<PsiElement> = OptionsExtractor.fallbackKeys(element)

    override fun foldingProvider(): FoldingProvider = JsFoldingProvider()

    override fun isFunctionBoundary(element: PsiElement): Boolean = element is JSFunction

    override fun metadataKeyOf(element: PsiElement): String? = AngularI18nMetadata.keyOf(element)

    override fun pathKeyOf(element: PsiElement): String? =
        if (SELECTOR.canExtract(element)) SELECTOR.extract(element).keyElements.singleOrNull()?.text else null

    override fun renameSites(): KeyRenameSites = JsKeyRenameSites

    override fun translationExtractor(): TranslationExtractor = JsTranslationExtractor()

    override fun resolveLiteral(entry: PsiElement): PsiElement? {
        val typeName = entry.node.elementType.toString()
        return if (setOf("JS:STRING_LITERAL", "JS:STRING_TEMPLATE_EXPRESSION").contains (typeName)) entry
            else if (typeName == "JS:STRING_TEMPLATE_PART") entry.parent
            // react-intl's `<FormattedMessage id="key">`, react-i18next's `<Trans i18nKey="key">`: the key
            // is an attribute value, not a JS string.
            else if (FORMATTED_MESSAGE.canExtract(entry) || I18N_KEY_ATTRIBUTE.canExtract(entry)) entry
            // i18next's selector `$ => $.button.save`: the key is the path of members the arrow reads.
            else if (SELECTOR.canExtract(entry)) entry
            // Paraglide's `m.hello`: the key is the member's name, an identifier rather than a string.
            else entry.parent?.takeIf { typeName == "JS:IDENTIFIER" && (PARAGLIDE_MESSAGE.canExtract(it) || TYPESAFE_I18N.canExtract(it)) }
    }
}

/** The framework whose syntax [extractor] recognises, as a module preset names it. */
private fun frameworkOf(extractor: KeyExtractor): String? = when (extractor) {
    is ReactIntlExtractor, is DefineMessagesExtractor, is FormattedMessageExtractor -> "react-intl"
    is NgxTranslateExtractor, is NgxTranslatePipeExtractor, is AngularTranslatePipeExtractor, is NgxTranslateDirectiveExtractor -> "ngx-translate"
    is TranslocoExtractor, is TranslocoPipeExtractor, is TranslocoReadExtractor, is TranslocoDirectiveExtractor -> "transloco"
    is SvelteI18nExtractor -> "svelte-i18n"
    is VueI18nKeypathExtractor, is VueTDirectiveExtractor, is VueI18nComposableExtractor -> "vue-i18n"
    is LinguiTransKeyExtractor -> "lingui"
    is ParaglideMessageExtractor -> "paraglide"
    is TypesafeI18nExtractor -> "typesafe-i18n"
    is NextIntlMethodExtractor -> "next-intl"
    is AngularI18nAttributeExtractor, is LocalizeTaggedTemplateExtractor -> FrameworkDetector.ANGULAR_I18N
    is XmlAttributeKeyExtractor -> "i18next"
    else -> null
}

/**
 * The first of [extractors] reading [element], or null — also when the preset of [element]'s
 * module names another framework than the extractor's, so a reference and the annotation agree.
 */
internal fun activeExtractorOf(extractors: List<KeyExtractor>, element: PsiElement): KeyExtractor? =
    extractors.find { it.canExtract(element) }
        ?.takeIf { ModulePresets.allows(ModulePresets.presetOf(element), frameworkOf(it)) }

/**
 * False when the call holding [element] is qualified by something other than `this` and its whole
 * method text is not one of [translationFunctionNames]: `toast.t('key')` stays out while `this.$t`,
 * `i18n._` or `props.t` — once published — get through.
 *
 * The one copy the JS dialect's annotation, references and folding share. Each used to carry its
 * own, which is how a name accepted in one place could be rejected in another.
 */
internal fun isDirectOrConfiguredCall(element: PsiElement, translationFunctionNames: Collection<String>): Boolean {
    when (jsRuleDecision(element)) {
        RuleDecision.INCLUDE -> return true
        RuleDecision.EXCLUDE -> return false
        RuleDecision.NONE -> {}
    }
    val callExpr = PsiTreeUtil.getParentOfType(element, JSCallExpression::class.java) ?: return true
    val refExpr = callExpr.methodExpression as? JSReferenceExpression ?: return true
    val qualifier = refExpr.qualifier ?: return importsTheFrameworkOf(refExpr.text, element)
    if (qualifier is JSThisExpression) return true
    return refExpr.text in translationFunctionNames
}

/**
 * Bare function names common enough outside i18n to be claimed only when the file imports the
 * framework publishing them. Every technology's names apply to every project, so lodash's
 * `_('…')` or a local `msg('…')` used to be annotated as unresolved keys.
 */
private val IMPORT_GATED_NAMES: Map<String, List<String>> = FrameworkPresets.IMPORT_GATED_NAMES

/**
 * True unless [name] is import-gated and the file holding [element] — the host file, for a
 * fragment injected into a Svelte or Vue component — imports none of its packages.
 */
internal fun importsTheFrameworkOf(name: String, element: PsiElement): Boolean {
    val packages = IMPORT_GATED_NAMES[name] ?: return true
    return packages.any { importsPackage(it, element) }
}

/** True when the file holding [element] — the host file, for an injected fragment — imports [pkg] or one of its paths. */
internal fun importsPackage(pkg: String, element: PsiElement): Boolean {
    val file = element.hostFile() ?: return false
    return Regex("""(from|require\(|import)\s*['"]${Regex.escape(pkg)}""").containsMatchIn(file.text)
}

/** The called function as written — `translate`, `i18n.t` — for the call holding [element], or null. */
internal fun calleeOf(element: PsiElement): String? =
    (PsiTreeUtil.getParentOfType(element, JSCallExpression::class.java)?.methodExpression as? JSReferenceExpression)?.text

/**
 * What the *Key assistance rules* decide about the call holding [element]: an including rule makes
 * it a translation call even though no framework publishes its name, an excluding one takes it out
 * even though one does.
 */
internal fun jsRuleDecision(element: PsiElement): RuleDecision {
    // Before looking for the call: with no rule, the walk up to it was made for every element.
    if (!RuleCalls.hasRules(element.project)) return RuleDecision.NONE
    val callee = calleeOf(element) ?: return RuleDecision.NONE
    return RuleCalls.decide(element, "js", callee, ::importsOf)
}

private val IMPORT_SPECIFIER = Regex("""(?:from|require\(|import)\s*['"]([^'"]+)['"]""")

/** The module specifiers [file] imports or requires. */
private fun importsOf(file: PsiFile): Set<String> =
    IMPORT_SPECIFIER.findAll(file.text).mapTo(mutableSetOf()) { it.groupValues[1] }
