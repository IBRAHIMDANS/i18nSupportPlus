package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A new name is refused in the dialog, with its reason, while it is typed. */
class RenameValidatorTest : PlatformBaseTest() {

    private fun assertRefused(validator: RenameValidator, name: String, reason: String) {
        assertFalse(validator.canClose(name), name)
        assertTrue(validator.getErrorText(name).orEmpty().contains(reason), validator.getErrorText(name))
    }

    @Test
    fun `a segment holds no separator nor backslash`() {
        val validator = RenameValidator.ofSegment(Config())

        assertRefused(validator, "button.save", "separator '.'")
        assertRefused(validator, "common:save", "separator ':'")
        assertRefused(validator, "sa\\ve", "character \\")
        assertTrue(validator.canClose(" save_all "))
    }

    @Test
    fun `an empty name waits, without a reason`() {
        val validator = RenameValidator.ofSegment(Config())

        assertFalse(validator.canClose(" "))
        assertNull(validator.getErrorText(" "))
    }

    @Test
    fun `an Angular id holds dots but no space`() {
        val validator = RenameValidator.ofAngularId()

        assertTrue(validator.canClose("home.title"))
        assertRefused(validator, "home title", "space")
    }
}
