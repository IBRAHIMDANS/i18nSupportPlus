package com.ibrahimdans.i18n.plugin.check

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DuplicateKeyCheckTest {

    private val a = FileKeys("a/en.json", "en", "translation", setOf("title", "save"))
    private val b = FileKeys("b/en.json", "en", "translation", setOf("title", "cancel"))

    @Test
    fun `a key two files of one locale and namespace hold is reported with the other file`() {
        assertEquals(mapOf("title" to listOf("b/en.json")), DuplicateKeyCheck.of(a, listOf(a, b)))
        assertEquals(mapOf("title" to listOf("a/en.json")), DuplicateKeyCheck.of(b, listOf(a, b)))
    }

    @Test
    fun `every other file holding the key is named`() {
        val c = FileKeys("c/en.yaml", "en", "translation", setOf("title"))
        assertEquals(mapOf("title" to listOf("b/en.json", "c/en.yaml")), DuplicateKeyCheck.of(a, listOf(a, b, c)))
    }

    @Test
    fun `distinct namespaces never compare`() {
        val admin = FileKeys("en/admin.json", "en", "admin", setOf("title"))
        assertEquals(emptyMap<String, List<String>>(), DuplicateKeyCheck.of(a, listOf(a, admin)))
    }

    @Test
    fun `distinct locales never compare`() {
        val fr = FileKeys("a/fr.json", "fr", "translation", setOf("title"))
        assertEquals(emptyMap<String, List<String>>(), DuplicateKeyCheck.of(a, listOf(a, fr)))
    }

    @Test
    fun `a file alone reports nothing`() {
        assertEquals(emptyMap<String, List<String>>(), DuplicateKeyCheck.of(a, listOf(a)))
    }
}
