package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe

/**
 * Where engine API keys live, apart from the project files. An entry is a name, not an engine: which one holds
 * the key of an engine is decided by [keyAccess] and [bindKey] only.
 */
interface ApiKeyStore {
    fun get(entry: String): String
    fun set(entry: String, key: String)
}

/** The IDE's password safe: the OS keychain or KeePass, as the user configured it. */
object PasswordSafeApiKeys : ApiKeyStore {

    private fun attributes(entry: String) =
        CredentialAttributes(generateServiceName("i18n Support Plus", "translate.$entry"))

    override fun get(entry: String): String = PasswordSafe.instance.getPassword(attributes(entry)).orEmpty()

    override fun set(entry: String, key: String) =
        PasswordSafe.instance.setPassword(attributes(entry), key.ifEmpty { null })
}

/** Whether an engine may be sent the texts, with its stored key. Not data classes: `toString` would print the key. */
internal sealed interface KeyAccess {

    /** [key] may be sent; it is empty for an engine that has none. */
    class Granted(val key: String) : KeyAccess

    /**
     * [key] was entered for another address than [address], the one the engine points to now. An empty [key]:
     * the engine has none, and the user never entered nor confirmed [address] on this machine.
     */
    class Withheld(val address: String, val key: String) : KeyAccess {
        /**
         * Whether [address] names one host the user can confirm. Not `https://{target}/`: a locale is the name of a
         * project's file, so confirming the URL as written would let the project choose the host.
         */
        val confirmable: Boolean get() = originOf(address) != null
    }
}

private val AUTHORITY = Regex("""^(https?)://([^/?#]*)""", RegexOption.IGNORE_CASE)
private val HOST_AND_PORT = Regex("""([a-z0-9._-]+|\[[0-9a-f:.]+])(?::(\d{0,5}))?""", RegexOption.IGNORE_CASE)

/**
 * Scheme, host and port [url] is requested at, written one way: lower case, no user-info, no default port.
 * Null for anything not plainly readable as such — a placeholder in the host included —, which no key is sent to.
 */
internal fun originOf(url: String): String? {
    val (scheme, authority) = AUTHORITY.find(url.trim())?.destructured ?: return null
    val (host, port) = HOST_AND_PORT.matchEntire(authority.substringAfter('@'))?.destructured ?: return null
    val origin = "$scheme://$host".lowercase()
    val written = port.toIntOrNull() ?: return origin
    return if (written == (if (scheme.equals("https", ignoreCase = true)) 443 else 80)) origin else "$origin:$written"
}

private val LOOPBACK = Regex("""https?://(localhost|127(\.\d{1,3}){3}|\[::1])(:\d+)?""")

/** Whether [origin], as [originOf] writes it, is this machine. */
internal fun isLoopback(origin: String): Boolean = LOOPBACK.matches(origin)

// The engine's id comes from the project file: a space, which no origin holds, keeps it apart from the origin,
// and [legacyEntry] keeps it from naming one of these entries.
private fun boundEntry(origin: String, engineId: String) = "@$origin $engineId"
private fun originsEntry(engineId: String) = "@origins $engineId"

/** The entry of the versions that stored one key per engine, whatever its URL. */
private fun legacyEntry(engineId: String): String? = engineId.takeUnless { it.startsWith("@") }

/** DeepL's address for Pro accounts; the preset has the one for Free accounts. */
private const val DEEPL_PRO = "https://api.deepl.com"

/** The addresses of the vendor a preset is for: the only ones known for a key stored without its address. */
private fun presetOrigins(presetId: String): List<String> =
    listOfNotNull(TranslationEngines.preset(presetId)?.let { originOf(it.url) }, DEEPL_PRO.takeIf { presetId == "deepl" })

private fun ApiKeyStore.origins(engineId: String): List<String> = get(originsEntry(engineId)).lines().filter { it.isNotEmpty() }

/**
 * The key [keys] holds for this engine at the address its URL gives. The URL is the project file's, so a key
 * entered for another address is withheld until the user enters or confirms it in the settings. A key stored
 * by an earlier version, with no address, counts as entered for the engine's preset: see [presetOrigins].
 *
 * An engine without a key still receives the texts: its address must have been entered or confirmed the same way,
 * unless it is this machine or the preset's own (an engine asking for a key nobody stored counts as one without a key).
 *
 * Reads the keychain: never on the EDT.
 */
internal fun EngineState.keyAccess(keys: ApiKeyStore): KeyAccess {
    val origin = originOf(url)
    val known = origin != null && (isLoopback(origin) || origin in presetOrigins(preset))
    if (listOf(url, headers, body).none { "{apiKey}" in it }) {
        return if (known || origin in keys.origins(id)) KeyAccess.Granted("") else KeyAccess.Withheld(origin ?: url.trim(), "")
    }
    val bound = origin?.let { keys.get(boundEntry(it, id)) }.orEmpty()
    if (bound.isNotEmpty()) return KeyAccess.Granted(bound)
    val origins = keys.origins(id)
    // Entered as empty for this address: a server that asks for no key.
    if (origin in origins) return KeyAccess.Granted("")
    val legacy = legacyEntry(id)?.let(keys::get).orEmpty()
    if (legacy.isNotEmpty() && origin != null && origin in presetOrigins(preset)) {
        return KeyAccess.Granted(legacy)
    }
    val elsewhere = origins.map { keys.get(boundEntry(it, id)) }.firstOrNull { it.isNotEmpty() } ?: legacy
    return if (elsewhere.isEmpty() && known) KeyAccess.Granted("") else KeyAccess.Withheld(origin ?: url.trim(), elsewhere)
}

/** Stores [key], entered by the user, for this engine at the address its URL gives. */
internal fun EngineState.bindKey(keys: ApiKeyStore, key: String) {
    val origin = originOf(url) ?: return
    val origins = keys.origins(id)
    if (origin !in origins) keys.set(originsEntry(id), (origins + origin).joinToString("\n"))
    keys.set(boundEntry(origin, id), key)
}

/**
 * Remembers the address the user typed for this engine, without a key. Not when a key entered for another address
 * exists: it is still to be entered or confirmed.
 */
internal fun EngineState.bindAddress(keys: ApiKeyStore) {
    if ((keyAccess(keys) as? KeyAccess.Withheld)?.key?.isEmpty() == true) bindKey(keys, "")
}

/** Removes every key stored for the engine [engineId]. */
internal fun ApiKeyStore.forgetEngine(engineId: String) {
    origins(engineId).forEach { set(boundEntry(it, engineId), "") }
    set(originsEntry(engineId), "")
    legacyEntry(engineId)?.let { set(it, "") }
}

/** What the user reads when a key, or the texts of an engine without one, are withheld. */
internal fun KeyAccess.Withheld.message(engineName: String): String =
    when {
        !confirmable -> PluginBundle.message("translate.error.noHost", engineName, address)
        key.isEmpty() -> PluginBundle.message("translate.error.address", engineName, address)
        else -> PluginBundle.message("translate.error.keyAddress", engineName, address)
    }

/** [engine] asked with its key, or failing every text, none sent, while the key or the address is withheld. */
internal class KeyCheckedProvider(
    private val engine: EngineState,
    private val keys: ApiKeyStore,
    private val withKey: (String) -> TranslationProvider
) : TranslationProvider {

    /** Read by the first request only: the keychain is too slow to open where a provider is only made to know there is one. */
    private val access by lazy { engine.keyAccess(keys) }

    private val delegate by lazy { (access as? KeyAccess.Granted)?.let { withKey(it.key) } }

    override fun translate(request: TranslationRequest, cancellation: Cancellation?): List<Translation> =
        delegate?.translate(request, cancellation)
            ?: Translation.Failed((access as KeyAccess.Withheld).message(engine.name)).let { failed -> request.texts.map { failed } }
}

/** [KeyCheckedProvider] for an LLM asked to proofread: nothing is sent while the key is withheld. [access] is read by the first request. */
internal class KeyCheckedProofreader(
    private val engineName: String,
    private val access: Lazy<KeyAccess>,
    private val delegate: Proofreader
) : Proofreader {

    override val engines: List<TranslatedBy> get() = delegate.engines

    override fun proofread(request: ProofreadRequest, cancellation: Cancellation?): ProofreadOutcome =
        (access.value as? KeyAccess.Withheld)?.let { ProofreadOutcome.Failed(it.message(engineName)) } ?: delegate.proofread(request, cancellation)
}
