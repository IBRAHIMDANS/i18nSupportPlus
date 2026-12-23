package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * What a page asks for: the [key] shown, in its [namespace], as i18next names both. [locale] is the
 * one displayed, [directory] the absolute path of the application it comes from, which tells the
 * applications of a monorepo apart.
 */
internal data class OpenKeyRequest(
    val token: String,
    val key: String,
    val namespace: String? = null,
    val locale: String? = null,
    val directory: String? = null,
) {
    companion object {
        /** The request [body] writes, or null when it is none: no token, no key, not JSON. */
        fun parse(body: String): OpenKeyRequest? {
            val json = try {
                JsonParser.parseString(body) as? JsonObject
            } catch (_: JsonParseException) {
                null
            } ?: return null
            return OpenKeyRequest(
                json.text("token") ?: return null,
                json.text("key") ?: return null,
                json.text("namespace"),
                json.text("locale"),
                json.text("directory"),
            )
        }

        private fun JsonObject.text(name: String): String? =
            this[name]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
    }
}
