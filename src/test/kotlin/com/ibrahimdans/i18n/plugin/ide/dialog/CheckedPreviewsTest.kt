package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.actions.SyncPreviewDialog
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.util.Disposer
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The *Sync Keys* preview: only what is checked is written, and the review name's comment. */
class CheckedPreviewsTest : PlatformBaseTest() {

    private fun missing(key: String) = KeysSynchronizer.MissingEntry(
        key, "fr", mockk<LocalizationSource> { every { displayPath } returns "locales/fr/common.json" }, "Text"
    )

    @Test
    fun onlyTheCheckedKeysAreAdded() {
        val dialog = SyncPreviewDialog(project, listOf(missing("a"), missing("b")))
        try {
            assertEquals(listOf("a", "b"), dialog.selected().map { it.key })
            assertTrue(dialog.isOKActionEnabled)
            dialog.check(false)
            assertEquals(emptyList<Any>(), dialog.selected())
            assertFalse(dialog.isOKActionEnabled)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    /** The `&` of an entity was read as a mnemonic mark: the page showed `lt;alice@example.comgt;`. */
    @Test
    fun theReviewerExampleKeepsItsBrackets() {
        assertTrue("&lt;alice@example.com&gt;" in PluginBundle.message("settings.reviews.name.comment"))
    }
}
