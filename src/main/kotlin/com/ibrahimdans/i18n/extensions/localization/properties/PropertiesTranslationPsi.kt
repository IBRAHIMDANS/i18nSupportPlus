package com.ibrahimdans.i18n.extensions.localization.properties

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.format.PropertiesBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationEntry
import com.intellij.lang.properties.parsing.PropertiesTokenTypes
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.lang.properties.psi.Property
import com.intellij.lang.properties.psi.PropertyKeyValueFormat
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil

/**
 * The `.properties` half of [com.ibrahimdans.i18n.plugin.utils.TranslationPsi], loaded only once an
 * element is known to be of the Properties language: the Properties plugin is an optional
 * dependency, and naming one of its classes from the shared code would fail without it.
 */
internal object PropertiesTranslationPsi {

    /** The id of the Properties language — registered by the Properties plugin only. */
    const val LANGUAGE = "Properties"

    /**
     * [element] read as a key of a `.properties` file: the whole key (`user.name`) as its name, its
     * value element — the key itself when the value is empty — as the literal the inspections mark.
     */
    fun entryOf(element: PsiElement): TranslationEntry? {
        val property = element as? Property ?: return null
        val key = property.unescapedKey ?: return null
        val keyElement = property.node.findChildByType(PropertiesTokenTypes.KEY_CHARACTERS)?.psi ?: property
        val literal = PropertiesElementTree.valueOf(property) ?: property
        return TranslationEntry(property, key, keyElement, literal, property.unescapedValue.orEmpty())
    }

    /**
     * The key whose value is [value], as [PropertiesElementTree] gives it: the text, or the key itself when it
     * has none. Null for anything else, the name of a key first of all, which stands for a level.
     */
    fun propertyWithValue(value: PsiElement): PsiElement? = when {
        value is Property -> value.takeIf { PropertiesElementTree.valueOf(it) == null }
        value.node?.elementType == PropertiesTokenTypes.VALUE_CHARACTERS -> propertyOf(value)
        else -> null
    }

    /** Deletes [property], and every other line of its file writing the same key: one left would still be read. */
    fun delete(property: PsiElement) {
        val key = (property as? Property)?.unescapedKey
        val file = property.containingFile as? PropertiesFile
        val written = if (key == null || file == null) emptyList()
            else PropertiesElementTree.propertiesOf(file).filter { it.unescapedKey == key }.map { it.psiElement }
        written.ifEmpty { listOf(property) }.forEach(::deleteLine)
    }

    /**
     * Deletes [property] and the shorter of the blanks around it, so that no empty line is left and a blank
     * line between two sections stays. On the nodes: the comments, the order and the layout are the author's.
     */
    private fun deleteLine(property: PsiElement) {
        val node = property.node
        val parent = node.treeParent
        val before = node.treePrev?.takeIf { it.elementType == TokenType.WHITE_SPACE }
        val after = node.treeNext?.takeIf { it.elementType == TokenType.WHITE_SPACE }
        when {
            before != null && (after == null || before.textLength <= after.textLength) -> parent.removeRange(before, node.treeNext)
            after != null -> parent.removeRange(node, after.treeNext)
            else -> parent.removeChild(node)
        }
    }

    /**
     * The key of [property], a key of `messages_en.properties`, in the default file of its bundle,
     * `messages.properties`, where Java reads it once the localized files no longer hold it; null without one.
     */
    fun fallbackOf(property: PsiElement): PsiElement? {
        val key = (property as? Property)?.unescapedKey ?: return null
        val file = property.containingFile?.originalFile ?: return null
        val name = PropertiesBundle.nameOf(file.virtualFile?.nameWithoutExtension ?: return null)
        if (name.locale == null) return null
        val fallback = file.containingDirectory?.findFile("${name.base}.${PropertiesBundle.EXTENSION}") as? PropertiesFile ?: return null
        return PropertiesElementTree.propertyOf(fallback, key)?.psiElement
    }

    /** Every key of [file] with its value, each key whole: one level, as `.`-joined paths spell it. */
    fun collectLeaves(file: PsiFile, result: MutableMap<List<String>, String>) {
        (file as? PropertiesFile)?.let(PropertiesElementTree::propertiesOf)?.forEach { property ->
            val key = property.unescapedKey ?: return@forEach
            result.putIfAbsent(listOf(key), property.unescapedValue.orEmpty())
        }
    }

    /** The key [element] belongs to, whole, or null outside a key. */
    fun keyOf(element: PsiElement): String? = propertyOf(element)?.unescapedKey

    /** The text of the key [element] belongs to, its escapes and continuations read; null outside a key. */
    fun readValue(element: PsiElement): String? = propertyOf(element)?.unescapedValue

    /** Replaces the value of the key [element] belongs to with [newValue], escaped as the format needs. */
    fun replaceValue(element: PsiElement, newValue: String): WriteResult {
        // The name of a key stands for the level above it: writing there would change its first key.
        if (element.node?.elementType == PropertiesTokenTypes.KEY_CHARACTERS) return WriteResult.CONFLICT
        val property = propertyOf(element) ?: return WriteResult.UNSUPPORTED
        property.setValue(newValue, PropertyKeyValueFormat.MEMORY)
        return WriteResult.WRITTEN
    }

    private fun propertyOf(element: PsiElement): Property? = PsiTreeUtil.getParentOfType(element, Property::class.java, false)
}
