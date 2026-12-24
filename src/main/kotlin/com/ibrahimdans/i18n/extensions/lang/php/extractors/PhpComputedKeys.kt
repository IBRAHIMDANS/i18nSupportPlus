package com.ibrahimdans.i18n.extensions.lang.php.extractors

import com.ibrahimdans.i18n.plugin.usages.DynamicReach
import com.ibrahimdans.i18n.plugin.utils.KeyElement
import com.ibrahimdans.i18n.plugin.utils.type
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.php.lang.psi.elements.ConcatenationExpression
import com.jetbrains.php.lang.psi.elements.ParenthesizedExpression
import com.jetbrains.php.lang.psi.elements.PhpPsiElement
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression
import com.jetbrains.php.lang.psi.elements.TernaryExpression

/** Keys the code computes: `'errors.' . $code`, or a string holding a variable, `"errors.$code"`. */
internal object PhpComputedKeys {

    /** Whether the string token [token] is a piece of such a key, no key of its own. */
    fun isPiece(token: PsiElement): Boolean {
        val literal = token.parent as? StringLiteralExpression ?: return false
        return literal.firstPsiChild != null || concatenationOf(literal) != null
    }

    /** The computed key [token] starts, or ends when nothing written starts it ([endsUnknownKey]): its strings as written, its other parts as interpolations; null for any other piece. */
    fun startedBy(token: PsiElement): List<KeyElement>? {
        val literal = token.parent as? StringLiteralExpression ?: return null
        val operands = operandsOf(concatenationOf(literal) ?: literal.takeIf { it.firstPsiChild != null } ?: return null, literal)
        if (operands.first() !== literal && !endsUnknownKey(operands, literal)) return null
        if (childrenOf(literal).firstOrNull(::isText) !== token) return null
        return operands.flatMap(::partsOf)
    }

    /** `$prefix . '.title'`: the last of [operands], after a start only known at runtime. The rule of JavaScript's `ComputedKeys`, a separator first included. */
    private fun endsUnknownKey(operands: List<PsiElement>, literal: StringLiteralExpression): Boolean =
        operands.last() === literal && operands.first().let { it !is StringLiteralExpression && it !is TernaryExpression } &&
            literal.firstPsiChild == null && literal.text.unQuote().firstOrNull()?.isLetterOrDigit() == false

    /** The outermost concatenation [literal] is a part of, or null. */
    private fun concatenationOf(literal: StringLiteralExpression): PsiElement? {
        var current: PsiElement = literal
        var outermost: PsiElement? = null
        while (true) {
            val parent = current.parent
            when {
                parent is ConcatenationExpression -> outermost = parent
                parent is ParenthesizedExpression -> {}
                parent is TernaryExpression && parent.condition !== current -> {}
                else -> return outermost
            }
            current = parent
        }
    }

    /** The parts [expression] joins, in order, parentheses seen through, and a ternary for its branch holding [literal]. */
    private fun operandsOf(expression: PsiElement, literal: PsiElement): List<PsiElement> = when (expression) {
        is ConcatenationExpression -> listOfNotNull(expression.leftOperand, expression.rightOperand).flatMap { operandsOf(it, literal) }
        is ParenthesizedExpression -> expression.argument?.let { operandsOf(it, literal) } ?: listOf(expression)
        is TernaryExpression -> expression.children
            .firstOrNull { it !== expression.condition && PsiTreeUtil.isAncestor(it, literal, false) }
            ?.let { operandsOf(it, literal) } ?: listOf(expression)
        else -> listOf(expression)
    }

    private fun partsOf(operand: PsiElement): List<KeyElement> {
        if (operand !is StringLiteralExpression) return listOf(KeyElement.template(DynamicReach.COMPUTED))
        // Neither the quotes nor the braces of `"{$code}"` are text of the key.
        return childrenOf(operand).mapNotNull {
            when {
                it is PhpPsiElement -> KeyElement.template(DynamicReach.COMPUTED)
                isText(it) -> KeyElement.literal(it.text.unQuote())
                else -> null
            }
        }.toList()
    }

    private fun childrenOf(literal: PsiElement): Sequence<PsiElement> = generateSequence(literal.firstChild) { it.nextSibling }

    private fun isText(element: PsiElement): Boolean = "quoted string" in element.type()
}
