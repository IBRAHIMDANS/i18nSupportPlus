package com.ibrahimdans.i18n.plugin.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TranslationFreshnessTest {

    private val save = listOf("save")

    /** `orders to value` per version, the key being `save`; a null value is a version without the key. */
    private fun history(vararg versions: Pair<Int, String?>, truncated: Boolean = false) = FileHistory(
        versions.map { (order, value) -> TranslationVersion("c$order", order, listOfNotNull(value?.let { save to it }).toMap()) },
        truncated,
    )

    private fun state(reference: FileHistory, translation: FileHistory) =
        TranslationFreshness.evaluate(reference, translation)[save]!!

    @Test
    fun `a source changed after the translation makes it stale, naming the commit and both sources`() {
        val state = state(
            history(1 to "Save", 3 to "Save and close"),
            history(1 to "Enregistrer", 2 to "Enregistrer"),
        )
        assertEquals(KeyFreshness(Freshness.STALE, "c3", "Save", "Save and close", "Enregistrer"), state)
    }

    @Test
    fun `the source before the translation's last change is the old source`() {
        val state = state(
            history(1 to "A", 2 to "B", 4 to "C"),
            history(1 to "a", 3 to "b"),
        )
        assertEquals(Freshness.STALE, state.status)
        assertEquals("c4", state.commit)
        assertEquals("B", state.oldSource)
        assertEquals("C", state.newSource)
    }

    @Test
    fun `a translation changed in the same commit as its source is up to date`() {
        val state = state(history(1 to "Save", 2 to "Save all"), history(1 to "Enregistrer", 2 to "Tout enregistrer"))
        assertEquals(Freshness.UP_TO_DATE, state.status)
    }

    @Test
    fun `a translation changed after the source change is up to date`() {
        val state = state(history(1 to "Save", 2 to "Save all"), history(1 to "Enregistrer", 3 to "Tout enregistrer"))
        assertEquals(Freshness.UP_TO_DATE, state.status)
    }

    @Test
    fun `a commit that rewrites the file without changing a value changes nothing`() {
        val reference = FileHistory(listOf(
            TranslationVersion("c1", 1, mapOf(save to "Save", listOf("a") to "A")),
            TranslationVersion("c2", 2, mapOf(listOf("a") to "A", save to "Save")),
        ))
        val translation = FileHistory(listOf(TranslationVersion("c1", 1, mapOf(save to "Enregistrer", listOf("a") to "a"))))
        assertEquals(Freshness.UP_TO_DATE, TranslationFreshness.evaluate(reference, translation)[save]!!.status)
    }

    @Test
    fun `a key whose source appeared after the translation is unknown, never stale`() {
        val state = state(history(1 to null, 3 to "Save", 4 to "Save now"), history(1 to "Enregistrer"))
        assertEquals(Freshness.UNKNOWN, state.status)
    }

    @Test
    fun `a key missing from part of the history is read from where it appears`() {
        val state = state(history(1 to null, 2 to "Save", 5 to "Save all"), history(1 to null, 3 to "Enregistrer"))
        assertEquals(Freshness.STALE, state.status)
        assertEquals("Save", state.oldSource)
    }

    @Test
    fun `a truncated history shows a stale translation when the change is in the window`() {
        val state = state(history(10 to "Save", 12 to "Save all", truncated = true), history(10 to "Enregistrer", truncated = true))
        assertEquals(Freshness.STALE, state.status)
    }

    @Test
    fun `a translation unchanged over a truncated history is unknown`() {
        val state = state(history(10 to "Save", 11 to "Save", truncated = true), history(10 to "Enregistrer", truncated = true))
        assertEquals(Freshness.UNKNOWN, state.status)
    }

    @Test
    fun `a translation changed inside a truncated history is up to date`() {
        val state = state(history(10 to "Save", truncated = true), history(10 to "x", 11 to "Enregistrer", truncated = true))
        assertEquals(Freshness.UP_TO_DATE, state.status)
    }

    @Test
    fun `a key missing from the reference or the translation is not reported`() {
        val reference = FileHistory(listOf(TranslationVersion("c1", 1, mapOf(save to "Save"))))
        val translation = FileHistory(listOf(TranslationVersion("c1", 1, mapOf(listOf("other") to "x"))))
        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationFreshness.evaluate(reference, translation))
        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationFreshness.evaluate(FileHistory(emptyList()), translation))
    }
}
