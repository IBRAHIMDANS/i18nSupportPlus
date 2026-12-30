package com.ibrahimdans.i18n.plugin.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [isQuoted] and [unQuote], which every key read from a literal goes through. */
internal class StringUtilsTest {

    @Test
    fun isQuoted() {
        listOf("'", "`", "\"").forEach {
            assertFalse("${it}sub".isQuoted())
            assertFalse("sub${it}'".isQuoted())
            assertTrue("${it}subr${it}".isQuoted())
        }
        assertFalse("u".isQuoted())
    }

    @Test
    fun unQuote() {
        listOf("'", "`", "\"").forEach {
            val left = "${it}subs"
            assertEquals(left.unQuote(), left)
            val right = "subs${it}"
            assertEquals(right.unQuote(), right)
            val wrapped = "${it}subs${it}"
            assertEquals(wrapped.unQuote(), "subs")
        }
    }

    @Test
    fun doubleUnQuote() {
        listOf("'", "`", "\"").forEach {
            val wrapped = "\"${it}'`subs`'${it}\""
            assertEquals(wrapped.unQuote(), "${it}'`subs`'${it}")
        }
    }

    @Test
    fun `an ellipsis keeps the words of two lines apart`() {
        org.junit.jupiter.api.Assertions.assertEquals("One Two", "One\n  Two".ellipsis(20))
        org.junit.jupiter.api.Assertions.assertEquals("One T...", "One\r\nTwo".ellipsis(5))
    }

    @Test
    fun `an ellipsis is quick on a long value`() {
        val start = System.nanoTime()
        " ".repeat(200_000).ellipsis(20)
        "a \n".repeat(60_000).ellipsis(20)
        org.junit.jupiter.api.Assertions.assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }
}
