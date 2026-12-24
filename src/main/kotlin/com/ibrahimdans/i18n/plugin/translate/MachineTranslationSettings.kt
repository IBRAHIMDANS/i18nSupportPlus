package com.ibrahimdans.i18n.plugin.translate

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.XmlSerializerUtil
import java.util.UUID

/**
 * One engine as the project stores it: an [EngineConfig] with mutable fields and a no-arg
 * constructor for XML serialization, its headers one `Name: value` per line. [id] is unique per
 * entry — two OpenAI-compatible engines can coexist — and, with the address of [url], names its API key: see [keyAccess].
 * The key itself is never stored here: this file lives in `.idea/`, often versioned.
 *
 * [glossaryId] and [glossaryDictionaries] are the glossary the engine keeps on its side (DeepL), written
 * when a translation creates or updates it — see [DeeplGlossary].
 */
data class EngineState(
    var id: String = "",
    var preset: String = "",
    var name: String = "",
    var url: String = "",
    var headers: String = "",
    var body: String = "",
    var responsePath: String = "",
    var unescapeHtml: Boolean = false,
    var local: Boolean = false,
    override var glossaryId: String = "",
    override var glossaryDictionaries: MutableMap<String, String> = linkedMapOf()
) : RemoteGlossaryStore {
    constructor() : this("", "", "", "", "", "", "", false, false)

    /** [local] says the engine can run on this machine; it does while its [url] stays on it. */
    fun runsHere(): Boolean = local && originOf(url)?.let(::isLoopback) == true

    fun toConfig(glossary: Glossary = Glossary.EMPTY, style: Style = Style.EMPTY): EngineConfig {
        val presetConfig = TranslationEngines.preset(preset)
        // An entry saved before its preset's request took `{glossary}`, `{instruction}`, then `{formality}`, sends
        // the preset's request of today: the same request while they are empty, the project's settings once given.
        val sent = presetConfig?.body?.takeIf { body in OPTIONAL_SLOTS.runningFold(it) { older, slot -> older.replace(slot, "") } } ?: body
        return EngineConfig(
            id = id, name = name, url = url.trim(),
            headers = headers.lines().mapNotNull { line ->
                line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim() to line.substring(it + 1).trim() }
            }.toMap(),
            body = sent, responsePath = responsePath.trim(), unescapeHtml = unescapeHtml, local = runsHere(),
            // The batch form is the preset's, valid while the entry still sends the preset's request:
            // a changed URL (DeepL Pro) keeps it, a rewritten body does not.
            batch = presetConfig?.takeIf { it.body == sent && it.responsePath == responsePath.trim() }?.batch,
            glossary = glossary,
            // Same rule for the engine's own glossary: its API stands beside the preset's request.
            nativeGlossary = presetConfig?.takeIf { it.body == sent && it.responsePath == responsePath.trim() }?.nativeGlossary,
            remoteGlossary = this,
            style = style
        )
    }

    companion object {
        /**
         * What a preset's request took after it was first saved, the latest first: a placeholder inside an LLM
         * prompt, or a whole field of DeepL's JSON — DeepL takes `"formality": "default"`, not an empty one.
         */
        private val OPTIONAL_SLOTS = listOf(", \"formality\": \"{formality}\"", INSTRUCTION_SLOT, "{glossary}")

        /** A new entry filled from [preset], with an id of its own. */
        fun of(preset: EngineConfig): EngineState = EngineState(
            id = UUID.randomUUID().toString(), preset = preset.id, name = preset.name, url = preset.url,
            headers = headerLines(preset.headers),
            body = preset.body, responsePath = preset.responsePath, unescapeHtml = preset.unescapeHtml, local = preset.local
        )

        private fun headerLines(headers: Map<String, String>): String = headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }

        private const val GOOGLE = "google-cloud"

        /** The Google preset's URL until its key moved to a header: a URL ends up in proxy and server logs. */
        internal const val LEGACY_GOOGLE_URL = "https://translation.googleapis.com/language/translate/v2?key={apiKey}"
    }

    /**
     * This entry, a Google one saved with the key in [LEGACY_GOOGLE_URL] sending it in the preset's header instead —
     * the same request otherwise. Any other entry, an edited URL included, is returned as it is.
     */
    fun withKeyInHeader(): EngineState {
        if (preset != GOOGLE || url.trim() != LEGACY_GOOGLE_URL) return this
        val google = TranslationEngines.preset(GOOGLE) ?: return this
        val written = headers.lines().map { it.substringBefore(':').trim() }
        val added = google.headers.filterKeys { name -> written.none { it.equals(name, ignoreCase = true) } }
        return copy(url = google.url, headers = listOf(headers.trim(), headerLines(added)).filter { it.isNotEmpty() }.joinToString("\n"))
    }
}

/**
 * One term of the project's glossary as stored: [translations] by locale (`fr`, `pt_BR`), none for a
 * term never translated — a product name. See [Glossary].
 */
data class GlossaryTerm(
    var term: String = "",
    var translations: MutableMap<String, String> = linkedMapOf()
) {
    constructor() : this("", linkedMapOf())

    companion object {
        /**
         * The glossary as the settings page writes it, one term per line: `Acme` alone is kept as it
         * is, `cart = fr: panier; de: Warenkorb` is translated so. A blank line or term is skipped.
         */
        fun parse(text: String): MutableList<GlossaryTerm> = text.lines().mapNotNull { line ->
            val term = line.substringBefore('=').trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            GlossaryTerm(term, byLocale(line.substringAfter('=', "")))
        }.toMutableList()

        /** [terms] written as [parse] reads them. */
        fun format(terms: List<GlossaryTerm>): String = terms.joinToString("\n") { term ->
            if (term.translations.isEmpty()) term.term else term.term + " = " + formatByLocale(term.translations)
        }

        /** [terms] as the engines read them. */
        fun glossary(terms: List<GlossaryTerm>): Glossary =
            Glossary(terms.filter { it.term.isNotBlank() }.map { Glossary.Term(it.term.trim(), it.translations.toMap()) })
    }
}

/** `fr: panier; de: Warenkorb` as values by locale; a part without a locale or a value is skipped. */
internal fun byLocale(text: String): MutableMap<String, String> {
    val values = linkedMapOf<String, String>()
    text.split(';').forEach { part ->
        val locale = part.substringBefore(':', "").trim()
        val value = part.substringAfter(':', "").trim()
        if (locale.isNotEmpty() && value.isNotEmpty()) values[locale] = value
    }
    return values
}

/** [values] written as [byLocale] reads them. */
internal fun formatByLocale(values: Map<String, String>): String = values.entries.joinToString("; ") { "${it.key}: ${it.value}" }

/**
 * The project's form of address by locale, as the settings page writes it: `de: informal; fr: formal`.
 * Only `formal` and `informal` are kept, in lower case — the default needs no entry.
 */
object FormalitySetting {

    fun parse(text: String): MutableMap<String, String> =
        byLocale(text).mapValues { it.value.lowercase() }.filterValues { it in NAMES }.toMutableMap()

    fun format(formality: Map<String, String>): String = formatByLocale(formality)

    /** [formality] and [instruction] as the engines read them. */
    fun style(formality: Map<String, String>, instruction: String): Style = Style(
        formality.mapNotNull { (locale, name) -> NAMES[name.lowercase()]?.let { locale to it } }.toMap(),
        instruction
    )

    private val NAMES = mapOf("formal" to Formality.FORMAL, "informal" to Formality.INFORMAL)
}

/**
 * Machine translation for one project. Off by default: the text of the translations leaves for the
 * engine chosen, so each project opts in on its own (TASK-Q decision). Kept apart from `Settings` /
 * `Config`, in its own file of `.idea/`.
 */
@Service(Service.Level.PROJECT)
@State(name = "i18nMachineTranslation", storages = [Storage("i18nMachineTranslation.xml")])
class MachineTranslationSettings : PersistentStateComponent<MachineTranslationSettings.Settings> {

    data class Settings(
        var enabled: Boolean = false,
        var engines: MutableList<EngineState> = mutableListOf(),
        /** Terms kept as they are or translated one way, by every engine of the project. */
        var glossary: MutableList<GlossaryTerm> = mutableListOf(),
        /** The form of address by locale (`de` → `informal`), see [FormalitySetting]. */
        var formality: MutableMap<String, String> = linkedMapOf(),
        /** The project's instructions to the LLM engines, one per line, sent before the key's own. */
        var instruction: String = ""
    ) {
        /** The [formality] and [instruction] as the engines read them. */
        fun style(): Style = FormalitySetting.style(formality, instruction)

        /** A deep copy: nothing changed in it changes this one. */
        fun detached(): Settings = Settings(
            enabled,
            engines.map { it.copy(glossaryDictionaries = LinkedHashMap(it.glossaryDictionaries)) }.toMutableList(),
            glossary.map { it.copy(translations = LinkedHashMap(it.translations)) }.toMutableList(),
            LinkedHashMap(formality),
            instruction
        )
    }

    private var state = Settings()

    override fun getState(): Settings = state

    override fun loadState(loaded: Settings) {
        state = Settings()
        XmlSerializerUtil.copyBean(loaded, state)
        state.engines = state.engines.map { it.withKeyInHeader() }.toMutableList()
    }

    /** A detached copy, edited by the settings page until *Apply*. */
    fun copy(): Settings = state.detached()

    /**
     * The engines as one provider, tried in order — null when the project has not opted in or
     * configured none, which callers read as "no machine translation here".
     */
    fun provider(keys: ApiKeyStore = PasswordSafeApiKeys, transport: HttpTransport = IdeHttpTransport): TranslationProvider? {
        if (!state.enabled || state.engines.isEmpty()) return null
        val glossary = GlossaryTerm.glossary(state.glossary)
        val style = state.style()
        return FallbackTranslationProvider(state.engines.map { engine ->
            val config = engine.toConfig(glossary, style)
            KeyCheckedProvider(engine, keys) { key -> TranslationEngines.provider(listOf(config), { key }, transport, IdeGlossaryWarning) }
        })
    }

    /**
     * The LLM engines as one proofreader, tried in order — null when the project has not opted in or
     * configured none. Reads no key: the first request does.
     */
    fun proofreader(keys: ApiKeyStore = PasswordSafeApiKeys, transport: HttpTransport = IdeHttpTransport): Proofreader? {
        if (!state.enabled) return null
        val glossary = GlossaryTerm.glossary(state.glossary)
        val style = state.style()
        return state.engines.mapNotNull { engine ->
            // The key goes with the address of this request, whatever the settings become meanwhile.
            val asked = engine.copy()
            val access = lazy { asked.keyAccess(keys) }
            HttpProofreader.of(asked.toConfig(glossary, style), { (access.value as? KeyAccess.Granted)?.key.orEmpty() }, transport)
                ?.let { KeyCheckedProofreader(asked.name, access, it) }
        }.takeIf { it.isNotEmpty() }?.let(::FallbackProofreader)
    }

    /**
     * Whether one of the engines would send an instruction typed in the key's dialog: machine translation
     * on, and an engine's request holding `{instruction}` — the LLM presets, not DeepL nor Google.
     */
    fun readsInstruction(): Boolean =
        state.enabled && state.engines.any { INSTRUCTION_SLOT in it.toConfig().body }

    /** Whether the engine asked first gets the line breaks of a text masked, which an estimate counts. */
    fun masksLineBreaks(): Boolean = state.enabled && state.engines.firstOrNull()?.unescapeHtml == true

    companion object {
        fun getInstance(project: Project): MachineTranslationSettings = project.getService(MachineTranslationSettings::class.java)
    }
}

private const val INSTRUCTION_SLOT = "{instruction}"
