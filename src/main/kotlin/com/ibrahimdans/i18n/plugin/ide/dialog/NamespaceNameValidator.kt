package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.ui.InputValidatorEx

/**
 * What a new namespace can be named, checked while the user types wherever one is asked for. It names
 * a translation file: letters, digits, hyphens and underscores, never a path. Trimmed first, as the
 * callers trim the name they accept.
 */
internal object NamespaceNameValidator : InputValidatorEx {

    private val NAME = Regex("[a-zA-Z0-9_-]+")

    fun isValid(name: String?): Boolean = name?.trim()?.matches(NAME) == true

    override fun checkInput(inputString: String?): Boolean = isValid(inputString)

    override fun canClose(inputString: String?): Boolean = isValid(inputString)

    /** Nothing on an empty field: the name is still to be typed. */
    override fun getErrorText(inputString: String?): String? =
        if (inputString.isNullOrBlank() || isValid(inputString)) null
        else PluginBundle.message("toolwindow.action.add.namespace.invalid")
}
