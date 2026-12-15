package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.rules.FrameworkPresets
import com.ibrahimdans.i18n.plugin.rules.HookGives
import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil

/**
 * The `t` a translation hook gives the functions enclosing an element — `const { t } =
 * useTranslation('account')` in a React component, `const { t } = useI18n()` in a Vue setup —
 * so that an extraction there writes `t('key')` rather than `i18n.t('key')`, which the component
 * does not import.
 *
 * Only a `t` destructured under its own name counts, and a react-i18next hook with a `keyPrefix`
 * does not: its `t` reads keys relative to the prefix, and the extracted key is a whole one.
 */
internal object TranslationHookInScope {

    /** What an unqualified `t('key')` resolves against: [namespaces] in order, the first by default. */
    data class Hook(val namespaces: List<String>) {
        /** The hook's call, for a quick fix rewriting its argument; left out of equality, which is the namespaces'. */
        var call: JSCallExpression? = null
            private set

        constructor(namespaces: List<String>, call: JSCallExpression?) : this(namespaces) {
            this.call = call
        }
    }

    // The hooks giving namespaces: a next-intl `t` reads keys under a prefix, not whole keys.
    private val HOOKS = FrameworkPresets.hookNames(HookGives.NAMESPACES)

    fun find(element: PsiElement): Hook? {
        var scope = PsiTreeUtil.getParentOfType(element, JSFunction::class.java)
        while (scope != null) {
            val owner = scope
            PsiTreeUtil.findChildrenOfType(owner, JSDestructuringElement::class.java)
                .asSequence()
                .filter { PsiTreeUtil.getParentOfType(it, JSFunction::class.java) == owner }
                .firstNotNullOfOrNull(::hookOf)
                ?.let { return it }
            scope = PsiTreeUtil.getParentOfType(owner, JSFunction::class.java)
        }
        return null
    }

    private fun hookOf(declaration: JSDestructuringElement): Hook? {
        val call = declaration.initializer as? JSCallExpression ?: return null
        if (call.methodExpression?.text !in HOOKS) return null
        if (PsiTreeUtil.findChildrenOfType(declaration, JSVariable::class.java).none { it.name == "t" }) return null
        val options = call.arguments.getOrNull(1) as? JSObjectLiteralExpression
        if (options?.findProperty("keyPrefix") != null) return null
        return Hook(call.arguments.firstOrNull()?.let(::stringsOf).orEmpty(), call)
    }

    /** The quoted strings a hook argument carries: a single literal, or an array of them. */
    private fun stringsOf(argument: PsiElement): List<String> = when (argument) {
        is JSLiteralExpression -> if (argument.isQuotedLiteral) listOfNotNull(argument.stringValue) else emptyList()
        is JSArrayLiteralExpression ->
            argument.expressions.filterIsInstance<JSLiteralExpression>().filter { it.isQuotedLiteral }.mapNotNull { it.stringValue }
        else -> emptyList()
    }
}

/**
 * The function an extraction at [element] calls: the `t` of a translation hook in scope, else the
 * global `i18n.t`.
 */
internal fun translationFunction(element: PsiElement): String =
    if (TranslationHookInScope.find(element) != null) "t" else "i18n.t"

/**
 * The `formatMessage` react-intl's `useIntl()` gives the functions enclosing [element]:
 * `intl.formatMessage` under `const intl = useIntl()` — `i.formatMessage` under `const i = useIntl()` —
 * and `formatMessage` under `const { formatMessage } = useIntl()`. Null without one: the `intl` an
 * extraction would call is not there, and inventing it writes code that does not run.
 */
internal fun formatMessageInScope(element: PsiElement): String? {
    var scope = PsiTreeUtil.getParentOfType(element, JSFunction::class.java)
    while (scope != null) {
        val owner = scope
        PsiTreeUtil.findChildrenOfType(owner, JSVariable::class.java)
            .asSequence()
            .filter { PsiTreeUtil.getParentOfType(it, JSFunction::class.java) == owner }
            .firstNotNullOfOrNull(::formatMessageOf)
            ?.let { return it }
        scope = PsiTreeUtil.getParentOfType(owner, JSFunction::class.java)
    }
    return null
}

private fun formatMessageOf(variable: JSVariable): String? {
    val destructuring = PsiTreeUtil.getParentOfType(variable, JSDestructuringElement::class.java)
    val initializer = destructuring?.initializer ?: variable.initializer
    if ((initializer as? JSCallExpression)?.methodExpression?.text != USE_INTL) return null
    return when {
        destructuring == null -> variable.name?.let { "$it.$FORMAT_MESSAGE" }
        variable.name == FORMAT_MESSAGE -> FORMAT_MESSAGE
        else -> null
    }
}

private const val USE_INTL = "useIntl"
private const val FORMAT_MESSAGE = "formatMessage"
