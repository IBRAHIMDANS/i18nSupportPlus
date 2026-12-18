package com.ibrahimdans.i18n.plugin.check

private val WHITESPACE = Regex("\\s+")

/**
 * Whether [text] has more than one word holding a letter: what a translator would have changed. A single
 * word — `Email`, a brand name — is the same in many languages.
 */
fun isSentence(text: String): Boolean = text.split(WHITESPACE).count { word -> word.any { it.isLetter() } } > 1
