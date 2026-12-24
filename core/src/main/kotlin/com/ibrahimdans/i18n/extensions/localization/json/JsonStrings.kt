package com.ibrahimdans.i18n.extensions.localization.json

import com.fasterxml.jackson.core.io.JsonStringEncoder

/** The JSON spelling of a key or a value. */
object JsonStrings {

    /** [text] as a JSON string literal, quotes included. */
    fun quote(text: String): String = "\"${String(JsonStringEncoder.getInstance().quoteAsString(text))}\""
}
