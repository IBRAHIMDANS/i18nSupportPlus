package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.plugin.utils.ancestors
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.yaml.psi.YAMLAlias
import org.jetbrains.yaml.psi.YAMLKeyValue
import org.jetbrains.yaml.psi.YAMLMapping
import org.jetbrains.yaml.psi.YAMLSequence
import org.jetbrains.yaml.psi.YAMLValue

/**
 * What a YAML mapping holds without writing it: the keys of a merge (`<<: *defaults`) and the value
 * an alias stands for (`home: *home`). The YAML PSI reads neither: `<<` is a key like another there.
 */
internal object YamlInheritance {

    private const val MERGE_KEY = "<<"

    /** A key of a mapping: its own, or [inherited] through a merge and written in another mapping. */
    class Entry(val keyValue: YAMLKeyValue, val inherited: Boolean)

    /** The value [value] stands for: the anchored one for an alias, itself otherwise. Null for an alias to nothing, or to a value it is part of. */
    fun resolve(value: PsiElement?): YAMLValue? {
        if (value !is YAMLAlias) return value as? YAMLValue
        return value.reference?.resolve()?.markedValue?.takeUnless { PsiTreeUtil.isAncestor(it, value, false) }
    }

    /** The anchored values of [file] an alias or a merge refers to; a file without an anchor is not walked. */
    fun sharedValues(file: PsiFile): Set<YAMLValue> = CachedValuesManager.getCachedValue(file) {
        val shared: Set<YAMLValue> = if ('&' !in file.viewProvider.contents) emptySet()
            else PsiTreeUtil.findChildrenOfType(file, YAMLAlias::class.java).mapNotNullTo(HashSet()) { it.reference?.resolve()?.markedValue }
        CachedValueProvider.Result.create(shared, file)
    }

    /**
     * Those of [properties] that cannot be deleted, all of them together: an alias or a merge that stays refers to
     * an anchor on or under them, and the file could no longer be read. A key whose last entries go goes with them.
     */
    fun anchoring(properties: Collection<YAMLKeyValue>): Set<YAMLKeyValue> =
        properties.groupBy { it.containingFile }.flatMapTo(HashSet()) { (file, inFile) ->
            if (sharedValues(file).isEmpty()) emptyList<YAMLKeyValue>() else anchoringIn(file, inFile)
        }

    private fun anchoringIn(file: PsiFile, properties: List<YAMLKeyValue>): List<YAMLKeyValue> {
        val deleted: MutableSet<PsiElement> = properties.toHashSet()
        for (property in properties) {
            var mapping = property.parent as? YAMLMapping
            while (mapping != null && mapping.keyValues.all { it in deleted }) {
                val owner = mapping.parent as? YAMLKeyValue ?: break
                deleted += owner
                mapping = owner.parent as? YAMLMapping
            }
        }
        fun deletedWith(element: PsiElement): PsiElement? = element.ancestors(true).lastOrNull { it in deleted }
        val anchors = PsiTreeUtil.findChildrenOfType(file, YAMLAlias::class.java)
            .filter { deletedWith(it) == null }
            .mapNotNull { alias -> alias.reference?.resolve()?.markedValue?.let(::deletedWith) }
        return properties.filter { deletedWith(it) in anchors }
    }

    /** The keys of [mapping] in order, merged ones in place of their `<<`: its own win, then the first merge naming a key. */
    fun entriesOf(mapping: YAMLMapping): List<Entry> {
        val own = mapping.keyValues
        if (own.none { it.key?.text == MERGE_KEY }) return own.map { Entry(it, inherited = false) }
        val names = own.mapTo(HashSet()) { it.keyText }
        return own.flatMap { keyValue ->
            val merged = mergedBy(keyValue) ?: return@flatMap listOf(Entry(keyValue, inherited = false))
            merged.flatMap(::entriesOf).filter { names.add(it.keyValue.keyText) }.map { Entry(it.keyValue, inherited = true) }
        }
    }

    /** The mappings [keyValue] merges — one, or a list of them; null when it is a key like another. */
    private fun mergedBy(keyValue: YAMLKeyValue): List<YAMLMapping>? {
        if (keyValue.key?.text != MERGE_KEY) return null
        val value = resolve(keyValue.value)
        val sources = if (value is YAMLSequence) value.items.map { it.value } else listOf(value)
        return sources.map { resolve(it) as? YAMLMapping ?: return null }
    }
}
