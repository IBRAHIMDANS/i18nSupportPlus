package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a new namespace can be named, and when the prompt says why it cannot. */
class NamespaceNameValidatorTest {

    @Test
    fun `accepts letters, digits, hyphens and underscores`() {
        listOf("common", "auth", "user-profile", "user_profile", "ns2", "A-1").forEach {
            assertTrue(NamespaceNameValidator.isValid(it), "expected '$it' to be accepted")
        }
    }

    @Test
    fun `trims before validating`() {
        // The caller trims the accepted value too, so the validator must not refuse what it keeps.
        assertTrue(NamespaceNameValidator.isValid("  common  "))
    }

    @Test
    fun `rejects an empty or blank name`() {
        listOf(null, "", "   ").forEach {
            assertFalse(NamespaceNameValidator.isValid(it), "expected '$it' to be rejected")
        }
    }

    @Test
    fun `rejects anything that would not make a file name`() {
        // A namespace names a translation file: a separator or a path segment cannot be one.
        listOf("common.json", "ns/sub", "ns:key", "a b", "üser").forEach {
            assertFalse(NamespaceNameValidator.isValid(it), "expected '$it' to be rejected")
        }
    }

    @Test
    fun `says why a name is refused, once something is typed`() {
        assertNull(NamespaceNameValidator.getErrorText(""))
        assertNull(NamespaceNameValidator.getErrorText("user_profile"))
        assertEquals(PluginBundle.message("toolwindow.action.add.namespace.invalid"), NamespaceNameValidator.getErrorText("ns/sub"))
    }
}
