package com.ibrahimdans.i18n.plugin.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.text.MessageFormat
import java.util.Locale
import java.util.Properties
import java.util.ResourceBundle

/**
 * Guards the plugin's own translation, which nothing else catches.
 *
 * A key missing from the bundle is not a compile error, and the platform renders it at
 * runtime as `!some.key!` inside the interface without logging anything — so an incomplete
 * extraction ships and is only noticed by whoever happens to open that screen. These tests
 * fail the build instead.
 */
class PluginBundleTest {

    private companion object {
        const val BUNDLE = "messages.I18nBundle"

        /** The base files whose translations are checked, the plugin's and the one of `core`. */
        val BASE_FILES = listOf(
            File("src/main/resources/messages/I18nBundle.properties"),
            File("core/src/main/resources/messages/I18nCoreBundle.properties"),
        )

        /** Keys used through the bundle, as they appear in the sources. */
        val KEY_CALL = Regex("""PluginBundle\.(?:message|getMessage)\(\s*"([^"]+)"""")

        /** A MessageFormat argument, as it appears in a bundle value. */
        val PLACEHOLDER = Regex("""\{(\d+)[^}]*}""")

        /** What a value shows as it is: a placeholder of the user's own files (`{key}`, `{{name}}`), or `%s`. */
        val LITERAL_PLACEHOLDER = Regex("""\{\{?[A-Za-z]\w*}?}|%s""")

        /** An HTML tag with its attributes: a link's target is not translated. */
        val TAG = Regex("""</?[A-Za-z][^<>|{}]*>""")

        /** What UTF-8 read as ISO-8859-1 gives. `Ã` alone is Portuguese. */
        val MOJIBAKE = Regex("\uFFFD|[ÃÂ][\u0080-\u00BF]")

        /** An apostrophe a MessageFormat pattern reads as a quote: one that is not doubled. */
        val QUOTE = Regex("""(?<!')'(?!')""")
    }

    /** One language of a bundle: [file], its [values] and those of the [base] file it translates. */
    private class Translation(val file: String, val base: Map<String, String>, val values: Map<String, String>)

    /** Every translation next to a base file: a new language is checked as soon as its file exists. */
    private fun translations(): List<Translation> = BASE_FILES.flatMap { baseFile ->
        val files = baseFile.parentFile
            .listFiles { file -> file.name.startsWith("${baseFile.nameWithoutExtension}_") && file.extension == "properties" }
            .orEmpty()
        assertTrue(files.isNotEmpty(), "expected translations of ${baseFile.absolutePath}")
        val base = valuesOf(baseFile)
        files.sortedBy { it.name }.map { Translation(it.name, base, valuesOf(it)) }
    }

    /** The values the file itself holds: a [ResourceBundle] would also give its parent's. */
    private fun valuesOf(file: File): Map<String, String> {
        val properties = Properties()
        file.reader(Charsets.UTF_8).use { properties.load(it) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    /** Fails on every translated value [problem] says something about, given its base value and itself. */
    private fun assertNoProblem(message: String, problem: (String, String) -> String?) {
        val found = translations().flatMap { translation ->
            translation.values.mapNotNull { (key, value) ->
                translation.base[key]?.let { problem(it, value) }?.let { "${translation.file}, $key: $it" }
            }
        }
        assertEquals(emptyList<String>(), found.sorted(), message)
    }

    private fun bundle(locale: Locale): ResourceBundle =
        ResourceBundle.getBundle(BUNDLE, locale, PluginBundleTest::class.java.classLoader)

    /** The English bundle, loaded with a locale no translation exists for. */
    private fun baseBundle(): ResourceBundle = bundle(Locale.ROOT)

    @Test
    fun `every translated bundle covers exactly the base keys`() {
        for (translation in translations()) {
            assertEquals(
                emptyList<String>(), (translation.base.keys - translation.values.keys).sorted(),
                "keys missing from ${translation.file} — they would silently fall back to English"
            )
            assertEquals(
                emptyList<String>(), (translation.values.keys - translation.base.keys).sorted(),
                "keys in ${translation.file} that no longer exist in the base bundle"
            )
        }
    }

    @Test
    fun `translated values are read as UTF-8`() {
        // .properties historically default to ISO-8859-1; a mis-read file would turn every
        // accent into mojibake, which is exactly what a French translation is full of.
        val french = bundle(Locale.FRENCH).getString("toolwindow.action.refresh")

        assertEquals("Actualiser", french)
        assertTrue(
            bundle(Locale.FRENCH).getString("toolwindow.tree.root") == "Traductions",
            "the French bundle must be selected for a French locale, not the base one"
        )
    }

    /** The tags are those the language packs declare: the Portuguese one is `pt-PT`, so the file has no country. */
    @Test
    fun `each language pack finds its translation`() {
        val refresh = mapOf(
            "zh-CN" to "刷新", "ja" to "更新", "ko" to "새로고침", "fr-FR" to "Actualiser",
            "de-DE" to "Aktualisieren", "es-ES" to "Actualizar", "pt-PT" to "Atualizar", "pt-BR" to "Atualizar",
        )

        assertEquals(refresh, refresh.mapValues { (tag, _) ->
            bundle(Locale.forLanguageTag(tag)).getString("toolwindow.action.refresh")
        })
    }

    @Test
    fun `no value came back mangled`() {
        assertNoProblem("mojibake — the file was not saved as UTF-8") { _, value ->
            value.takeIf(MOJIBAKE::containsMatchIn)
        }
    }

    @Test
    fun `every translated value keeps the placeholders of its base value`() {
        // A translation dropping a {0} loses the path, the name or the count it was meant to
        // carry, and the parity test above cannot see it: the key is there, only its content
        // is wrong. The reader gets a sentence with a hole in it.
        assertNoProblem("placeholders lost or invented") { base, value ->
            difference(placeholders(base), placeholders(value))
        }
    }

    @Test
    fun `every translated value keeps the tags, the entities and the literal placeholders of its base value`() {
        assertNoProblem("tags lost, invented or changed") { base, value -> difference(all(TAG, base), all(TAG, value)) }
        assertNoProblem("{key}, {{name}} or %s lost or invented") { base, value ->
            difference(all(LITERAL_PLACEHOLDER, base).toSet(), all(LITERAL_PLACEHOLDER, value).toSet())
        }
        // An entity, or the mnemonic of a button: a language adding one the base has not underlines a letter at random.
        assertNoProblem("& lost or invented") { base, value -> difference(base.count { it == '&' }, value.count { it == '&' }) }
    }

    /**
     * A value is a MessageFormat pattern only when it takes parameters: there an apostrophe is doubled,
     * or what follows it is shown as written, `{0}` included. In the others a doubled one shows twice.
     */
    @Test
    fun `every translated value quotes its apostrophes as it is read`() {
        assertNoProblem("apostrophes that hide a parameter, or show twice") { base, value ->
            if (placeholders(base).isEmpty()) "'' without a parameter".takeIf { "''" in value }
            else difference(QUOTE.findAll(base).count(), QUOTE.findAll(value).count())
        }
    }

    @Test
    fun `every translated value with parameters can be formatted, whatever the count`() {
        assertNoProblem("not a valid MessageFormat pattern") { base, value ->
            if (placeholders(base).isEmpty()) return@assertNoProblem null
            listOf(0, 1, 2, 1000).firstNotNullOfOrNull { count ->
                val shown = runCatching { MessageFormat(value, Locale.ENGLISH).format(Array<Any>(5) { count }) }
                shown.exceptionOrNull()?.message ?: shown.getOrNull()?.takeIf { PLACEHOLDER.containsMatchIn(it) }
            }
        }
    }

    @Test
    fun `every key the sources ask for exists in the bundle`() {
        val base = baseBundle().keySet()
        val missing = sourceFiles()
            .flatMap { file -> KEY_CALL.findAll(file.readText()).map { file.name to it.groupValues[1] } }
            .filterNot { (_, key) -> key in base }
            .toList()

        assertEquals(
            emptyList<Pair<String, String>>(), missing,
            "these keys are asked for in code but absent from the bundle; they would render as !key!"
        )
    }

    /** The MessageFormat argument indexes used by [value], e.g. `{0}` and `{1}`. */
    private fun placeholders(value: String): Set<String> =
        PLACEHOLDER.findAll(value).map { it.groupValues[1] }.toSet()

    private fun all(pattern: Regex, value: String): List<String> = pattern.findAll(value).map { it.value }.sorted().toList()

    /** What differs between the base's and the translation's, or null when nothing does. */
    private fun difference(expected: Any, actual: Any): String? =
        if (expected == actual) null else "expected $expected, got $actual"

    /**
     * Walks the Kotlin sources from the module root. Tests run with the project directory as
     * working directory, and the walk is anchored on a directory that must exist, so a wrong
     * root fails loudly rather than silently scanning nothing.
     */
    private fun sourceFiles(): Sequence<File> {
        val root = File("src/main/kotlin")
        assertTrue(root.isDirectory, "expected the Kotlin sources at ${root.absolutePath}")
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }
    }
}
