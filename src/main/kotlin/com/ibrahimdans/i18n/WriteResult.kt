package com.ibrahimdans.i18n

import com.ibrahimdans.i18n.plugin.utils.PluginBundle

/**
 * What writing one translation did: written, or left as it is with the reason to tell the user.
 *
 * Returned by every function writing a key or its value, down to the formats' own, so that nothing
 * is reported as done that is not.
 */
enum class WriteResult(private val reasonKey: String?) {
    WRITTEN(null),

    /** The file already holds a value the caller asked not to replace. */
    KEPT(null),

    /** The key holds other keys or a list there, or a level of its path holds a text. */
    CONFLICT("write.refused.conflict"),

    /** The value is a number, a boolean or an expression: as a text, it could break the application. */
    NOT_A_TEXT("write.refused.not.a.text"),

    /** A gettext plural entry: one text cannot fill its forms. */
    PLURAL("write.refused.plural"),

    /** The object that should hold the key is built in code. */
    BUILT_IN_CODE("write.refused.built.in.code"),

    /** The plugin does not write this value in a file of this format. */
    UNSUPPORTED("write.refused.unsupported");

    val written: Boolean get() = this == WRITTEN

    /** Whether nothing was written although the caller asked for it: [KEPT] is what it asked for. */
    val refused: Boolean get() = reasonKey != null

    /** Why nothing was written, to follow the name of a file; empty when the write is not [refused]. */
    fun reason(): String = reasonKey?.let { PluginBundle.message(it) }.orEmpty()
}
