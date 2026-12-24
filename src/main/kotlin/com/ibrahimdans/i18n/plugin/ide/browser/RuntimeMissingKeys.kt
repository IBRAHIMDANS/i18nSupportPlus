package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

/**
 * A key the running application did not find, as i18next names it: the [locale] is the one displayed,
 * [defaultValue] the text of the call shown meanwhile, and [directory] the application's folder.
 */
internal data class RuntimeMissingKey(
    val key: String,
    val namespace: String? = null,
    val locale: String? = null,
    val defaultValue: String? = null,
    val directory: String? = null,
)

/** What a page sends to have the keys it misses listed. Everything in it but the token comes from the page. */
internal data class MissingKeysRequest(val token: String, val keys: List<RuntimeMissingKey>) {
    companion object {
        private const val MAX_NAME = 200
        private const val MAX_KEY = 1_000
        private const val MAX_VALUE = 5_000

        /**
         * The request [body] writes, or null when it is none. A key that is none, or too long to be one, is
         * left out; a default value too long is not cut, which would propose half a text: it is left out too.
         */
        fun parse(body: String): MissingKeysRequest? {
            val json = jsonObjectOf(body) ?: return null
            val token = json.text("token") ?: return null
            val keys = json["keys"] as? JsonArray ?: return null
            val directory = json.text("directory")
            return MissingKeysRequest(token, keys.asSequence().filterIsInstance<JsonObject>().mapNotNull { entry ->
                val key = entry.text("key")?.takeIf { it.length <= MAX_KEY } ?: return@mapNotNull null
                val namespace = entry.text("namespace")
                if (namespace != null && namespace.length > MAX_NAME) return@mapNotNull null
                RuntimeMissingKey(
                    key,
                    namespace,
                    entry.text("locale")?.takeIf { it.length <= MAX_NAME },
                    entry.text("value")?.takeIf { it.length <= MAX_VALUE },
                    directory,
                )
            }.take(RuntimeMissingKeys.MAX_KEPT).toList())
        }
    }
}

/** The keys the running application reported missing since the project opened: kept in memory only. */
@Service(Service.Level.PROJECT)
internal class RuntimeMissingKeys(private val project: Project) {

    /** By application, namespace and key: reported again, a key keeps its place. */
    private val reported = LinkedHashMap<List<String?>, RuntimeMissingKey>()

    fun report(keys: List<RuntimeMissingKey>) {
        synchronized(reported) {
            keys.forEach { reported[listOf(it.directory, it.namespace, it.key)] = it }
            // The oldest go first: what is on the page now is what the user is looking at.
            while (reported.size > MAX_KEPT) reported.remove(reported.keys.first())
        }
        project.messageBus.syncPublisher(CHANGED).reported()
    }

    /**
     * The keys reported that no locale of their application holds: one created since is not missing any
     * more, whatever the page still shows. Reads the translation files: never on the EDT.
     */
    fun missing(): List<RuntimeMissingKey> {
        val all = synchronized(reported) { reported.values.toList() }
        if (all.isEmpty()) return all
        val config = Settings.getInstance(project).config()
        return all.groupBy { it.directory }.flatMap { (directory, keys) ->
            val existing = TranslationDataLoader.loadAllTranslations(project, BrowserKeyOpener.moduleOf(config, project, directory)).keys
            keys.filter { asked -> BrowserKeyOpener.spellingsOf(asked.namespace, asked.key, config).none { it in existing } }
        }
    }

    /** Told on [CHANGED] that keys were reported, off the EDT. */
    fun interface Listener {
        fun reported()
    }

    companion object {
        const val MAX_KEPT = 500

        @JvmField
        val CHANGED: Topic<Listener> = Topic.create("i18n keys missing at runtime", Listener::class.java)

        fun getInstance(project: Project): RuntimeMissingKeys = project.service()
    }
}
