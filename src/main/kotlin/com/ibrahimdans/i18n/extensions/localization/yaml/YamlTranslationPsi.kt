package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.format.YamlTranslationTree
import com.ibrahimdans.i18n.plugin.utils.TranslationEntry
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.yaml.YAMLElementGenerator
import org.jetbrains.yaml.psi.YAMLAlias
import org.jetbrains.yaml.psi.YAMLAnchor
import org.jetbrains.yaml.psi.YAMLFile
import org.jetbrains.yaml.psi.YAMLKeyValue
import org.jetbrains.yaml.psi.YAMLMapping
import org.jetbrains.yaml.psi.YAMLScalar
import org.jetbrains.yaml.psi.YAMLSequence

/**
 * Every YAML PSI access of the code that `plugin.xml` loads, behind
 * [com.ibrahimdans.i18n.plugin.utils.TranslationPsi].
 *
 * Only ever called for an element of the YAML language, which exists only when the YAML plugin
 * does: this object, and the YAML classes it names, are therefore never loaded without it. Its
 * members take and return platform types, so that no caller has to name a YAML class either.
 *
 * A YAML file is read up to its first document, as key resolution reads it ([YamlElementTree]).
 */
internal object YamlTranslationPsi {

    /** The plain scalars YAML reads as null; quoted, each is a text. */
    private val NULLS = setOf("null", "Null", "NULL", "~")

    /** Whether [element] is a `null` scalar: a key not translated yet. */
    fun isNull(element: PsiElement): Boolean = element is YAMLScalar && element.text in NULLS

    fun entryOf(element: PsiElement): TranslationEntry? {
        val keyValue = element as? YAMLKeyValue ?: return null
        val key = keyValue.key ?: return null
        val scalar = keyValue.value as? YAMLScalar
        return TranslationEntry(keyValue, keyValue.keyText, key, scalar, scalar?.takeUnless(::isNull)?.let(::textOf))
    }

    fun keyValueOf(element: PsiElement, strict: Boolean): PsiElement? =
        PsiTreeUtil.getParentOfType(element, YAMLKeyValue::class.java, strict)

    fun keyTextOf(element: PsiElement): String? = (element as? YAMLKeyValue)?.keyText

    fun siblingKeys(element: PsiElement): List<String>? =
        ((element as? YAMLKeyValue)?.parent as? YAMLMapping)?.keyValues?.map { it.keyText }

    fun allEntries(file: PsiFile): List<TranslationEntry> {
        val root = rootMapping(file) ?: return emptyList()
        return PsiTreeUtil.findChildrenOfType(root, YAMLKeyValue::class.java).mapNotNull(::entryOf)
    }

    fun rootMapping(file: PsiFile): PsiElement? =
        (file as? YAMLFile)?.documents?.firstOrNull()?.topLevelValue as? YAMLMapping

    fun isMapping(element: PsiElement): Boolean = element is YAMLMapping

    fun childOf(container: PsiElement, name: String): TranslationEntry? =
        (container as? YAMLMapping)?.getKeyValueByKey(name)?.let(::entryOf)

    fun valueOf(element: PsiElement): PsiElement? = (element as? YAMLKeyValue)?.value

    /** A scalar's text, the one an alias stands for, or a key-value's value text, empty for a `null`; null for any other element. */
    fun readValue(element: PsiElement): String? = when (element) {
        is YAMLScalar -> if (isNull(element)) "" else textOf(element)
        is YAMLAlias -> (YamlInheritance.resolve(element) as? YAMLScalar)?.let(::readValue)
        is YAMLKeyValue -> (element.value as? YAMLScalar)?.let(::readValue) ?: element.valueText
        else -> null
    }

    /** [scalar]'s text. The PSI's own holds the anchor when there is one: `&title Title` for `title: &title Title`. */
    fun textOf(scalar: YAMLScalar): String {
        if (anchorOf(scalar) == null) return scalar.textValue
        return YamlTranslationTree.parse("value: ${spellingOf(scalar)}")?.findChild("value")?.value()?.value ?: scalar.textValue
    }

    private fun anchorOf(value: PsiElement?): YAMLAnchor? = PsiTreeUtil.getChildOfType(value, YAMLAnchor::class.java)

    /** [value] as the file writes it, without its anchor. */
    fun spellingOf(value: PsiElement): String {
        val anchor = anchorOf(value) ?: return value.text
        return value.text.substring(anchor.startOffsetInParent + anchor.textLength).trimStart()
    }

    /**
     * Replaces the value of a scalar or of a key-value with [newValue], in the quotes the value had
     * when they can carry it ([YamlScalars.spell]). Its anchor stays, for the aliases to it. A mapping
     * or a sequence is left: see [holdsEntries].
     */
    fun replaceValue(element: PsiElement, newValue: String, project: Project): WriteResult {
        if (holdsEntries(element)) return WriteResult.CONFLICT
        val keyValue = element as? YAMLKeyValue ?: PsiTreeUtil.getParentOfType(element, YAMLKeyValue::class.java)
            ?: return WriteResult.UNSUPPORTED
        val current = if (element is YAMLScalar) element else keyValue.value
        val spelling = YamlScalars.spell(newValue, YamlScalars.styleOf(current?.let(::spellingOf).orEmpty()))
        val anchor = anchorOf(current)?.let { it.text + " " }.orEmpty()
        val replacement = YAMLElementGenerator.getInstance(project).createYamlKeyValue(keyValue.keyText, anchor + spelling).value
        if (current == null || replacement == null) return WriteResult.UNSUPPORTED
        current.replace(replacement)
        return WriteResult.WRITTEN
    }

    /** Whether a text written on [element] would replace the keys of a mapping or the items of a sequence, aliased ones included. */
    fun holdsEntries(element: PsiElement): Boolean {
        val value = YamlInheritance.resolve(if (element is YAMLKeyValue) element.value else element)
        return value is YAMLMapping || value is YAMLSequence
    }

    /** See [com.ibrahimdans.i18n.plugin.utils.TranslationPsi.sharesValues]. */
    fun sharesValues(file: PsiFile): Boolean = YamlInheritance.sharedValues(file).isNotEmpty()

    /** See [com.ibrahimdans.i18n.plugin.utils.TranslationPsi.isShared]. */
    fun isShared(property: PsiElement): Boolean {
        val shared: Set<PsiElement> = YamlInheritance.sharedValues(property.containingFile ?: return false)
        if (shared.isEmpty()) return false
        return (property as? YAMLKeyValue)?.value?.let { it in shared } == true ||
            generateSequence(property.parent) { it.parent }.takeWhile { it !is PsiFile }.any { it in shared }
    }

    /** See [com.ibrahimdans.i18n.plugin.utils.TranslationPsi.anchoring]. */
    fun anchoring(properties: Collection<PsiElement>): Set<PsiElement> = YamlInheritance.anchoring(properties.filterIsInstance<YAMLKeyValue>())

    /** Every string leaf of [file]'s first document into [result], keyed by its path of key names, those merged or aliased included. */
    fun collectLeaves(file: PsiFile, result: MutableMap<List<String>, String>) {
        (rootMapping(file) as? YAMLMapping)?.let { collect(it, emptyList(), result) }
    }

    private fun collect(mapping: YAMLMapping, prefix: List<String>, result: MutableMap<List<String>, String>) {
        for (keyValue in YamlInheritance.entriesOf(mapping).map { it.keyValue }) {
            val path = prefix + keyValue.keyText
            when (val value = YamlInheritance.resolve(keyValue.value)) {
                is YAMLScalar -> if (!isNull(value)) result[path] = textOf(value)
                is YAMLMapping -> collect(value, path, result)
                else -> {}
            }
        }
    }
}
