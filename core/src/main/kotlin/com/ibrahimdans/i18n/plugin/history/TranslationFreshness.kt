package com.ibrahimdans.i18n.plugin.history

/**
 * One version of a translation file: the string value of each key path as it read at [commit].
 * [order] places the version in time — a higher order is a newer commit — and is shared by the
 * reference file and the translation file, whose versions are taken at the same commits.
 */
data class TranslationVersion(val commit: String, val order: Int, val values: Map<List<String>, String>)

/**
 * The versions of a file, oldest first. [truncated] is true when the history stops before the
 * file's first commit (a shallow clone, a depth limit): then the first version is only the oldest
 * known state, not the file's creation.
 */
data class FileHistory(val versions: List<TranslationVersion>, val truncated: Boolean = false)

/** Whether a translation still follows the reference value it was written from. */
enum class Freshness { UP_TO_DATE, STALE, UNKNOWN }

/**
 * The state of one key. For [Freshness.STALE], [commit] is the first reference commit that changed
 * the source after the translation's last change, [oldSource] the source the translation was
 * written from and [newSource] the reference value now. [value] is the translation's value in the
 * newest version, to tell a translation edited since from the one the history was read on.
 */
data class KeyFreshness(
    val status: Freshness,
    val commit: String? = null,
    val oldSource: String? = null,
    val newSource: String? = null,
    val value: String? = null,
)

/**
 * Which translations are stale, from the history of a reference file and of a translation file:
 * a translation is stale when its reference value changed in a commit after the translation's last
 * change. Values are compared per key on each version — no line blame — so sorting or reformatting
 * a file changes nothing.
 *
 * A translation changed in the same commit as its source is up to date. What the history cannot
 * settle is [Freshness.UNKNOWN], never stale: a key whose reference counterpart appeared after the
 * translation (a rename), or a translation unchanged over a [FileHistory.truncated] history, whose
 * source may have changed before the window. Pure: no git, no I/O.
 */
object TranslationFreshness {

    fun evaluate(reference: FileHistory, translation: FileHistory): Map<List<String>, KeyFreshness> {
        val newestReference = reference.versions.lastOrNull()?.values ?: return emptyMap()
        val newestTranslation = translation.versions.lastOrNull()?.values ?: return emptyMap()
        val oldestTranslation = translation.versions.first().order
        val result = linkedMapOf<List<String>, KeyFreshness>()
        for ((key, value) in newestTranslation) {
            val source = newestReference[key] ?: continue
            val sourceLine = timeline(reference, key)
            val translationLine = timeline(translation, key)
            // The translation's last change; unknown, and at best the oldest version, when it predates the window.
            val changedAt = translationLine.lastSetAt ?: oldestTranslation
            val sourceBorn = sourceLine.bornAt
            result[key] = when {
                sourceBorn != null && sourceBorn > changedAt -> KeyFreshness(Freshness.UNKNOWN, value = value)
                else -> {
                    val change = sourceLine.changes.firstOrNull { it.order > changedAt }
                    when {
                        change != null -> KeyFreshness(Freshness.STALE, change.commit, change.old, source, value)
                        translationLine.lastSetAt == null && translation.truncated -> KeyFreshness(Freshness.UNKNOWN, value = value)
                        else -> KeyFreshness(Freshness.UP_TO_DATE, value = value)
                    }
                }
            }
        }
        return result
    }

    private class Change(val order: Int, val commit: String, val old: String)

    /**
     * [bornAt]: the order of the version that last added the key; null when it was there from the
     * first version of a truncated history. [lastSetAt]: the order of the last version that added
     * the key or changed its value, null when none did. [changes]: the value changes, in order.
     */
    private class Timeline(val bornAt: Int?, val lastSetAt: Int?, val changes: List<Change>)

    private fun timeline(history: FileHistory, key: List<String>): Timeline {
        var bornAt: Int? = null
        var lastSetAt: Int? = null
        val changes = mutableListOf<Change>()
        var previous: String? = null
        history.versions.forEachIndexed { index, version ->
            val current = version.values[key]
            // A truncated history opens on a state, not on a creation.
            val preexisting = index == 0 && history.truncated
            if (current != previous) {
                when {
                    current == null -> {}
                    previous == null -> {
                        if (!preexisting) {
                            bornAt = version.order
                            lastSetAt = version.order
                        }
                    }
                    else -> {
                        changes += Change(version.order, version.commit, previous!!)
                        lastSetAt = version.order
                    }
                }
                if (current == null) bornAt = null
            }
            previous = current
        }
        return Timeline(bornAt, lastSetAt, changes)
    }
}
