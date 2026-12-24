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

    /**
     * Deletes [properties], and every other line of their files writing the same keys: one left would still be
     * read. All the lines are found before the first is deleted: each deletion makes the file be read again.
     */
    fun delete(properties: List<PsiElement>) {
        properties.flatMap { property ->
            val key = (property as? Property)?.unescapedKey
            val file = property.containingFile as? PropertiesFile
            if (key == null || file == null) listOf(property)
            else PropertiesElementTree.propertiesNamed(file, key).map { it.psiElement }.ifEmpty { listOf(property) }
        }.distinct().forEach(::deleteLine)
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

    /**
     * The names to rewrite when the key of [value] is renamed, each with the key it spells: every line of its
     * file writing that key or, when [value] stands for the level [level], every key below it.
     */
    fun namesOf(value: PsiElement, level: String = "", separator: String = ""): List<Pair<PsiElement, String>> {
        val file = value.containingFile as? PropertiesFile ?: return emptyList()
        val key = (propertyWithValue(value) as? Property)?.unescapedKey
        return PropertiesElementTree.propertiesOf(file).mapNotNull { property ->
            val own = property.unescapedKey ?: return@mapNotNull null
            val renamed = if (key != null) own == key else own == level || separator.isNotEmpty() && own.startsWith(level + separator)
            if (!renamed) null else property.psiElement.node.findChildByType(PropertiesTokenTypes.KEY_CHARACTERS)?.psi?.let { it to own }
        }
    }

    /** [key] as a file writes it: what would end it or start a comment is escaped, and the other scripts too where [written], the name it replaces, does so. */
    fun spelled(key: String, written: String): String = buildString {
        val unicode = "\\u" in written
        key.forEachIndexed { index, char ->
            when {
                char == '\\' || char == '=' || char == ':' || char == ' ' || index == 0 && char in "#!" -> append('\\').append(char)
                unicode && char.code > LAST_ASCII -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
    }

    /** Each value [file] writes with its text, in document order; a key left empty has none. */
    fun valuesOf(file: PsiFile): List<Pair<PsiElement, String>> =
        (file as? PropertiesFile)?.let(PropertiesElementTree::propertiesOf).orEmpty()
            .mapNotNull { property -> PropertiesElementTree.valueOf(property)?.let { it to property.unescapedValue.orEmpty() } }

    /** [value] as a file writes it, in ASCII: read the same by a Java that takes the file as ISO-8859-1. */
    fun spelledValue(value: String): String = buildString {
        value.forEachIndexed { index, char ->
            when {
                char == '\\' || char == ' ' && index == 0 -> append('\\').append(char)
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char < ' ' || char.code > LAST_ASCII -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
    }

    /** Every key of [file] with its value, each key whole: one level, as `.`-joined paths spell it. */
    fun collectLeaves(file: PsiFile, result: MutableMap<List<String>, String>) {
        (file as? PropertiesFile)?.let(PropertiesElementTree::propertiesOf)?.forEach { property ->
            val key = property.unescapedKey ?: return@forEach
            // Written twice, the last line is the one Java reads.
            result[listOf(key)] = property.unescapedValue.orEmpty()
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

    private const val LAST_ASCII = 0x7E

    private fun propertyOf(element: PsiElement): Property? = PsiTreeUtil.getParentOfType(element, Property::class.java, false)
}
