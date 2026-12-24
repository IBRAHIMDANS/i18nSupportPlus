package com.ibrahimdans.i18n.extensions.lang.php

import com.ibrahimdans.i18n.Extensions
import com.ibrahimdans.i18n.Lang
import com.ibrahimdans.i18n.isOfLanguage
import com.ibrahimdans.i18n.extensions.lang.php.extractors.PhpComputedKeys
import com.ibrahimdans.i18n.extensions.lang.php.extractors.PhpStringLiteralKeyExtractor
import com.ibrahimdans.i18n.extensions.localization.php.LaravelJsonPhrases
import com.ibrahimdans.i18n.plugin.factory.FoldingProvider
import com.ibrahimdans.i18n.plugin.factory.TranslationExtractor
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.parser.RawKey
import com.ibrahimdans.i18n.plugin.rules.RuleCalls
import com.ibrahimdans.i18n.plugin.rules.RuleDecision
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.php.lang.psi.elements.FunctionReference
import com.jetbrains.php.lang.psi.elements.ParameterList

class PhpLang: Lang {
    /** PHP, and Blade, whose echoes and directives hold PHP. */
    override fun indexes(type: FileType): Boolean = type.isOfLanguage(INDEXED_LANGUAGES)

    /** The unresolved key inspection reads PHP and the PHP a Blade view injects with this language, as the annotator declared on PHP does. */
    override fun inspectionLangOf(element: PsiElement): Lang? = this.takeIf { element.isOfLanguage("PHP") }

    override fun canExtractKey(element: PsiElement, translationFunctionNames: List<String>): Boolean =
        // `'errors.'` of `__('errors.' . $code)` is a piece of a key: checked alone, it was reported missing.
        readsKeyAt(element, translationFunctionNames) && !PhpComputedKeys.isPiece(element)

    /** Laravel returns the array of a group, `__('messages.auth')`, or of a file, `__('messages')`: the call does not say so. */
    override fun allowsObjectValue(element: PsiElement): Boolean =
        KEY_EXTRACTOR.canExtract(element) && LaravelProject.isLaravel(element.project) &&
            canExtractKey(element, Extensions.TECHNOLOGY.extensionList.flatMap { it.translationFunctionNames() })

    override fun mayNameFile(element: PsiElement): Boolean = allowsObjectValue(element)

    override fun computedKeyOf(element: PsiElement): RawKey? {
        if (!KEY_EXTRACTOR.canExtract(element)) return null
        val key = PhpComputedKeys.startedBy(element) ?: return null
        if (!readsKeyAt(element, Extensions.TECHNOLOGY.extensionList.flatMap { it.translationFunctionNames() })) return null
        return extractRawKey(element)?.copy(keyElements = key, unsplit = false)
    }

    /** Whether a string at [element]'s place is a key, whole or the piece of one. */
    private fun readsKeyAt(element: PsiElement, translationFunctionNames: List<String>): Boolean {
        // The one test only a PHP quoted-string token passes, so it goes first: every Lang is asked of
        // every element of every file, and on a JS element the rest allocated a Config, walked up to
        // the file root and built a pattern per name before this answered no.
        if (!KEY_EXTRACTOR.canExtract(element)) return false
        val config = Settings.getInstance(element.project).config()
        val decision = phpRuleDecision(element)
        if (decision == RuleDecision.EXCLUDE) return false
        if (isLaravelTranslatorCall(element) && LaravelProject.isLaravel(element.project)) return true
        if (SymfonyCalls.isCall(element)) return true
        val publishedNames = phpTranslationFunctionNames(element.project, config, translationFunctionNames)
        val functionNames = if (decision == RuleDecision.INCLUDE) publishedNames + listOfNotNull(phpCalleeOf(element)) else publishedNames
        // The annotator receives leaf tokens (e.g. "double quoted string"), but phpArgument()
        // operates on PhpExpression nodes. Walk up to find the ancestor that is a direct child
        // of the ParameterList (handles both t("key") and t(cond ? "key" : "other")).
        val argumentAncestor = generateSequence(element.parent) { it.parent }
            .firstOrNull { it.parent is ParameterList }
        return functionNames.any { name ->
            val pattern = PhpPatternsExt.phpArgument(name, 0)
            pattern.accepts(element) || pattern.accepts(argumentAncestor)
        }
    }

    override fun extractRawKey(element: PsiElement): RawKey? =
        if (KEY_EXTRACTOR.canExtract(element)) phpRawKey(element, KEY_EXTRACTOR.extract(element)) else null

    override fun foldingProvider(): FoldingProvider = PhpFoldingProvider()

    override fun translationExtractor(): TranslationExtractor = PhpTranslationExtractor()

    override fun resolveLiteral(entry: PsiElement): PsiElement? {
        val typeName = entry.node.elementType.toString()
        return if (typeName == "single quoted string" || typeName == "double quoted string") entry else null
    }

    private companion object {
        val KEY_EXTRACTOR = PhpStringLiteralKeyExtractor()
        val INDEXED_LANGUAGES = setOf("PHP", "Blade")
    }
}

/**
 * [rawKey], written in [element], read whole when it is a phrase of a Laravel JSON file:
 * `__('Saved.')` is the key `Saved.` of `lang/en.json`, not `Saved` followed by an empty segment.
 * A Symfony call's key is looked up in the domain the call names ([SymfonyCalls]).
 */
internal fun phpRawKey(element: PsiElement, rawKey: RawKey): RawKey {
    SymfonyCalls.domainOf(element)?.let { return rawKey.copy(arguments = listOf(it)) }
    val text = rawKey.keyElements.singleOrNull()?.text ?: return rawKey
    if (PHRASE_SEPARATORS.none { it in text }) return rawKey
    return if (LaravelJsonPhrases.contains(element.project, text)) rawKey.copy(unsplit = true) else rawKey
}

/** The characters a JSON phrase may hold that the key parser would cut it at. */
private val PHRASE_SEPARATORS = listOf('.', ':')

/**
 * The functions a PHP key may be passed to: the GetText aliases and GetText's plural call in GetText
 * mode, otherwise the names the technologies publish that PHP can call — plus Laravel's helpers in a
 * Laravel project. A key is the first argument of each of them.
 */
internal fun phpTranslationFunctionNames(project: Project, config: Config, technologyNames: List<String>): List<String> {
    if (config.gettext) {
        val aliases = config.gettextAliases.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return (aliases + GETTEXT_PLURAL_CALLS).distinct()
    }
    val published = technologyNames.filter { PhpPatternsExt.isValidPhpFunctionName(it) }
    return if (LaravelProject.isLaravel(project)) published + LARAVEL_TRANSLATION_FUNCTIONS else published
}

/**
 * GetText's plural call, read without a setting: `ngettext('apple', 'apples', $n)` is the entry whose
 * msgid is `apple`. Only its first argument is a key — the second is that entry's `msgid_plural`, not
 * an entry of its own. `dngettext($domain, $singular, $plural, $n)` is left out: its msgid is the
 * second argument, looked up in the catalogue its domain names, which the aliases do not model either
 * (`dgettext` is not read).
 */
internal val GETTEXT_PLURAL_CALLS = listOf("ngettext")

/** The name of the function or method called with [element] among its arguments, or null. */
internal fun phpCalleeOf(element: PsiElement): String? =
    PsiTreeUtil.getParentOfType(element, FunctionReference::class.java)?.name

/**
 * What the *Key assistance rules* decide about the call holding [element]: an including rule makes
 * `__('key')` a translation call, an excluding one takes a published call out.
 */
internal fun phpRuleDecision(element: PsiElement): RuleDecision {
    val callee = phpCalleeOf(element) ?: return RuleDecision.NONE
    return RuleCalls.decide(element, "php", callee, ::useStatementsOf)
}

private val USE_STATEMENT = Regex("""(?m)^\s*use\s+\\?([\w\\]+)""")

/** The namespaces and classes [file] imports with `use`. */
private fun useStatementsOf(file: PsiFile): Set<String> =
    USE_STATEMENT.findAll(file.text).mapTo(mutableSetOf()) { it.groupValues[1] }
