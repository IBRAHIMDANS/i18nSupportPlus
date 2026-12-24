package com.ibrahimdans.i18n.extensions.localization.php

import com.ibrahimdans.i18n.TranslationValues
import com.ibrahimdans.i18n.WriteResult
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.php.lang.PhpFileType
import com.jetbrains.php.lang.psi.elements.ArrayCreationExpression
import com.jetbrains.php.lang.psi.elements.ArrayHashElement
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression

/**
 * The PHP half of [com.ibrahimdans.i18n.plugin.utils.TranslationPsi], reached through
 * [PhpArrayLocalization.translationValues] only: the PHP plugin is an optional dependency, and the
 * shared code must not name this class — the Marketplace verifier reports every PHP class it
 * reaches from there as missing on the IDEs without PHP, and blocks the release.
 */
internal object PhpTranslationPsi : TranslationValues {

    /** The id of the PHP language — registered by the PHP plugin only. */
    private const val PHP_LANGUAGE = "PHP"

    override fun handles(element: PsiElement): Boolean = element.language.id == PHP_LANGUAGE

    /**
     * The text of the string literal [element], `\'` and `\\` read back as the characters they
     * escape in a single-quoted string; a double-quoted string's contents as written. Null for any
     * other value.
     */
    override fun readValue(element: PsiElement): String? {
        val literal = element as? StringLiteralExpression ?: return null
        if (!literal.isSingleQuote) return literal.contents
        val contents = literal.contents
        return buildString {
            var i = 0
            while (i < contents.length) {
                val c = contents[i]
                val next = contents.getOrNull(i + 1)
                if (c == '\\' && (next == '\'' || next == '\\')) {
                    append(next)
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
    }

    /**
     * The key literal of the translation entry whose value is [value] — `'failed'` in
     * `'auth' => ['failed' => '…']` — or null when [value] is no value of a translation file's array.
     */
    override fun keyOf(value: PsiElement): StringLiteralExpression? {
        val entry = PsiTreeUtil.getParentOfType(value, ArrayHashElement::class.java) ?: return null
        if (PhpArrays.valueOf(entry) != value) return null
        return PhpArrays.keyOf(entry)?.takeIf { PhpArrays.pathOf(it) != null }
    }

    override fun entryOf(value: PsiElement): PsiElement? = keyOf(value)?.let { PsiTreeUtil.getParentOfType(it, ArrayHashElement::class.java) }

    override fun pathOf(element: PsiElement): List<String> =
        PsiTreeUtil.getParentOfType(element, ArrayHashElement::class.java, false)?.let(PhpArrays::keyOf)?.let(PhpArrays::pathOf).orEmpty()

    /** A double-quoted string is one only without an escape nor a variable, which [readValue] does not read. */
    override fun isText(value: PsiElement): Boolean =
        value is StringLiteralExpression && (value.isSingleQuote || value.contents.none { it == '\\' || it == '$' })

    override fun isGroup(value: PsiElement): Boolean = value is ArrayCreationExpression

    /**
     * The entry goes with the comma after it, or the one before it when it is the last without any, and with
     * one of the blanks around it. The other blank keeps a line break if there was one: without it, the next
     * entry would join a `//` comment above. On the nodes, so that nothing else of the file is laid out again.
     */
    override fun delete(entry: PsiElement) {
        val array = entry.parent as? ArrayCreationExpression ?: return
        // `'a' => 'A' // note`, its comma on the next line: the note stays, the comma goes.
        val following = generateSequence(entry.nextSibling) { it.nextSibling }.filterNot { it is PsiWhiteSpace }
        if (following.firstOrNull() is PsiComment) {
            following.firstOrNull { it !is PsiComment }?.takeIf { it.text == "," }?.let { array.node.removeChild(it.node) }
        }
        val after = generateSequence(entry.nextSibling) { it.nextSibling }.dropWhile { it is PsiWhiteSpace }.firstOrNull()
        val before = generateSequence(entry.prevSibling) { it.prevSibling }.dropWhile { it is PsiWhiteSpace }.firstOrNull()
        var first: PsiElement = entry
        var last: PsiElement = entry
        when {
            after?.text == "," -> last = after
            before?.text == "," -> first = before
        }
        val blankBefore = first.prevSibling as? PsiWhiteSpace
        val blankAfter = last.nextSibling as? PsiWhiteSpace
        when {
            blankAfter == null -> Unit
            blankBefore != null && '\n' in blankAfter.text -> first = blankBefore
            else -> last = blankAfter
        }
        array.node.removeRange(first.node, last.node.treeNext)
        // `'auth' => []` holds nothing any more; a comment left in it keeps it, and the file's own array stays.
        if (EMPTY_ARRAY.matches(array.text)) entryOf(array)?.let(::delete)
    }

    private val EMPTY_ARRAY = Regex("""(array\s*)?[\[(]\s*[\])]""", RegexOption.IGNORE_CASE)

    /** Replaces the string literal [element] with [newValue], single-quoted; any other value is left. */
    override fun replaceValue(element: PsiElement, newValue: String, project: Project): WriteResult {
        if (element is ArrayCreationExpression) return WriteResult.CONFLICT
        if (element !is StringLiteralExpression) return WriteResult.NOT_A_TEXT
        val file = PsiFileFactory.getInstance(project)
            .createFileFromText("value.php", PhpFileType.INSTANCE, "<?php\nreturn ${PhpArrayContentGenerator.quote(newValue)};\n")
        val literal = PsiTreeUtil.findChildOfType(file, StringLiteralExpression::class.java) ?: return WriteResult.UNSUPPORTED
        element.replace(literal)
        return WriteResult.WRITTEN
    }
}
