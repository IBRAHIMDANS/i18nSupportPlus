package com.ibrahimdans.i18n.plugin.tree

import com.ibrahimdans.i18n.TranslationSource
import com.ibrahimdans.i18n.plugin.key.FullKey
import com.ibrahimdans.i18n.plugin.key.Interpolation
import com.ibrahimdans.i18n.plugin.key.lexer.Literal

/**
 * Property reference represents a translation node of type [N] and it's path from translation root
 */
data class PropertyReference<N>(
    val path: List<Literal>,
    val element: Tree<N>?,
    val unresolved: List<Literal>,
    val localizationSource: TranslationSource<N, *>,
    val isPlural: Boolean = false
)

/**
 * Key resolving utils over trees of [T] nodes
 */
interface CompositeKeyResolver<T> {

    fun resolve(compositeKey: List<Literal>, localizationSource: TranslationSource<T, *>, pluralSeparator: String): List<PropertyReference<T>> =
        resolveCompositeKeys(compositeKey, localizationSource).flatMap {
            tryToResolvePlural(it, pluralSeparator, localizationSource)
        }

    /** [fullKey] as a call site reads it: its composite key, under its i18next `context` option. */
    fun resolve(fullKey: FullKey, localizationSource: TranslationSource<T, *>, pluralSeparator: String): List<PropertyReference<T>> =
        resolve(fullKey.compositeKey, localizationSource, pluralSeparator, fullKey.context)

    /**
     * [compositeKey] under i18next's `context` option ([ContextKey]), its plural forms included:
     *  - [ContextOption.Fixed] `male` reads the variant `friend_male`, else `friend` as i18next falls
     *    back to it; when neither exists, the unresolved variant is what is reported missing;
     *  - [ContextOption.Dynamic] reads `friend` and every `friend_…` variant, any of which the
     *    runtime value may pick; the key is unresolved only when the file holds none of them.
     *
     * A variant found is referenced under the key's own path, as a plural form is: every locale then
     * agrees on the path whichever variants it holds, and the key reads as resolved, not partial.
     */
    fun resolve(
        compositeKey: List<Literal>,
        localizationSource: TranslationSource<T, *>,
        pluralSeparator: String,
        context: ContextOption?,
    ): List<PropertyReference<T>> {
        val plain = resolve(compositeKey, localizationSource, pluralSeparator)
        val last = compositeKey.lastOrNull()
        if (context == null || last == null || last.text == "*" || last.text.startsWith("\${")) return plain
        val found = plain.filter { it.unresolved.isEmpty() }
        return when (context) {
            is ContextOption.Fixed -> {
                val variantKey = compositeKey.dropLast(1) + Literal(ContextKey.variant(last.text, context.value))
                val variant = resolve(variantKey, localizationSource, pluralSeparator)
                val variantFound = variant.filter { it.unresolved.isEmpty() }
                when {
                    variantFound.isNotEmpty() -> variantFound.map { it.copy(path = it.path.dropLast(1) + last) }
                    found.isNotEmpty() -> found
                    else -> variant
                }
            }
            ContextOption.Dynamic -> {
                val variants = resolveCompositeKeys(compositeKey.dropLast(1), localizationSource)
                    .filter { it.unresolved.isEmpty() && it.element?.isTree() == true }
                    .flatMap { parent ->
                        parent.element!!.findChildren(last.text + ContextKey.SEPARATOR).map {
                            PropertyReference(parent.path + last, it, listOf(), localizationSource, isPlural = true)
                        }
                    }
                // `friend_one` is both a plural form of the key and a child named `friend_…`.
                (found + variants).distinctBy { it.element?.value() }.ifEmpty { plain }
            }
        }
    }

    /**
     * Resolves a composite key, returning all matching PropertyReferences.
     * When a wildcard `*` is encountered, expands to all children of the current node
     * and continues resolving the remaining key segments on each child.
     * A key naming a level that holds a text of its own is that text ([Tree.own]).
     */
    fun resolveCompositeKeys(compositeKey: List<Literal>, localizationSource: TranslationSource<T, *>): List<PropertyReference<T>> {
        val initial = listOf(PropertyReference(listOf(), localizationSource.tree, listOf(), localizationSource))
        return compositeKey.foldIndexed(initial) { index, refs, key ->
            refs.flatMap { propertyReference ->
                if (propertyReference.element != null && propertyReference.element.isTree() && propertyReference.unresolved.isEmpty()) {
                    if (key.text == "*") {
                        val isLast = index == compositeKey.size - 1
                        if (isLast) {
                            // Terminal wildcard: stay at current node (suppresses errors, keeps parent reference)
                            listOf(propertyReference.copy(path = propertyReference.path + key))
                        } else {
                            // Intermediate wildcard: expand to all children and continue resolution
                            val children = propertyReference.element.findChildren("")
                            if (children.isEmpty()) {
                                listOf(propertyReference.copy(path = propertyReference.path + key))
                            } else {
                                children.map { child ->
                                    propertyReference.copy(path = propertyReference.path + key, element = child)
                                }
                            }
                        }
                    } else if (Interpolation.isIn(key.text)) {
                        // A flat key written as a template: every entry the runtime value can name.
                        val matches = matchingChildren(propertyReference.element, key.text)
                        if (matches.isEmpty()) listOf(propertyReference.copy(unresolved = propertyReference.unresolved + key))
                        else matches.map { propertyReference.copy(path = propertyReference.path + key, element = it) }
                    } else {
                        val value = propertyReference.element.findChild(key.text)
                        if (value == null) listOf(propertyReference.copy(unresolved = propertyReference.unresolved + key))
                        else listOf(propertyReference.copy(path = propertyReference.path + key, element = value))
                    }
                } else listOf(propertyReference.copy(unresolved = propertyReference.unresolved + key))
            }
        }.map { found -> found.element?.own()?.takeIf { found.unresolved.isEmpty() }?.let { found.copy(element = it) } ?: found }
    }

    /**
     * The children of [node] whose name [segment] matches, its interpolations standing for any text;
     * by the text before the first interpolation alone for a format that cannot list its names.
     */
    private fun matchingChildren(node: Tree<T>, segment: String): List<Tree<T>> {
        val matcher = Interpolation.matcher(segment)
        return node.entries()?.filter { (name, _) -> matcher.matches(name) }?.map { it.second }
            ?: node.findChildren(Interpolation.staticPrefix(segment))
    }

    /**
     * Returns a single PropertyReference by composite key (first match), or null if no match is found in this localization source.
     * For wildcard-aware multi-result resolution, use [resolveCompositeKeys].
     */
    fun resolveCompositeKey(compositeKey: List<Literal>, localizationSource: TranslationSource<T, *>): PropertyReference<T>? {
        return resolveCompositeKeys(compositeKey, localizationSource).firstOrNull()
    }

    /**
     * Fix for plural key reference.
     * #
     * Consider composite key 'sample:root.key.plural'
     * and corresponding tree in sample.json:
     * "root": {
     *   "key": {
     *      "plural-1": "plu1",
     *      "plural-2": "plu2",
     *      "plural-5": "plu5",
     *   }
     * }
     * PropertyReference for this case is PropertyReference(path = ["root", "key"], element[key], unresolved = ["plural"])
     */
    fun tryToResolvePlural(propertyReference: PropertyReference<T>, pluralSeparator: String, localizationSource: TranslationSource<T, *>): List<PropertyReference<T>> {
        return if (propertyReference.unresolved.size == 1 && propertyReference.element != null && propertyReference.element.isTree()) {
            val singleUnresolvedKey = propertyReference.unresolved[0]
            val formsOf: (List<String>) -> List<PropertyReference<T>> = { names ->
                names.mapNotNull { propertyReference.element.findChild(it) }.map {
                    PropertyReference(propertyReference.path + singleUnresolvedKey, it, listOf(), localizationSource, true)
                }
            }
            // Legacy i18next v3 format: key-1, key-2, key-5
            val numericPlurals = formsOf(PluralKey.numericForms(singleUnresolvedKey.text, pluralSeparator))
            // Modern i18next v4+ CLDR format: key_one, key_other…, then the ordinal key_ordinal_one…
            val cldrPlurals = formsOf(PluralKey.cldrForms(singleUnresolvedKey.text))
            val plurals = numericPlurals.ifEmpty { cldrPlurals }
            if (plurals.isEmpty()) listOf(propertyReference) else plurals
        } else listOf(propertyReference)
    }

    /**
     * Returns the node by composite key from file's root node
     */
    fun resolveCompositeKeyProperty(compositeKey: List<Literal>, localizationSource: TranslationSource<T, *>): Tree<T>? =
        resolveCompositeKey(compositeKey, localizationSource)?.let { ref -> if (ref.unresolved.isNotEmpty()) null else ref.element }

    /**
     * Returns keys at current composite key position
     */
    fun listCompositeKeyVariants(fixedKey: List<Literal>, prefix: String, localizationSource: TranslationSource<T, *>): List<Tree<T>> =
        resolveCompositeKeyProperty(fixedKey, localizationSource)?.findChildren(prefix) ?: listOf()
}