package com.ibrahimdans.i18n.plugin.check

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LeafAndParentCheckTest {

    private fun keys(vararg spellings: String, separator: String = ".") =
        spellings.map { LeafAndParentCheck.split(listOf(it), separator) }

    @Test
    fun `a flat key under a value conflicts both ways in one file`() {
        val file = keys("a", "a.b", "c")
        assertEquals(
            listOf(
                LeafAndParent(listOf("a"), listOf("a", "b"), isParent = true),
                LeafAndParent(listOf("a", "b"), listOf("a"), isParent = false),
            ),
            LeafAndParentCheck.run(file, file),
        )
    }

    @Test
    fun `a nested path under a flat value conflicts`() {
        // `{"a.b": "x", "a": {"b": {"c": "y"}}}`: the nested `a.b.c` lies under the flat value `a.b`.
        val file = listOf(LeafAndParentCheck.split(listOf("a.b"), "."), listOf("a", "b", "c"))
        assertEquals(listOf(listOf("a", "b"), listOf("a", "b", "c")), LeafAndParentCheck.run(file, file).map { it.key })
    }

    @Test
    fun `sibling keys sharing a prefix do not conflict`() {
        val file = keys("ab", "a.b", "a.c", "abc")
        assertEquals(emptyList<LeafAndParent>(), LeafAndParentCheck.run(file, file))
    }

    @Test
    fun `no key separator keeps a dotted key whole`() {
        val file = keys("Loading", "Loading...", separator = "")
        assertEquals(emptyList<LeafAndParent>(), LeafAndParentCheck.run(file, file))
    }

    @Test
    fun `another separator splits on it only`() {
        val file = keys("a", "a:b", "a.c", separator = ":")
        assertEquals(listOf(listOf("a"), listOf("a", "b")), LeafAndParentCheck.run(file, file).map { it.key })
    }

    @Test
    fun `a value here that is a parent in the reference`() {
        val conflicts = LeafAndParentCheck.run(keys("a", "c"), keys("a.z", "a.b", "c"))
        // The first child by spelling is named.
        assertEquals(listOf(LeafAndParent(listOf("a"), listOf("a", "b"), isParent = true)), conflicts)
    }

    @Test
    fun `a key here under a value of the reference`() {
        val conflicts = LeafAndParentCheck.run(keys("a.b.c"), keys("a"))
        assertEquals(listOf(LeafAndParent(listOf("a", "b", "c"), listOf("a"), isParent = false)), conflicts)
    }

    @Test
    fun `the same shape on both sides is no conflict`() {
        assertEquals(emptyList<LeafAndParent>(), LeafAndParentCheck.run(keys("a.b", "c"), keys("a.b", "a.c", "c")))
    }

    @Test
    fun `a nested key and its flat spelling are one key written twice`() {
        // `{"a": {"b": "x"}, "a.b": "y", "c": "z"}`
        val file = listOf(listOf("a", "b"), listOf("a.b"), listOf("c"))
        assertEquals(listOf(listOf(listOf("a", "b"), listOf("a.b"))), LeafAndParentCheck.writtenTwice(file, "."))
    }

    @Test
    fun `a partly flat spelling is the same key too`() {
        // `{"a": {"b.c": "x"}, "a.b": {"c": "y"}}`
        val file = listOf(listOf("a", "b.c"), listOf("a.b", "c"))
        assertEquals(1, LeafAndParentCheck.writtenTwice(file, ".").size)
    }

    @Test
    fun `no key separator never finds a key written twice`() {
        val file = listOf(listOf("a", "b"), listOf("a.b"))
        assertEquals(emptyList<List<List<String>>>(), LeafAndParentCheck.writtenTwice(file, ""))
    }

    @Test
    fun `the same path repeated is not a second spelling`() {
        val file = listOf(listOf("a.b"), listOf("a.b"), listOf("a", "c"))
        assertEquals(emptyList<List<List<String>>>(), LeafAndParentCheck.writtenTwice(file, "."))
    }
}
