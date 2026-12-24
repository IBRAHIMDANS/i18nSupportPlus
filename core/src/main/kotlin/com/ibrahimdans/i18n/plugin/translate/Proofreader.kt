package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.check.ValueCheck
import com.ibrahimdans.i18n.plugin.tree.PluralKey
import com.ibrahimdans.i18n.plugin.utils.IcuPluralRewriter

/**
 * A translation to proofread: the text the project holds under [key], the [source] it is translated from,
 * and what the team wrote about the key ([KeyNote.sentence]), empty without any.
 */
data class ProofreadEntry(val key: String, val source: String, val translation: String, val note: String = "") {

    /** The characters read by the engine for this entry, its [key] and [note] aside. */
    val characters: Int get() = source.codePointCount(0, source.length) + translation.codePointCount(0, translation.length)
}

/** [entries], translations from the locale [source] into [target]. */
data class ProofreadRequest(val entries: List<ProofreadEntry>, val source: String, val target: String)

/**
 * What an engine finds wrong with [entry]: the [problem] in a sentence, and the text it proposes instead,
 * null when it proposes none. Both are an engine's words: shown to a person, never written as a translation.
 */
data class ProofreadRemark(val entry: ProofreadEntry, val problem: String, val proposal: String? = null) {

    /**
     * Whether [proposal] keeps the variables, tags and plural branches a text of [target] must have, so that it
     * can be offered as a value to write; false without a proposal. An i18next plural form may leave the count
     * out ("One item"): it may hold what the translation it corrects does.
     */
    fun isApplicable(target: String): Boolean {
        val text = proposal ?: return false
        if (!ValueCheck.balanced(text) && ValueCheck.balanced(entry.source)) return false
        if (PluralTranslationPlan.isIcuPlural(entry.source)) {
            val expected = PluralTranslationPlan.icu(entry.source, target)?.source ?: return false
            return IcuPluralRewriter.mismatches(text, target)?.isEmpty() == true && PlaceholderMask.samePlaceholders(expected, text)
        }
        return PlaceholderMask.samePlaceholders(entry.source, text) ||
            PluralKey.groupBase(entry.key) != null && PlaceholderMask.samePlaceholders(entry.translation, text)
    }
}

/** The outcome for one [ProofreadRequest]. */
sealed interface ProofreadOutcome {

    /** [engine] read every entry and found [remarks]; [ignored] of its remarks were about nothing it was sent. */
    data class Read(val remarks: List<ProofreadRemark>, val engine: TranslatedBy, val ignored: Int = 0) : ProofreadOutcome

    /** Nothing is known of the entries, for a [reason] readable by the user: never to be shown as "no problem found". */
    data class Failed(val reason: String) : ProofreadOutcome
}

/**
 * Proofreads existing translations. Blocking, network included: never called on the EDT. [Cancellation]
 * ends a request while it waits.
 */
interface Proofreader {

    /** The engines the texts may be sent to, in the order they are tried. */
    val engines: List<TranslatedBy>

    fun proofread(request: ProofreadRequest, cancellation: Cancellation? = null): ProofreadOutcome

    companion object {
        /** At most this many entries per request: a longer answer is more easily cut, and costs more once it is. */
        const val MAX_ENTRIES = 10

        /** At most this many characters of texts per request; a longer entry goes alone. */
        const val MAX_CHARACTERS = 8_000

        /** [entries] cut into requests, in order. */
        fun batches(entries: List<ProofreadEntry>): List<List<ProofreadEntry>> {
            val batches = mutableListOf<List<ProofreadEntry>>()
            var batch = mutableListOf<ProofreadEntry>()
            var characters = 0
            for (entry in entries) {
                if (batch.isNotEmpty() && (batch.size >= MAX_ENTRIES || characters + entry.characters > MAX_CHARACTERS)) {
                    batches.add(batch)
                    batch = mutableListOf()
                    characters = 0
                }
                batch.add(entry)
                characters += entry.characters
            }
            if (batch.isNotEmpty()) batches.add(batch)
            return batches
        }
    }
}

/** [proofreaders] tried in order until one reads the entries; the reason kept when none does is the last one. */
class FallbackProofreader(private val proofreaders: List<Proofreader>) : Proofreader {

    override val engines: List<TranslatedBy> get() = proofreaders.flatMap { it.engines }

    override fun proofread(request: ProofreadRequest, cancellation: Cancellation?): ProofreadOutcome {
        var outcome: ProofreadOutcome = ProofreadOutcome.Failed("")
        for (proofreader in proofreaders) {
            cancellation?.check()
            outcome = proofreader.proofread(request, cancellation)
            if (outcome is ProofreadOutcome.Read) return outcome
        }
        return outcome
    }
}
