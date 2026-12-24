package com.ibrahimdans.i18n.plugin.review

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReviewCodecTest {

    private val canonical = """
        {
          "version": 1,
          "reviews": {
            "common:cart.title": {
              "status": "approved",
              "hash": "sha256:3f2a9c0e1b7d4a55",
              "by": "Alice Martin <alice@example.com>",
              "at": "2026-10-11T14:02:11Z",
              "origin": "machine:DeepL",
              "thread": [
                {
                  "id": "r1",
                  "kind": "request_change",
                  "by": "Alice Martin <alice@example.com>",
                  "at": "2026-10-11T09:12:00Z",
                  "text": "« Panier » plutôt que « Chariot »"
                },
                {
                  "id": "r2",
                  "kind": "approve",
                  "by": "Alice Martin <alice@example.com>",
                  "at": "2026-10-11T14:02:11Z",
                  "text": ""
                }
              ]
            },
            "translation:menu.home": {
              "status": "to_review",
              "hash": "sha256:9b1e0d77c2aa4e10",
              "by": "Bob <bob@example.com>",
              "at": "2026-10-11T15:30:00Z",
              "origin": "machine:Ollama (local)",
              "thread": []
            }
          }
        }

    """.trimIndent()

    @Test
    fun `a file written by the codec reads and writes back unchanged`() {
        assertEquals(canonical, ReviewCodec.write(ReviewCodec.read(canonical)))
    }

    @Test
    fun `the file reads into the model`() {
        val reviews = ReviewCodec.read(canonical)

        assertEquals(setOf(ReviewKey("common", "cart.title"), ReviewKey("translation", "menu.home")), reviews.keys)
        val cart = reviews.getValue(ReviewKey("common", "cart.title"))
        assertEquals(ReviewState.APPROVED, cart.state)
        assertEquals("machine:DeepL", cart.origin)
        assertEquals(listOf(ReviewEventKind.REQUEST_CHANGE, ReviewEventKind.APPROVE), cart.thread.map { it.kind })
    }

    @Test
    fun `keys are written sorted, whatever order they were added in`() {
        val review = Review(ReviewState.TO_REVIEW, "sha256:0000000000000000", "Bob", "T")
        val keys = listOf(ReviewKey("translation", "z"), ReviewKey("common", "b"), ReviewKey("common", "a"))

        val forward = ReviewCodec.write(keys.associateWith { review })
        val backward = ReviewCodec.write(keys.reversed().associateWith { review })

        assertEquals(forward, backward)
        val order = listOf("common:a", "common:b", "translation:z").map { forward.indexOf("\"$it\"") }
        assertEquals(order.sorted(), order, forward)
    }

    @Test
    fun `the output ends with a newline and keeps HTML characters as they are`() {
        val text = ReviewCodec.write(mapOf(ReviewKey("ns", "k") to Review(ReviewState.APPROVED, "h", "A <a@b.c>", "T")))
        assertTrue(text.endsWith("}\n"), text)
        assertTrue("\"A <a@b.c>\"" in text, text)
    }

    @Test
    fun `an absent or empty file holds no review`() {
        assertEquals(emptyMap<ReviewKey, Review>(), ReviewCodec.read(null))
        assertEquals(emptyMap<ReviewKey, Review>(), ReviewCodec.read(""))
        assertEquals(emptyMap<ReviewKey, Review>(), ReviewCodec.read("  \n"))
        assertTrue(ReviewCodec.decode("").readable, "an empty file may be written")
    }

    @Test
    fun `an unreadable file holds no review and must not be overwritten`() {
        val conflicted = canonical.replace("    \"translation:menu.home\"", "<<<<<<< HEAD\n    \"translation:menu.home\"")
        listOf("{", "not json", "[1, 2]", "\"text\"", conflicted, """{"version": 2, "reviews": {}}""").forEach {
            val decoded = ReviewCodec.decode(it)
            assertEquals(emptyMap<ReviewKey, Review>(), decoded.reviews, it)
            assertFalse(decoded.readable, it)
        }
    }

    @Test
    fun `a file written before the source reads without one and writes back byte for byte`() {
        val reviews = ReviewCodec.read(canonical)

        reviews.values.forEach { assertNull(it.source) }
        val written = ReviewCodec.write(reviews)
        assertEquals(canonical, written)
        assertFalse("sourceLocale" in written || "sourceHash" in written, "no empty source field may be written")
    }

    private val withSource = """
        {
          "version": 1,
          "reviews": {
            "common:cart.title": {
              "status": "approved",
              "hash": "sha256:3f2a9c0e1b7d4a55",
              "by": "Alice",
              "at": "2026-10-15T14:02:11Z",
              "origin": "manual",
              "thread": [],
              "sourceLocale": "en",
              "sourceHash": "sha256:9b1e0d77c2aa4e10"
            }
          }
        }

    """.trimIndent()

    @Test
    fun `the source is read and written last in the entry, still in version 1`() {
        val review = ReviewCodec.read(withSource).getValue(ReviewKey("common", "cart.title"))

        assertEquals(ReviewSource("en", "sha256:9b1e0d77c2aa4e10"), review.source)
        assertEquals(withSource, ReviewCodec.write(mapOf(ReviewKey("common", "cart.title") to review)))
        assertEquals(1, ReviewCodec.VERSION)
    }

    @Test
    fun `a source missing its locale or its hash is unknown`() {
        val text = """
            {"version": 1, "reviews": {
              "ns:no-locale": {"status": "approved", "hash": "h", "sourceHash": "s"},
              "ns:no-hash": {"status": "approved", "hash": "h", "sourceLocale": "en"}
            }}
        """.trimIndent()

        assertEquals(listOf(null, null), ReviewCodec.read(text).values.map { it.source })
    }

    @Test
    fun `the properties of a later version are written back as they were read`() {
        val later = withSource.replace(
            "      \"sourceHash\": \"sha256:9b1e0d77c2aa4e10\"\n",
            """
            |      "sourceHash": "sha256:9b1e0d77c2aa4e10",
            |      "assignee": "Carol",
            |      "labels": [
            |        "urgent",
            |        1.50
            |      ],
            |      "meta": {
            |        "pinned": true,
            |        "note": null
            |      }
            |
            """.trimMargin()
        )
        val review = ReviewCodec.read(later).getValue(ReviewKey("common", "cart.title"))

        assertEquals(listOf("assignee", "labels", "meta"), review.extra.keys.toList())
        assertEquals(later, ReviewCodec.write(mapOf(ReviewKey("common", "cart.title") to review)))
        // A decision of this version keeps them too.
        val approved = ReviewEdits.decide(mapOf(ReviewKey("common", "cart.title") to review), ReviewKey("common", "cart.title"), ReviewState.APPROVED, "Panier", "Bob", "T")
        assertTrue("\"assignee\": \"Carol\"" in ReviewCodec.write(approved))
    }

    @Test
    fun `the properties of a later version at the root of the file are written back where they were`() {
        val text = """
            |{
            |  "generator": {
            |    "name": "later"
            |  },
            |  "version": 1,
            |  "note": null,
            |  "reviews": {},
            |  "checked": true
            |}
            |
        """.trimMargin()
        val decoded = ReviewCodec.decode(text)

        assertEquals(text, ReviewCodec.write(decoded.reviews, decoded.unread, decoded.root))
    }

    private val laterEvents = canonical.replace(
        "          \"text\": \"« Panier » plutôt que « Chariot »\"\n",
        """
        |          "text": "« Panier » plutôt que « Chariot »",
        |          "suggestion": "Panier",
        |          "resolved": true,
        |          "anchor": {
        |            "start": 0,
        |            "end": 7,
        |            "note": null
        |          }
        |
        """.trimMargin()
    )

    @Test
    fun `the properties of a later version on a thread entry are written back as they were read`() {
        val review = ReviewCodec.read(laterEvents).getValue(ReviewKey("common", "cart.title"))

        // `suggestion` and `resolved` are this version's own now; the others stay as they were read.
        assertEquals("Panier", review.thread.first().suggestion)
        assertTrue(review.thread.first().resolved)
        assertEquals(listOf("anchor"), review.thread.first().extra.keys.toList())
        assertEquals(emptyMap<String, String>(), review.thread.last().extra)
        assertEquals(laterEvents, ReviewCodec.write(ReviewCodec.read(laterEvents)))
        assertEquals(1, ReviewCodec.VERSION)
    }

    @Test
    fun `an entry added to the thread leaves the others' unknown properties untouched`() {
        val key = ReviewKey("common", "cart.title")
        val reviews = ReviewCodec.read(laterEvents)

        val commented = ReviewEdits.comment(reviews, key, "Panier", "Bob", "T3", "OK")
        val thread = commented.getValue(key).thread

        assertEquals(reviews.getValue(key).thread, thread.dropLast(1))
        assertEquals(emptyMap<String, String>(), thread.last().extra)
        val written = ReviewCodec.write(commented)
        assertTrue("\"suggestion\": \"Panier\"" in written, written)
        assertTrue("\"resolved\": true" in written, written)
    }

    @Test
    fun `a suggestion is read and written after the text, still in version 1`() {
        val withSuggestion = canonical.replace(
            "          \"text\": \"« Panier » plutôt que « Chariot »\"\n",
            "          \"text\": \"« Panier » plutôt que « Chariot »\",\n          \"suggestion\": \"Panier\"\n"
        )
        val thread = ReviewCodec.read(withSuggestion).getValue(ReviewKey("common", "cart.title")).thread

        assertEquals(listOf("Panier", null), thread.map { it.suggestion })
        assertEquals(emptyMap<String, String>(), thread.first().extra)
        assertEquals(withSuggestion, ReviewCodec.write(ReviewCodec.read(withSuggestion)))
        assertEquals(1, ReviewCodec.VERSION)
    }

    @Test
    fun `a file written before the suggestion and the replies reads without them and writes none`() {
        val reviews = ReviewCodec.read(canonical)
        val written = ReviewCodec.write(reviews)

        reviews.values.flatMap { it.thread }.forEach {
            assertNull(it.parent)
            assertFalse(it.resolved)
        }
        assertEquals(canonical, written)
        listOf("suggestion", "parent", "resolved").forEach { assertFalse(it in written, "no empty $it may be written") }
    }

    @Test
    fun `a reply and a resolved entry are read and written after the text, still in version 1`() {
        val replied = canonical.replace(
            "          \"text\": \"« Panier » plutôt que « Chariot »\"\n",
            "          \"text\": \"« Panier » plutôt que « Chariot »\",\n          \"resolved\": true\n"
        ).replace(
            "          \"text\": \"\"\n",
            "          \"text\": \"\",\n          \"parent\": \"r1\"\n"
        )
        val thread = ReviewCodec.read(replied).getValue(ReviewKey("common", "cart.title")).thread

        assertEquals(listOf(null, "r1"), thread.map { it.parent })
        assertEquals(listOf(true, false), thread.map { it.resolved })
        assertEquals(replied, ReviewCodec.write(ReviewCodec.read(replied)))
    }

    @Test
    fun `an entry resolved false reads as open and leaves the field out`() {
        val open = canonical.replace(
            "          \"text\": \"\"\n",
            "          \"text\": \"\",\n          \"resolved\": false\n"
        )

        assertFalse(ReviewCodec.read(open).getValue(ReviewKey("common", "cart.title")).thread.last().resolved)
        assertEquals(canonical, ReviewCodec.write(ReviewCodec.read(open)))
    }

    @Test
    fun `an entry missing its status or hash is skipped, the others kept`() {
        val text = """
            {"version": 1, "reviews": {
              "ns:ok": {"status": "approved", "hash": "h"},
              "ns:no-status": {"hash": "h"},
              "ns:bad-status": {"status": "conflict", "hash": "h"},
              "ns:no-hash": {"status": "approved"},
              "no-namespace": {"status": "approved", "hash": "h"}
            }}
        """.trimIndent()

        assertEquals(setOf(ReviewKey("ns", "ok")), ReviewCodec.read(text).keys)
    }

    @Test
    fun `an entry that cannot be read is written back in its place`() {
        val text = """{"version": 1, "reviews": {
            "ns:a": {"status": "Aproved", "hash": "h"},
            "ns:b": {"status": "approved", "hash": "h"},
            "no namespace": {"status": "approved", "hash": "h"},
            "ns:c": {"status": "approved", "hash": "h", "thread": "r1"}
        }}"""
        val decoded = ReviewCodec.decode(text)

        assertEquals(setOf(ReviewKey("ns", "b")), decoded.reviews.keys)
        assertEquals(3, decoded.unreadCount)
        val written = ReviewCodec.write(decoded.reviews, decoded.unread)
        assertTrue("\"status\": \"Aproved\"" in written, written)
        assertTrue("\"thread\": \"r1\"" in written, written)
        assertEquals(decoded, ReviewCodec.decode(written))
        assertEquals(written, ReviewCodec.write(decoded.reviews, decoded.unread))
        assertEquals(
            listOf("no namespace", "ns:a", "ns:b", "ns:c"),
            listOf("no namespace", "ns:a", "ns:b", "ns:c").sortedBy { written.indexOf("\"$it\"") }
        )
    }

    @Test
    fun `a new review replaces the unread entry of its key`() {
        val key = ReviewKey("ns", "a")
        val decoded = ReviewCodec.decode("""{"reviews": {"ns:a": {"status": "Aproved", "hash": "h"}}}""")

        val written = ReviewCodec.write(mapOf(key to Review(ReviewState.APPROVED, "h", "Bob", "T")), decoded.unread)

        assertFalse("Aproved" in written, written)
        assertEquals(emptyMap<String, String>(), ReviewCodec.decode(written).unread)
    }

    @Test
    fun `an entry of a thread that cannot be read keeps its place, new entries coming after`() {
        val key = ReviewKey("ns", "a")
        val text = """{"reviews": {"ns:a": {"status": "approved", "hash": "h", "thread": [
            {"text": "first without id"},
            {"id": "r1", "kind": "approve"},
            "last"
        ]}}}"""
        val decoded = ReviewCodec.decode(text)
        assertEquals(2, decoded.unreadCount)

        val decided = ReviewEdits.decide(decoded.reviews, key, ReviewState.APPROVED, "v", "Bob", "T")
        val written = ReviewCodec.write(ReviewEdits.comment(decided, key, "v", "Bob", "T", "OK"))

        val order = listOf("first without id", "\"r1\"", "\"last\"", "\"r2\"", "\"r3\"")
        assertEquals(order, order.sortedBy { written.indexOf(it) }, written)
        assertTrue(order.all { it in written }, written)
    }

    @Test
    fun `reviews that are no object make the file unreadable`() {
        assertFalse(ReviewCodec.decode("""{"version": 1, "reviews": [{"status": "approved"}]}""").readable)
    }

    @Test
    fun `a kind of a later version is written back as it was read`() {
        val later = canonical.replace("\"kind\": \"approve\"", "\"kind\": \"escalate\"")

        val reviews = ReviewCodec.read(later)

        assertEquals(ReviewEventKind.COMMENT, reviews.getValue(ReviewKey("common", "cart.title")).thread.last().kind)
        assertEquals(later, ReviewCodec.write(reviews))
    }
}
