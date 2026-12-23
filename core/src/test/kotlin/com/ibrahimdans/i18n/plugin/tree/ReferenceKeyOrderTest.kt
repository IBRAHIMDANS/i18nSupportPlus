package com.ibrahimdans.i18n.plugin.tree

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReferenceKeyOrderTest {

    private fun order(vararg keys: String) =
        ReferenceKeyOrder(mapOf("common" to keys.map { it.split(".") }), ".", "-")

    /** [existing] once [name] is added to it. */
    private fun ReferenceKeyOrder.add(name: String, vararg existing: String, parent: List<String> = emptyList()): List<String> =
        existing.toMutableList().apply { add(position("common", parent, name, existing.toList()), name) }

    @Test
    fun `a key goes after the one before it in the reference`() {
        assertEquals(listOf("a", "b", "c"), order("a", "b", "c").add("b", "a", "c"))
        assertEquals(listOf("a", "c"), order("a", "b", "c").add("c", "a"))
    }

    @Test
    fun `the first key of the reference goes before the next one present`() {
        assertEquals(listOf("a", "c"), order("a", "b", "c").add("a", "c"))
    }

    @Test
    fun `keys only the target has stay where they are`() {
        assertEquals(listOf("x", "a", "b", "y"), order("a", "b").add("b", "x", "a", "y"))
    }

    @Test
    fun `a target in another order is not sorted, the key follows its neighbour`() {
        assertEquals(listOf("c", "a", "b"), order("a", "b", "c").add("b", "c", "a"))
    }

    @Test
    fun `a key nothing places goes last`() {
        assertEquals(listOf("x", "y", "new"), order("a").add("new", "x", "y"))
        assertEquals(listOf("x", "a"), order("a", "b").add("a", "x"))
    }

    @Test
    fun `nested keys are placed among the names of their level`() {
        val order = order("login.title", "login.form", "login.button", "errors.required")
        assertEquals(listOf("title", "form", "button"), order.add("form", "title", "button", parent = listOf("login")))
        assertEquals(listOf("login", "errors"), order.add("login", "errors"))
    }

    @Test
    fun `a file writing its keys whole compares them whole`() {
        assertEquals(listOf("menu.home", "menu.help", "title"), order("menu.home", "menu.help", "title").add("menu.help", "menu.home", "title"))
    }

    @Test
    fun `a plural form the reference lacks goes with its group`() {
        val order = order("item_one", "item_other", "title")
        assertEquals(listOf("item_one", "item_other", "item_few", "title"), order.add("item_few", "item_one", "item_other", "title"))
        assertEquals(listOf("item_few", "title"), order.add("item_few", "title"))
    }

    @Test
    fun `two thousand keys find their place in a file of two thousand`() {
        val keys = (0 until 4_000).map { "key%04d".format(it) }
        val order = ReferenceKeyOrder(mapOf(null to keys.map(::listOf)), ".", "-")
        val file = keys.filterIndexed { index, _ -> index % 2 == 0 }.toMutableList()

        val start = System.nanoTime()
        keys.filterIndexed { index, _ -> index % 2 == 1 }.forEach { file.add(order.position(null, emptyList(), it, file), it) }

        assertEquals(keys, file)
        val seconds = (System.nanoTime() - start) / 1e9
        assert(seconds < 10) { "$seconds s" }
    }
}
