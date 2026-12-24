package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.unQuote
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.yaml.psi.YAMLAlias
import org.jetbrains.yaml.psi.YAMLDocument
import org.jetbrains.yaml.psi.YAMLMapping

/**
 * Tree wrapper around yaml psi tree.
 *
 * Merged keys and aliases are read ([YamlInheritance]). An alias to a mapping is a tree whose value
 * stays the alias: what deletes or replaces the node touches the alias, not what it points to.
 */
class YamlElementTree(val element: PsiElement, private val inherited: Boolean = false): Tree<PsiElement> {
    override fun value(): PsiElement = element
    override fun isTree(): Boolean = element is YAMLDocument || mapping() != null
    override fun isInherited(): Boolean = inherited

    private fun mapping(): YAMLMapping? =
        YamlInheritance.resolve(element) as? YAMLMapping
            ?: PsiTreeUtil.getChildOfType(element as? YAMLDocument, YAMLMapping::class.java)

    /** The keys below this node; those below an alias are written elsewhere, as merged ones are. */
    private fun children(): List<YamlInheritance.Entry> = mapping()?.let(YamlInheritance::entriesOf) ?: emptyList()

    private fun child(value: PsiElement, entryInherited: Boolean): YamlElementTree =
        YamlElementTree(value, inherited || entryInherited || element is YAMLAlias)

    override fun findChild(name: String): Tree<PsiElement>? {
        val mapping = mapping() ?: return null
        // The mapping's own key first: it wins over a merged one, and is found without listing them all.
        mapping.getKeyValueByKey(name)?.let { own -> return own.value?.let { child(it, false) } }
        return children().firstOrNull { it.keyValue.keyText == name }?.keyValue?.value?.let { child(it, true) }
    }

    override fun findChildren(prefix: String): List<Tree<PsiElement>> =
        children().mapNotNull { entry ->
            entry.keyValue.key?.takeIf { it.text.startsWith(prefix) }?.let { child(it, entry.inherited) }
        }

    // Names spelled as findChildren's callers read them (the key's text, unquoted).
    override fun entries(): List<Pair<String, Tree<PsiElement>>> =
        children().mapNotNull { entry ->
            val key = entry.keyValue.key ?: return@mapNotNull null
            entry.keyValue.value?.let { key.text.unQuote() to child(it, entry.inherited) }
        }

    companion object {
        /**
         * Creates YamlElementTree instance
         */
        fun create(file: PsiElement): YamlElementTree? {
            val fileRoot = PsiTreeUtil.getChildOfType(file, YAMLDocument::class.java) ?: return null
            return PsiTreeUtil.getChildOfType(fileRoot, YAMLMapping::class.java)?.let { YamlElementTree(it) }
                ?: YamlElementTree(fileRoot)
        }
    }
}
