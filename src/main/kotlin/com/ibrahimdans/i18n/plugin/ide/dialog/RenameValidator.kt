package com.ibrahimdans.i18n.plugin.ide.dialog

import com.ibrahimdans.i18n.extensions.technology.angulari18n.AngularI18nIds
import com.ibrahimdans.i18n.plugin.ide.actions.KeyLevelRename
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.ui.InputValidatorEx

/**
 * Refuses a new name while it is typed, with [refusal]'s reason: once the dialog is closed, what was typed is
 * lost. Nothing is said of an empty name, still to be typed: only the button waits for it.
 */
internal class RenameValidator(private val refusal: (String) -> String?) : InputValidatorEx {

    override fun getErrorText(inputString: String?): String? = inputString?.trim()?.takeIf { it.isNotEmpty() }?.let(refusal)

    override fun checkInput(inputString: String?): Boolean = !inputString.isNullOrBlank() && getErrorText(inputString) == null

    override fun canClose(inputString: String?): Boolean = checkInput(inputString)

    companion object {
        /**
         * For one segment of a key: a separator would move the key, and no file nor call takes a backslash. A quote is
         * refused later, by the texts it would break, once they are found.
         */
        fun ofSegment(config: Config) = RenameValidator { name ->
            KeyLevelRename.separatorIn(name, config)?.let { PluginBundle.message("action.rename.separator", name, it) }
                ?: KeyLevelRename.unwritableChar(name, emptyList())?.let { PluginBundle.message("action.rename.unwritable", name, it.toString()) }
        }

        /** For an Angular message id, whole: Angular ends it at the first space. */
        fun ofAngularId() = RenameValidator { id ->
            PluginBundle.message("action.rename.angular.invalid").takeIf { !AngularI18nIds.isId(id) }
        }
    }
}
