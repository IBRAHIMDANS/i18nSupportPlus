package com.ibrahimdans.i18n.plugin.review

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Reads and writes a review file, `.i18n-reviews/<locale>.json`:
 *
 * ```json
 * {
 *   "version": 1,
 *   "reviews": {
 *     "common:cart.title": {
 *       "status": "approved",
 *       "hash": "sha256:3f2a9c0e1b7d4a55",
 *       "by": "Alice Martin <alice@example.com>",
 *       "at": "2026-10-11T14:02:11Z",
 *       "origin": "machine:DeepL",
 *       "thread": [
 *         { "id": "r1", "kind": "approve", "by": "…", "at": "…", "text": "" }
 *       ],
 *       "sourceLocale": "en",
 *       "sourceHash": "sha256:9b1e0d77c2aa4e10"
 *     }
 *   }
 * }
 * ```
 *
 * The output is deterministic so that the file merges well in Git: keys sorted, fields in a fixed
 * order, two-space indentation, one property per line, a final `\n`. Two reviews of distant keys never
 * touch the same lines. HTML characters are written as they are (`Alice <alice@…>`, `« Panier »`).
 *
 * `sourceLocale` and `sourceHash` ([Review.source]) are optional, and left out when unknown: a file
 * written before them reads and writes back unchanged, still in [VERSION] 1 — a version that does
 * not know them reads the file all the same. So are `suggestion`, `parent`, `resolved` and `proofread` on a
 * thread entry ([ReviewEvent]); `resolved` is only written when true, its absence meaning false.
 * The properties of an entry this version does not know
 * are written back after the others, as they were read ([Review.extra]); so are those of an entry of
 * its thread ([ReviewEvent.extra]), and those of the file itself, each where it was ([Decoded.root]).
 *
 * What cannot be read — a hand edit gone wrong — is kept as raw JSON and written back where it was:
 * an entry under its key ([Decoded.unread]), an entry of a thread at its place ([Review.unreadThread]).
 */
object ReviewCodec {

    /** The format this version writes; a file of a later one is left alone. */
    const val VERSION = 1

    /**
     * A file as read: its reviews, and whether it could be read at all. An unreadable file — a merge
     * conflict left in it, a format of a later version — reads as no review, and must never be
     * overwritten: [ReviewStore] refuses to write over it rather than lose every review it holds.
     *
     * [unread] holds, by stored key, the raw JSON of the entries that could not be read. [root] holds the
     * properties of the file as raw JSON by name, in its order, when it has one this version does not know.
     */
    data class Decoded(
        val reviews: Map<ReviewKey, Review>, val readable: Boolean, val unread: Map<String, String> = emptyMap(),
        val root: Map<String, String> = emptyMap(),
    ) {

        /** How many entries, of the file or of a thread, could not be read. */
        val unreadCount: Int get() = unread.size + reviews.values.sumOf { it.unreadThread.size }
    }

    // Nulls kept: an unknown property set to null is written back as it was read.
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    /** The reviews [text] holds; none, and no exception, when it is absent, blank or unreadable. */
    fun read(text: String?): Map<ReviewKey, Review> = decode(text).reviews

    fun decode(text: String?): Decoded {
        if (text.isNullOrBlank()) return Decoded(emptyMap(), readable = true)
        return try {
            val root = JsonParser.parseString(text).asJsonObject
            val version = root.get(VERSION_PROPERTY)?.takeIf { it.isJsonPrimitive }?.asInt ?: VERSION
            if (version > VERSION) return Decoded(emptyMap(), readable = false)
            val properties = if (root.keySet().all { it == VERSION_PROPERTY || it == REVIEWS_PROPERTY }) emptyMap()
            else root.entrySet().associate { (name, value) -> name to value.toString() }
            val listed = root.get(REVIEWS_PROPERTY)?.takeUnless { it.isJsonNull }
                ?: return Decoded(emptyMap(), readable = true, root = properties)
            // Anything but an object throws: the file is unreadable, rather than overwritten.
            val reviews = listed.asJsonObject
            val read = mutableMapOf<ReviewKey, Review>()
            val unread = mutableMapOf<String, String>()
            reviews.entrySet().forEach { (stored, value) ->
                val key = ReviewKey.parse(stored)
                val review = key?.let { readReview(value) }
                if (key != null && review != null) read[key] = review else unread[stored] = value.toString()
            }
            Decoded(read, readable = true, unread, properties)
        } catch (_: RuntimeException) {
            // JsonSyntaxException, IllegalStateException (not an object), NumberFormatException…
            Decoded(emptyMap(), readable = false)
        }
    }

    /**
     * [reviews] as a review file, ready to be written as is, with the [unread] entries of the file
     * read; a review of the same key replaces its unread entry. [root] is the [Decoded.root] of that file.
     */
    fun write(reviews: Map<ReviewKey, Review>, unread: Map<String, String> = emptyMap(), root: Map<String, String> = emptyMap()): String {
        val all = unread.mapValues { JsonParser.parseString(it.value) } +
            reviews.entries.associate { (key, review) -> key.stored to writeReview(review) }
        val entries = JsonObject()
        // The order of ReviewKey.ORDER, unread entries included.
        all.toSortedMap().forEach { (stored, entry) -> entries.add(stored, entry) }
        val file = JsonObject()
        // The file's own order, so that a property of a later version stays where it was.
        root.forEach { (name, raw) -> file.add(name, JsonParser.parseString(raw)) }
        file.addProperty(VERSION_PROPERTY, VERSION)
        file.add(REVIEWS_PROPERTY, entries)
        return gson.toJson(file) + "\n"
    }

    /** An entry of the file, or null when it lacks what a review must hold (a hand edit gone wrong). */
    private fun readReview(element: JsonElement): Review? {
        if (!element.isJsonObject) return null
        val json = element.asJsonObject
        val state = ReviewState.of(json.string("status")) ?: return null
        val hash = json.string("hash") ?: return null
        val stored = json.get("thread")?.takeUnless { it.isJsonNull }
        // A thread that is no list would be lost on the next write: the whole entry is kept as it is.
        if (stored != null && !stored.isJsonArray) return null
        val thread = mutableListOf<ReviewEvent>()
        val unreadThread = mutableListOf<UnreadEvent>()
        stored?.asJsonArray?.forEach { item ->
            val event = readEvent(item)
            if (event != null) thread += event else unreadThread += UnreadEvent(thread.size, item.toString())
        }
        val sourceLocale = json.string(SOURCE_LOCALE)
        val sourceHash = json.string(SOURCE_HASH)
        val source = if (sourceLocale != null && sourceHash != null) ReviewSource(sourceLocale, sourceHash) else null
        val extra = json.entrySet().filter { it.key !in KNOWN }.associate { (name, value) -> name to value.toString() }
        return Review(
            state, hash, json.string("by").orEmpty(), json.string("at").orEmpty(),
            json.string("origin") ?: Review.ORIGIN_MANUAL, thread, source, extra, unreadThread
        )
    }

    private fun readEvent(element: JsonElement): ReviewEvent? {
        if (!element.isJsonObject) return null
        val json = element.asJsonObject
        return ReviewEvent(
            json.string("id") ?: return null, ReviewEventKind.of(json.string(KIND)),
            json.string("by").orEmpty(), json.string("at").orEmpty(), json.string("text").orEmpty(),
            json.string(SUGGESTION), json.string(PARENT),
            json.get(RESOLVED)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false,
            // A kind of a later version reads as a comment, and is kept to be written back.
            json.entrySet().filter { (name, value) -> name !in KNOWN_EVENT || name == KIND && isUnknownKind(value) }
                .associate { (name, value) -> name to value.toString() },
            json.string(PROOFREAD)
        )
    }

    private fun writeReview(review: Review): JsonObject = JsonObject().apply {
        addProperty("status", review.state.id)
        addProperty("hash", review.hash)
        addProperty("by", review.by)
        addProperty("at", review.at)
        addProperty("origin", review.origin)
        add("thread", writeThread(review))
        // Never written when unknown: a review read from an older file is written back as it was.
        review.source?.let {
            addProperty(SOURCE_LOCALE, it.locale)
            addProperty(SOURCE_HASH, it.hash)
        }
        review.extra.forEach { (name, raw) -> if (name !in KNOWN) add(name, JsonParser.parseString(raw)) }
    }

    private fun writeThread(review: Review): JsonArray = JsonArray().apply {
        val unread = review.unreadThread.groupBy { it.after }
        fun addUnread(entries: List<UnreadEvent>) = entries.forEach { add(JsonParser.parseString(it.raw)) }
        review.thread.forEachIndexed { index, event ->
            addUnread(unread[index].orEmpty())
            add(writeEvent(event))
        }
        addUnread(review.unreadThread.filter { it.after >= review.thread.size })
    }

    private fun writeEvent(event: ReviewEvent): JsonObject = JsonObject().apply {
        addProperty("id", event.id)
        addProperty(KIND, event.kind.id)
        addProperty("by", event.by)
        addProperty("at", event.at)
        addProperty("text", event.text)
        // Never written when absent: an entry read from an older file is written back as it was.
        event.suggestion?.let { addProperty(SUGGESTION, it) }
        event.parent?.let { addProperty(PARENT, it) }
        if (event.resolved) addProperty(RESOLVED, true)
        event.proofread?.let { addProperty(PROOFREAD, it) }
        // A kept kind takes the place of the one just written.
        event.extra.forEach { (name, raw) -> if (name !in KNOWN_EVENT || name == KIND) add(name, JsonParser.parseString(raw)) }
    }

    private fun isUnknownKind(value: JsonElement): Boolean =
        ReviewEventKind.entries.none { value.isJsonPrimitive && it.id == value.asString }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString

    private const val VERSION_PROPERTY = "version"
    private const val REVIEWS_PROPERTY = "reviews"
    private const val KIND = "kind"
    private const val SOURCE_LOCALE = "sourceLocale"
    private const val SOURCE_HASH = "sourceHash"
    private const val SUGGESTION = "suggestion"
    private const val PARENT = "parent"
    private const val RESOLVED = "resolved"
    private const val PROOFREAD = "proofread"

    /** The properties of an entry this version reads; any other one is kept in [Review.extra]. */
    private val KNOWN = setOf("status", "hash", "by", "at", "origin", "thread", SOURCE_LOCALE, SOURCE_HASH)

    /** The properties of a thread entry this version reads; any other one is kept in [ReviewEvent.extra]. */
    private val KNOWN_EVENT = setOf("id", KIND, "by", "at", "text", SUGGESTION, PARENT, RESOLVED, PROOFREAD)
}
