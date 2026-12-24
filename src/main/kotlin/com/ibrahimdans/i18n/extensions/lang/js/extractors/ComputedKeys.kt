package com.ibrahimdans.i18n.extensions.lang.js.extractors

import com.ibrahimdans.i18n.plugin.usages.DynamicReach
import com.ibrahimdans.i18n.plugin.utils.KeyElement
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSEmbeddedContent
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.ecma6.JSStringTemplateExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttributeValue

/** An extractor recognising the place its key is written at, whatever the expression there. */
interface KeyArgumentReader {
    fun readsKeyAt(argument: PsiElement): Boolean
}

/** Keys the code computes: a concatenation, `'errors.' + code`, or a template, `` `errors.${code}` ``. */
internal object ComputedKeys {

    /** The string literal [element] is, or is the token of. */
    fun literalOf(element: PsiElement): JSLiteralExpression? =
        element as? JSLiteralExpression ?: element.takeIf { it.firstChild == null }?.parent as? JSLiteralExpression

    /** The outermost concatenation [element], a string literal or its token, is a part of, or null. */
    fun concatenationOf(element: PsiElement): JSExpression? {
        var current: PsiElement = literalOf(element) ?: return null
        var outermost: JSExpression? = null
        while (true) {
            val parent = current.parent
            when {
                isSum(parent) -> outermost = parent as JSExpression
                parent is JSParenthesizedExpression -> {}
                parent is JSConditionalExpression && (parent.thenBranch === current || parent.elseBranch === current) -> {}
                else -> return outermost
            }
            current = parent
        }
    }

    /** The computed key [literal] starts, is as a template, or ends when nothing written starts it ([endsUnknownKey]); null for any other piece. */
    fun startedBy(literal: JSLiteralExpression): JSExpression? {
        val sum = concatenationOf(literal) ?: return (literal as? JSStringTemplateExpression)?.takeIf { it.arguments.isNotEmpty() }
        val operands = operandsOf(sum, literal)
        return sum.takeIf { operands.first() === literal || endsUnknownKey(operands, literal) }
    }

    /**
     * Whether [literal] is the last of [operands], after a start only known at runtime: `prefix + '.title'`, which
     * reaches the keys ending with `.title` as `` `${prefix}.title` `` does. Only from a separator on: the `'s'` of
     * `name + 's'` would reach every key ending with that letter.
     */
    private fun endsUnknownKey(operands: List<JSExpression>, literal: JSLiteralExpression): Boolean =
        operands.last() === literal && operands.first().let { it !is JSLiteralExpression && it !is JSConditionalExpression } &&
            literal.isQuotedLiteral && literal.stringValue?.firstOrNull()?.isLetterOrDigit() == false

    /** What gives [expression]'s value to its call or attribute: itself, or the parentheses and ternaries it is a branch of. */
    fun placeOf(expression: JSExpression): JSExpression {
        var current = expression
        while (true) {
            val parent = current.parent
            current = when {
                parent is JSParenthesizedExpression -> parent
                parent is JSConditionalExpression && (parent.thenBranch === current || parent.elseBranch === current) -> parent
                else -> return current
            }
        }
    }

    /** The markup attribute [place] is the whole value of, `i18nKey={…}`, or null. */
    fun attributeOf(place: JSExpression): XmlAttributeValue? = (place.parent as? JSEmbeddedContent)?.parent as? XmlAttributeValue

    /** The strings of [expression] as written, its other parts as interpolations; a ternary holding [literal] counts for the branch it is in. */
    fun keyElementsOf(expression: JSExpression, literal: JSLiteralExpression): List<KeyElement> = operandsOf(expression, literal).flatMap(::partsOf)

    private fun partsOf(operand: JSExpression): List<KeyElement> = when {
        operand is JSStringTemplateExpression -> generateSequence(operand.firstChild) { it.nextSibling }.mapNotNull {
            when {
                it is JSExpression -> KeyElement.template(DynamicReach.COMPUTED)
                it.node.elementType == JSTokenTypes.STRING_TEMPLATE_PART -> KeyElement.literal(it.text)
                else -> null
            }
        }.toList()
        operand is JSLiteralExpression && operand.isStringLiteral -> listOf(KeyElement.literal(operand.stringValue.orEmpty()))
        else -> listOf(KeyElement.template(DynamicReach.COMPUTED))
    }

    private fun isSum(element: PsiElement?): Boolean =
        element is JSBinaryExpression && element.operationSign == JSTokenTypes.PLUS

    /** The parts [expression] adds, in order, parentheses seen through, and a ternary for its branch holding [literal]. */
    private fun operandsOf(expression: JSExpression, literal: JSLiteralExpression): List<JSExpression> = when {
        isSum(expression) -> with(expression as JSBinaryExpression) { listOfNotNull(lOperand, rOperand).flatMap { operandsOf(it, literal) } }
        expression is JSParenthesizedExpression -> expression.innerExpression?.let { operandsOf(it, literal) } ?: listOf(expression)
        expression is JSConditionalExpression -> listOfNotNull(expression.thenBranch, expression.elseBranch)
            .firstOrNull { PsiTreeUtil.isAncestor(it, literal, false) }?.let { operandsOf(it, literal) } ?: listOf(expression)
        else -> listOf(expression)
    }
}
