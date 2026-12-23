package com.ibrahimdans.i18n.plugin.ide.diff

import com.ibrahimdans.i18n.plugin.ide.diff.TranslationChange.Kind
import com.ibrahimdans.i18n.plugin.utils.CoreMessages
import java.util.Locale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TranslationChangesMarkdownTest {

    private val locale = CoreMessages.locale

    @BeforeEach
    fun english() {
        CoreMessages.locale = { Locale.ENGLISH }
    }

    @AfterEach
    fun restore() {
        CoreMessages.locale = locale
    }

    private fun change(key: String, locale: String, kind: Kind, before: String?, after: String?) =
        TranslationChange("common", key.split("."), locale, kind, before, after)

    private fun markdown(changes: List<TranslationChange>, lagging: List<LaggingLocale> = emptyList(), maxRows: Int = 100) =
        TranslationChangesMarkdown.of(changes, lagging, "en", maxRows) { namespace, path -> "$namespace:${path.joinToString(".")}" }

    @Test
    fun `a table per locale, then the keys with both values`() {
        val text = markdown(
            listOf(
                change("save", "en", Kind.MODIFIED, "Save", "Save it"),
                change("menu.home", "fr", Kind.ADDED, null, "Accueil"),
                change("old", "fr", Kind.REMOVED, "Vieux", null),
            ),
            listOf(LaggingLocale("common", listOf("save"), "de")),
        )

        assertEquals(
            """
            ## Translation changes

            | Locale | Added | Modified | Removed | Not updated |
            | --- | --- | --- | --- | --- |
            | de | 0 | 0 | 0 | 1 |
            | en | 0 | 1 | 0 | 0 |
            | fr | 1 | 0 | 1 | 0 |

            | Key | Locale | Change | Before | After |
            | --- | --- | --- | --- | --- |
            | `common:save` | en | Modified | Save | Save it |
            | `common:menu.home` | fr | Added |  | Accueil |
            | `common:old` | fr | Removed | Vieux |  |

            ### Not updated since en changed

            | Key | Locale |
            | --- | --- |
            | `common:save` | de |

            """.trimIndent(),
            text
        )
    }

    @Test
    fun `a value stays in its cell as written`() {
        val row = markdown(listOf(change("a_b|c", "en", Kind.MODIFIED, "a | b\nc", "<b>x</b> *y* &amp; @team #12 {{user_name}}"))).lines().last { "Modified" in it }

        assertEquals("| `common:a_b\\|c` | en | Modified | a \\| b<br>c | &lt;b>x&lt;/b> \\*y\\* &amp;amp; \\@team \\#12 {{user\\_name}} |", row)
    }

    @Test
    fun `a long list says how many rows it leaves out, the summary still counting them`() {
        val text = markdown((1..12).map { change("k$it", "en", Kind.ADDED, null, "v") }, maxRows = 10)

        assertTrue("| en | 12 | 0 | 0 | 0 |" in text, text)
        assertTrue("`common:k10`" in text && "`common:k11`" !in text, text)
        assertTrue("… and 2 more." in text, text)
    }

    @Test
    fun `a long value is cut`() {
        val text = markdown(listOf(change("k", "en", Kind.ADDED, null, "x".repeat(1_000))))

        assertTrue("x".repeat(200) + "…" in text && "x".repeat(201) !in text, text)
    }

    @Test
    fun `nothing changed`() {
        assertEquals("No translation changes.\n", markdown(emptyList()))
    }
}
