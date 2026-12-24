package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** A value to write: [value] in the locale of the request, while the file still holds [expected] — null for none. */
internal data class ValueEdit(val value: String, val expected: String?)

/**
 * What a page asks for: the [key] shown, in its [namespace], as i18next names both. [locale] is the
 * one displayed, [directory] the absolute path of the application it comes from, which tells the
 * applications of a monorepo apart. [edit] is there in a request to write only.
 */
internal data class OpenKeyRequest(
    val token: String,
    val key: String,
    val namespace: String? = null,
    val locale: String? = null,
    val directory: String? = null,
    val edit: ValueEdit? = null,
) {
    companion object {
        /** The request [body] writes, or null when it is none: no token, no key, not JSON. */
        fun parse(body: String): OpenKeyRequest? {
            val json = jsonObjectOf(body) ?: return null
            return OpenKeyRequest(
                json.text("token") ?: return null,
                json.text("key") ?: return null,
                json.text("namespace"),
                json.text("locale"),
                json.text("directory"),
                json.string("value")?.let { ValueEdit(it, json.string("expected")) },
            )
        }
    }
}

/** The JSON object [body] writes, or null when it writes none. */
internal fun jsonObjectOf(body: String): JsonObject? = try {
    JsonParser.parseString(body) as? JsonObject
} catch (_: JsonParseException) {
    null
}

internal fun JsonObject.text(name: String): String? = string(name)?.takeIf { it.isNotBlank() }

/** As [text], a blank one included: a value may be. */
internal fun JsonObject.string(name: String): String? =
    this[name]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
