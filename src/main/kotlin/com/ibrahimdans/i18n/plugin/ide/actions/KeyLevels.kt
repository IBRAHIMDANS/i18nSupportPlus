package com.ibrahimdans.i18n.plugin.ide.actions

/**
 * The levels [keys] take, joined by [separator]: a key and a group of keys cannot share a name, a
 * translation file holding either a value or an object there. Flat keys (an empty [separator]) have
 * no level, hence no clash.
 */
internal class KeyLevels(private val keys: Set<String>, private val separator: String) {

    private val groups: Set<String> = keys.flatMapTo(mutableSetOf(), ::parentsOf)

    /** Whether [key] cannot be written: it already holds keys, or one of its levels is a translation. */
    fun blocks(key: String): Boolean = key in groups || parentsOf(key).any { it in keys }

    /** `a.b.c` → `a`, `a.b`. */
    private fun parentsOf(key: String): List<String> {
        if (separator.isEmpty()) return emptyList()
        return generateSequence(key.indexOf(separator)) { key.indexOf(separator, it + separator.length) }
            .takeWhile { it >= 0 }
            .map { key.substring(0, it) }
            .toList()
    }
}
