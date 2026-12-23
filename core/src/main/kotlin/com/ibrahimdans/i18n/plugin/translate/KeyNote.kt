package com.ibrahimdans.i18n.plugin.translate

/**
 * What the team wrote about a key for whoever translates it: what the text is for, and how long it
 * may be. The code tells an engine where a text is shown; only a person knows that it is ironic, or
 * that the button holds twelve characters.
 */
data class KeyNote(val description: String = "", val maxLength: Int? = null) {

    val isEmpty: Boolean get() = description.isBlank() && maxLength == null

    /** This note in the words an engine reads, on one line and without a final period; empty when there is nothing to say. */
    fun sentence(): String = listOfNotNull(
        description.replace(BREAKS, " ").trim().trimEnd('.').takeIf { it.isNotEmpty() },
        maxLength?.let { "At most $it characters" },
    ).joinToString(". ")

    private companion object {
        val BREAKS = Regex("\\s*\\R\\s*")
    }
}
