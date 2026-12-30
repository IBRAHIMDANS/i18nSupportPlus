package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.review.Review
import com.ibrahimdans.i18n.plugin.review.ReviewHash
import com.ibrahimdans.i18n.plugin.review.ReviewKey
import com.ibrahimdans.i18n.plugin.review.ReviewSource
import com.ibrahimdans.i18n.plugin.review.ReviewState
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TranslationStatsPanelTest {

    // ---- parseTranslationKey ----

    @Test
    fun `parseTranslationKey with namespace splits correctly`() {
        val (ns, segments) = parseTranslationKey("common:menu.home")
        assertEquals("common", ns)
        assertEquals(listOf("menu", "home"), segments)
    }

    @Test
    fun `parseTranslationKey without namespace returns null ns`() {
        val (ns, segments) = parseTranslationKey("menu.home")
        assertNull(ns)
        assertEquals(listOf("menu", "home"), segments)
    }

    @Test
    fun `parseTranslationKey with deep path`() {
        val (ns, segments) = parseTranslationKey("auth:forms.login.errors.required")
        assertEquals("auth", ns)
        assertEquals(listOf("forms", "login", "errors", "required"), segments)
    }

    @Test
    fun `parseTranslationKey with flat key (no dot)`() {
        val (ns, segments) = parseTranslationKey("greeting")
        assertNull(ns)
        assertEquals(listOf("greeting"), segments)
    }

    @Test
    fun `parseTranslationKey with namespace and flat key`() {
        val (ns, segments) = parseTranslationKey("common:greeting")
        assertEquals("common", ns)
        assertEquals(listOf("greeting"), segments)
    }

    // ---- selectReferenceLocale ----

    @Test
    fun `selectReferenceLocale takes the project's reference, however complete the others are`() {
        val complete = listOf("de", "en", "fr").map { LocaleStats(it, 10, 10, 0, 100.0) }
        assertEquals("en", selectReferenceLocale(complete, null, Config()))
        assertEquals("fr", selectReferenceLocale(complete, null, Config(foldingPreferredLanguage = "fr")))

        val behind = listOf(LocaleStats("en", 10, 9, 1, 90.0), LocaleStats("fr", 10, 10, 0, 100.0))
        assertEquals("en", selectReferenceLocale(behind, null, Config()))
    }

    @Test
    fun `selectReferenceLocale falls back on the most translated locale when no file is in the reference`() {
        val stats = listOf(LocaleStats("fr", 10, 6, 4, 60.0), LocaleStats("de", 10, 10, 0, 100.0), LocaleStats("es", 10, 3, 7, 30.0))
        assertEquals("de", selectReferenceLocale(stats, null, Config()))
    }

    @Test
    fun `selectReferenceLocale prefers the locale the module declares`() {
        val stats = listOf(LocaleStats("fr-FR", 10, 6, 4, 60.0), LocaleStats("en", 10, 10, 0, 100.0))
        assertEquals("fr-FR", selectReferenceLocale(stats, ModuleConfig(name = "web", referenceLocale = "fr"), Config()))
        assertEquals("en", selectReferenceLocale(stats, ModuleConfig(name = "web", referenceLocale = "ja"), Config()))
    }

    @Test
    fun `selectReferenceLocale takes the reference of the lone configured module`() {
        val stats = listOf(LocaleStats("de", 10, 6, 4, 60.0), LocaleStats("en", 10, 10, 0, 100.0))
        val lone = ModuleConfig(name = "web", rootDirectory = "web", referenceLocale = "de")
        assertEquals("de", selectReferenceLocale(stats, null, Config(modules = listOf(lone))))
    }

    @Test
    fun `selectReferenceLocale ignores module references when several modules are configured`() {
        val stats = listOf(LocaleStats("de", 10, 6, 4, 60.0), LocaleStats("en", 10, 10, 0, 100.0))
        val modules = listOf(
            ModuleConfig(name = "web", rootDirectory = "web", referenceLocale = "de"),
            ModuleConfig(name = "api", rootDirectory = "api", referenceLocale = "de"),
        )
        assertEquals("en", selectReferenceLocale(stats, null, Config(modules = modules)))
    }

    @Test
    fun `selectReferenceLocale returns null for empty list`() {
        assertNull(selectReferenceLocale(emptyList(), null, Config()))
    }

    @Test
    fun `selectReferenceLocale returns single element`() {
        val stats = listOf(LocaleStats("en", 5, 5, 0, 100.0))
        assertEquals("en", selectReferenceLocale(stats, null, Config()))
    }

    @Test
    fun `selectReferenceLocale handles all locales missing all keys`() {
        val stats = listOf(
            LocaleStats("en", 3, 0, 3, 0.0),
            LocaleStats("fr", 3, 0, 3, 0.0)
        )
        // maxByOrNull returns the first when all equal — deterministic
        assertNotNull(selectReferenceLocale(stats, null, Config()))
    }

    // ---- wholePercent, toDoText, summaryOf ----

    @Test
    fun `wholePercent never says 100 while a key is missing`() {
        assertEquals(99, wholePercent(LocaleStats("fr", 1000, 999, 1, 99.9)))
        assertEquals(100, wholePercent(LocaleStats("fr", 3, 3, 0, 100.0)))
    }

    @Test
    fun `toDoText tells missing keys from empty ones`() {
        assertEquals("4 missing", toDoText(4, 0))
        assertEquals("1 empty", toDoText(0, 1))
        assertEquals("3 missing, 1 empty", toDoText(3, 1))
        assertEquals("Complete", toDoText(0, 0))
    }

    private val en = LocaleStats("en", 50, 50, 0, 100.0)
    private val fr = LocaleStats("fr", 50, 46, 4, 92.0)

    private fun total(vararg locales: LocaleStats) = NamespaceStats(null, 50, locales.toList())

    @Test
    fun `the table is copied as Markdown`() {
        assertEquals(
            "| Namespace | en | fr |\n| --- | --- | --- |\n| a\\|b | 100% | 50% |",
            markdownTable(listOf("Namespace", "en", "fr"), listOf(listOf("a|b", "100%", "50%"))),
        )
    }

    @Test
    fun `summaryOf names the only incomplete locale`() {
        assertEquals("fr is 92% translated" to "4 of 50 keys left to translate · reference: en", summaryOf(total(en, fr), "en"))
    }

    @Test
    fun `summaryOf counts the incomplete locales when there are several`() {
        val de = LocaleStats("de", 50, 40, 8, 80.0, empty = 2)
        assertEquals("2 of 3 locales are incomplete" to "14 values left to translate · reference: en", summaryOf(total(de, en, fr), "en"))
    }

    @Test
    fun `summaryOf says when nothing is left`() {
        assertEquals("All 2 locales are fully translated" to "50 keys", summaryOf(total(en, en.copy(locale = "fr")), null))
    }

    // ---- reviewCounts ----

    private fun review(state: ReviewState, value: String, source: String? = null) =
        Review(state, ReviewHash.of(value), "Alice", "2026-10-11T14:02:11Z").let { r ->
            if (source == null) r else r.copy(source = ReviewSource.of("en", source))
        }

    /** Two namespaces, so the report has a total row above them; English is the reference. */
    private val report = TranslationCoverage.report(
        mapOf(
            "menu.home" to mapOf("en" to "Home page", "fr" to "Accueil", "de" to "Start"),
            "menu.about" to mapOf("en" to "About", "fr" to "À propos", "de" to "Über"),
            "common:cart.title" to mapOf("en" to "Cart", "fr" to "Panier", "de" to "Warenkorb"),
        )
    )

    /**
     * fr: `menu.home` to review, `menu.about` approved on its value, `common:cart.title` approved on
     * an older value. de: `menu.home` approved on an older source, `menu.about` approved as it reads.
     */
    private val reviews = TableReviews(
        mapOf(
            "fr" to mapOf(
                ReviewKey("translation", "menu.home") to review(ReviewState.TO_REVIEW, "Accueil"),
                ReviewKey("translation", "menu.about") to review(ReviewState.APPROVED, "À propos"),
                ReviewKey("common", "cart.title") to review(ReviewState.APPROVED, "Chariot"),
            ),
            "de" to mapOf(
                ReviewKey("translation", "menu.home") to review(ReviewState.APPROVED, "Start", source = "Home"),
                ReviewKey("translation", "menu.about") to review(ReviewState.APPROVED, "Über", source = "About"),
            ),
        ),
        "translation",
        referenceLocale = "en",
    )

    @Test
    fun `reviewCounts counts per locale the keys to review, approved then changed, and stale`() {
        val total = reviewCounts(report, reviews).getValue(null)

        assertEquals(ReviewCount(toReview = 2, sourceChanged = 0), total["fr"], "menu.home to review, cart.title changed since approval")
        assertEquals(ReviewCount(toReview = 1, sourceChanged = 1), total["de"], "menu.home decided on an older source")
        assertEquals(ReviewCount(toReview = 0, sourceChanged = 0), total["en"], "nothing reviewed in the reference")
    }

    @Test
    fun `reviewCounts counts each namespace row on its own keys`() {
        val counts = reviewCounts(report, reviews)

        assertEquals(setOf(null, NamespaceFilter.Default, NamespaceFilter.Named("common")), counts.keys)
        assertEquals(ReviewCount(1, 0), counts.getValue(NamespaceFilter.Default)["fr"])
        assertEquals(ReviewCount(1, 0), counts.getValue(NamespaceFilter.Named("common"))["fr"])
        assertEquals(ReviewCount(1, 1), counts.getValue(NamespaceFilter.Default)["de"])
        assertEquals(ReviewCount(0, 0), counts.getValue(NamespaceFilter.Named("common"))["de"])
    }

    @Test
    fun `reviewCounts agrees with the table's To review and Source changed filters`() {
        val viewModel = TableViewModel()
        val rows = report.translations.map { (key, values) -> TranslationRow(key, values) }
        val total = reviewCounts(report, reviews).getValue(null)

        report.locales.forEach { locale ->
            assertEquals(viewModel.filterByStatus(StatusFilter.TO_REVIEW, rows, listOf(locale), reviews).size, total.getValue(locale).toReview, locale)
            assertEquals(viewModel.filterByStatus(StatusFilter.SOURCE_CHANGED, rows, listOf(locale), reviews).size, total.getValue(locale).sourceChanged, locale)
        }
    }

    @Test
    fun `reviewCounts is empty without reviews`() {
        assertTrue(reviewCounts(report, TableReviews.OFF).isEmpty())
    }

    // ---- missingKeysPopupWidth ----

    @Test
    fun `popup is widened to a title longer than its lines`() {
        assertEquals(448, missingKeysPopupWidth(contentWidth = 300, titleWidth = 400, padding = 24, titlePadding = 48, min = 320, max = 720))
    }

    @Test
    fun `popup keeps the width of lines wider than its title`() {
        assertEquals(524, missingKeysPopupWidth(contentWidth = 500, titleWidth = 200, padding = 24, titlePadding = 48, min = 320, max = 720))
    }

    @Test
    fun `popup width stays within its bounds`() {
        assertEquals(720, missingKeysPopupWidth(contentWidth = 300, titleWidth = 900, padding = 24, titlePadding = 48, min = 320, max = 720))
        assertEquals(320, missingKeysPopupWidth(contentWidth = 100, titleWidth = 100, padding = 24, titlePadding = 48, min = 320, max = 720))
    }
}
