package com.ibrahimdans.i18n.plugin.key

import com.ibrahimdans.i18n.plugin.key.lexer.Literal
import com.ibrahimdans.i18n.plugin.tree.ContextKey
import com.ibrahimdans.i18n.plugin.tree.ContextOption
import com.ibrahimdans.i18n.plugin.utils.nullableToList

/**
 * Represents translation key
 */
data class FullKey(
    val source: String,
    val ns: Literal?,
    val compositeKey:List<Literal>,
    val namespaces: List<String>? = null,
    val keyPrefix: List<Literal> = listOf(),
    val keyPrefixSource: String? = null,
    /**
     * i18next's `fallbackNS`: where the key is looked up once its hook's namespaces, or else the
     * default one, lack it. Set only for a key writing no namespace — one writing it is looked up
     * there alone, which keeps a typo in it visible.
     */
    val fallbackNamespaces: List<String> = listOf(),
    /**
     * The key is the message's source text, not an id: a Lingui `<Trans>` (see `RawKey.sourceText`).
     * A Lingui PO catalogue flags the other keys, the explicit ids, when it creates them.
     */
    val sourceText: Boolean = false,
    /**
     * i18next's `context` option (`t('friend', { context: 'male' })`): the key is then read as its
     * variant `friend_male` ([ContextKey]). Null for a call passing none, which reads the key itself.
     */
    val context: ContextOption? = null,
) {
    /**
     * The namespaces the key is looked up in: the one written in the key, or else those its hook
     * declares (`useTranslation(['dashboard', 'common'])`).
     *
     * A written namespace replaces the hook's, as i18next does. Both used to be combined, so
     * `t('dashboardd:stats.count')` under `useTranslation(['dashboard'])` resolved in `dashboard`:
     * the typo got a green gutter icon and translated hints while i18next finds nothing at runtime.
     */
    fun allNamespaces(): List<String> = ns?.text.nullableToList().ifEmpty { namespaces.orEmpty() }

    /**
     * The namespaces to *read* the key from: [allNamespaces], then the [fallbackNamespaces] i18next
     * tries after them. For resolving, hints, completion and usage counts — never for writing, which
     * goes to the key's own namespace: creating a missing key must not add it to the fallback file.
     * Empty for a key without any namespace, which keeps the plugin's own default lookup: its
     * [fallbackNamespaces] are then added by the callers that read them.
     */
    fun lookupNamespaces(): List<String> {
        val own = allNamespaces()
        return if (own.isEmpty()) own else (own + fallbackNamespaces).distinct()
    }

    /**
     * True when a segment of the key is only known at runtime: a template expression
     * (`` t(`status.${kind}`) ``, normalized to a `${…}` literal, or held inside the one segment
     * of a flat key, `status.${kind}`) or a wildcard, alone or beside static text
     * (`` t(`status.${kind}_short`) `` is read as the segment `*_short`). Such a key names no property that could be
     * created — the gutter click on one wrote a property literally called `${status}` into a
     * translation file.
     */
    val isDynamic: Boolean
        get() = compositeKey.any { it.text == "*" || Interpolation.isIn(it.text) || ("*" in it.text && Interpolation.isIn(source)) }

    /**
     * The key to create when this one is missing: under a fixed [context], its variant —
     * `t('friend', { context: 'male' })` creates `friend_male`, the key the call reads first.
     * The key itself otherwise: a dynamic context names no variant, and its base is the fallback.
     */
    fun keyToCreate(): FullKey {
        val value = (context as? ContextOption.Fixed)?.value ?: return this
        val last = compositeKey.lastOrNull()?.takeIf { source.endsWith(it.text) } ?: return this
        val variant = ContextKey.variant(last.text, value)
        return copy(
            source = source.dropLast(last.text.length) + variant,
            compositeKey = compositeKey.dropLast(1) + Literal(variant),
            context = null,
        )
    }
}