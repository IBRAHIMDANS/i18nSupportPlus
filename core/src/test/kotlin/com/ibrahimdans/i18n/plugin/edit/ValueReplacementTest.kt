package com.ibrahimdans.i18n.plugin.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ValueReplacementTest {

    @Test
    fun `a text is replaced wherever it reads, ignoring case by default, its first capital kept`() {
        assertEquals("Panier vide, Panier plein", ValueReplacement("chariot", "panier").replaceIn("Panier vide, Chariot plein"))
        assertEquals("panier plein", ValueReplacement("Chariot", "panier").replaceIn("Chariot plein"), "the capital was searched for")
        assertNull(ValueReplacement("chariot", "panier", matchCase = true).replaceIn("Chariot plein"))
    }

    @Test
    fun `variables, tags and ICU syntax are left alone`() {
        assertEquals("Nom : {{name}}", ValueReplacement("name", "Nom").replaceIn("name : {{name}}"))
        assertNull(ValueReplacement("name", "Nom").replaceIn("Bonjour {{name}}"))
        assertEquals("<b>c</b>", ValueReplacement("b", "c").replaceIn("<b>b</b>"))
        assertEquals(
            "{n, plural, one {# autre} other {# autres}}",
            ValueReplacement("other", "autre").replaceIn("{n, plural, one {# other} other {# others}}")
        )
    }

    @Test
    fun `whole words leave longer ones, accents included`() {
        val query = ValueReplacement("été", "hiver", wholeWords = true)
        assertEquals("L'hiver arrive", query.replaceIn("L'été arrive"))
        assertNull(query.replaceIn("Répétée"))
    }

    @Test
    fun `the replacement is taken as written, and a value is never emptied`() {
        assertEquals("$1 \\ off", ValueReplacement("a.b", "$1 \\").replaceIn("a.b off"))
        assertNull(ValueReplacement("a.b", "x").replaceIn("acb off"))
        assertNull(ValueReplacement("Save", "").replaceIn("Save"))
        assertNull(ValueReplacement("", "x").replaceIn("Save"))
    }
}
