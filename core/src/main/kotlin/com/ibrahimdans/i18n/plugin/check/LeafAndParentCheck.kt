package com.ibrahimdans.i18n.plugin.check

/**
 * A key that is a value while another key lies under it: [key] and [other], as segment paths.
 * [isParent] is true when [other] lies under [key], false when [key] lies under [other].
 */
data class LeafAndParent(val key: List<String>, val other: List<String>, val isParent: Boolean)

/**
 * The keys that are both a value and a parent: `"a": "x"` beside `"a.b": "y"` in one file, or
 * `a` a text in a locale and an object in the reference.
 *
 * A nested format can hold only one of the two: the resolution walking `a.b` stops at the text
 * of `a`, and turning flat keys into nested ones loses one of them. Paths are compared segment by
 * segment, each segment split on the key separator first, so a flat `"a.b"` is `a` → `b` as the
 * code reads it, and `"Loading..."` stays one segment where the project has no key separator.
 */
object LeafAndParentCheck {

    /** [path] with each of its segments split on [separator]; unchanged when [separator] is empty. */
    fun split(path: List<String>, separator: String): List<String> =
        if (separator.isEmpty()) path else path.flatMap { it.split(separator) }

    /**
     * The groups of [paths] of one file that spell the same key twice once split on [separator]:
     * `{"a": {"b": "x"}, "a.b": "y"}` holds `a` → `b` and `a.b`, both `a.b` to the code, of which
     * only the nested one is read. Each group keeps its spellings in file order; a path repeated
     * as is (a duplicate name, which the file format reports itself) is not a second spelling.
     * Nothing without a [separator]: a dotted name is then a key of its own.
     */
    fun writtenTwice(paths: Collection<List<String>>, separator: String): List<List<List<String>>> =
        if (separator.isEmpty()) emptyList()
        else paths.distinct().groupBy { split(it, separator) }.values.filter { it.size > 1 }

    /**
     * For each path of [keys] that is a value while a path of [others] lies under it, or that lies
     * under a value of [others], the conflict with the first such path, sorted by its spelling.
     * A path is never in conflict with itself: [keys] and [others] may be the same collection.
     */
    fun run(keys: Collection<List<String>>, others: Collection<List<String>>): List<LeafAndParent> {
        val values = others.toHashSet()
        val firstChild = HashMap<List<String>, List<String>>()
        for (other in others.sortedBy { it.joinToString(".") }) {
            for (size in 1 until other.size) firstChild.putIfAbsent(other.subList(0, size), other)
        }
        return keys.distinct().mapNotNull { key ->
            firstChild[key]?.let { return@mapNotNull LeafAndParent(key, it, isParent = true) }
            (1 until key.size).map { key.subList(0, it) }.firstOrNull { it in values }
                ?.let { LeafAndParent(key, it, isParent = false) }
        }
    }
}
