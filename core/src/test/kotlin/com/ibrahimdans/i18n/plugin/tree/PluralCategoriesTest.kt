package com.ibrahimdans.i18n.plugin.tree

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PluralCategoriesTest {

    @Test
    fun `each language needs the categories an integer count reaches`() {
        assertEquals(setOf("one", "other"), PluralCategories.of("en"))
        assertEquals(setOf("one", "few", "many", "other"), PluralCategories.of("ru"))
        assertEquals(setOf("other"), PluralCategories.of("ja"))
        assertEquals(setOf("zero", "one", "two", "few", "many", "other"), PluralCategories.of("ar"))
    }

    @Test
    fun `the table follows the CLDR cardinal rules for every language`() {
        val lines = javaClass.getResourceAsStream("/cldr/plural-cardinals.txt")!!.bufferedReader().readLines()
        val mismatches = lines.filterNot { it.startsWith("#") }.flatMap { line ->
            val (samples, languages) = line.split(" : ")
            val smallest = samples.split(" ").associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
            // A `many` first reached at a million only names very large round numbers. `other` is
            // asked of every language, the Slavic ones too, whose `other` has no integer sample.
            val everyday = smallest.filterValues { it < 1_000_000 }.keys + "other"
            // `vi` got a `one` in CLDR 49, but runtimes still on CLDR 48 pick `other`: asking for it would be false.
            languages.split(" ").filter { it != "vi" }.flatMap { language ->
                listOf(false to everyday, true to smallest.keys + "other")
                    .filter { (large, expected) -> PluralCategories.of(language, large) != expected }
                    .map { (large, expected) -> "$language (large=$large): $expected" }
            }
        }
        assertEquals(emptyList<String>(), mismatches)
    }

    @Test
    fun `languages the fallback got wrong need their own forms`() {
        assertEquals(setOf("one", "few", "other"), PluralCategories.of("lt-LT"))
        assertEquals(setOf("zero", "one", "other"), PluralCategories.of("lv"))
        assertEquals(setOf("one", "two", "few", "many", "other"), PluralCategories.of("ga"))
        assertEquals(setOf("one", "two", "few", "many", "other"), PluralCategories.of("mt"))
    }

    @Test
    fun `a decimal-only category is not asked for`() {
        // Czech `many` is for decimals: `t('key', { count: 5 })` lands on `other`.
        assertEquals(setOf("one", "few", "other"), PluralCategories.of("cs"))
    }

    @Test
    fun `the large-number many is only asked for on demand`() {
        assertEquals(setOf("one", "other"), PluralCategories.of("fr"))
        assertEquals(setOf("one", "many", "other"), PluralCategories.of("fr", largeNumberForms = true))
        // A language without such a form is unchanged by the option.
        assertEquals(setOf("one", "other"), PluralCategories.of("de", largeNumberForms = true))
    }

    @Test
    fun `a region or a script is read as its language`() {
        assertEquals(PluralCategories.of("pt"), PluralCategories.of("pt-BR"))
        assertEquals(PluralCategories.of("zh"), PluralCategories.of("zh_Hant"))
        assertEquals(PluralCategories.of("ru"), PluralCategories.of("RU"))
    }

    @Test
    fun `an unknown language falls back to one and other`() {
        assertEquals(setOf("one", "other"), PluralCategories.of("xx"))
    }

    @Test
    fun `each language needs its CLDR ordinal categories`() {
        assertEquals(setOf("one", "two", "few", "other"), PluralCategories.ordinalOf("en"))
        assertEquals(setOf("one", "other"), PluralCategories.ordinalOf("fr"))
        assertEquals(setOf("many", "other"), PluralCategories.ordinalOf("it"))
        assertEquals(setOf("few", "other"), PluralCategories.ordinalOf("uk"))
        assertEquals(setOf("zero", "one", "two", "few", "many", "other"), PluralCategories.ordinalOf("cy"))
        // Russian, German and Japanese ordinals have a single form.
        assertEquals(setOf("other"), PluralCategories.ordinalOf("ru"))
        assertEquals(setOf("other"), PluralCategories.ordinalOf("de"))
        assertEquals(setOf("other"), PluralCategories.ordinalOf("ja"))
    }

    @Test
    fun `an ordinal locale is read as its language`() {
        assertEquals(PluralCategories.ordinalOf("en"), PluralCategories.ordinalOf("en-GB"))
        assertEquals(PluralCategories.ordinalOf("pt"), PluralCategories.ordinalOf("pt_BR"))
    }

    @Test
    fun `an unknown language has only the other ordinal`() {
        // Most languages have a single ordinal form: asking for `one` would report a correct file.
        assertEquals(setOf("other"), PluralCategories.ordinalOf("xx"))
    }
}
