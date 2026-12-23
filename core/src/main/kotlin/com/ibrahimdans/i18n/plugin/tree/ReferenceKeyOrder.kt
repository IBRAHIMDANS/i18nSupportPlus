package com.ibrahimdans.i18n.plugin.tree

/**
 * Where a key added to a translation file goes among the keys already there: where the reference
 * locale has it, so that two locales read side by side line up.
 *
 * [leaves] lists the reference's keys in the order its files hold them, as paths by namespace — null
 * for a key spelled without one. No key already in the file is ever moved: a file in another order
 * keeps it, and the new key only looks for its closest neighbour.
 */
class ReferenceKeyOrder(
    private val leaves: Map<String?, List<List<String>>>,
    private val keySeparator: String,
    private val pluralSeparator: String,
) {

    private class Siblings(val names: List<String>) {
        val index: Map<String, Int> = names.withIndex().associate { (index, name) -> name to index }
    }

    private val cache = mutableMapOf<Triple<String?, List<String>, Boolean>, Siblings>()

    /**
     * How many of the names [existing] under [parent], in [namespace], come before [name]: right after
     * the closest key the reference has before it, else right before the closest one it has after,
     * else after them all. A plural form the reference lacks (`item_few`) goes with its group.
     */
    fun position(namespace: String?, parent: List<String>, name: String, existing: List<String>): Int {
        val siblings = siblingsOf(namespace, parent, flat = keySeparator.isNotEmpty() && keySeparator in name)
        val at = siblings.index[name]
        if (at == null) {
            val base = PluralKey.stripSuffix(name, pluralSeparator)
            val group = existing.indexOfLast { it != name && PluralKey.stripSuffix(it, pluralSeparator) == base }
            if (group >= 0) return group + 1
            val nearest = siblings.names.indexOfLast { PluralKey.stripSuffix(it, pluralSeparator) == base }
            return if (nearest < 0) existing.size else beside(siblings, nearest, nearest + 1, existing)
        }
        return beside(siblings, at - 1, at + 1, existing)
    }

    /** After the first of [siblings] found in [existing] going up from [before], else before the first found going down from [after]. */
    private fun beside(siblings: Siblings, before: Int, after: Int, existing: List<String>): Int {
        val places = existing.withIndex().associate { (index, name) -> name to index }
        for (i in before downTo 0) places[siblings.names[i]]?.let { return it + 1 }
        for (i in after until siblings.names.size) places[siblings.names[i]]?.let { return it }
        return existing.size
    }

    /** The reference's names under [parent], whole when the file writes its keys [flat] (`menu.home`). */
    private fun siblingsOf(namespace: String?, parent: List<String>, flat: Boolean): Siblings =
        cache.getOrPut(Triple(namespace, parent, flat)) {
            Siblings(
                leaves[namespace].orEmpty()
                    .filter { it.size > parent.size && it.subList(0, parent.size) == parent }
                    .map { path -> if (flat) path.drop(parent.size).joinToString(keySeparator) else path[parent.size] }
                    .distinct()
            )
        }
}
