package com.ibrahimdans.i18n.plugin.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The loader over a real temporary repository: three commits, read with the `git` of the machine. */
class TranslationHistoryLoaderTest {

    @TempDir
    lateinit var repo: Path

    private val save = listOf("save")

    private fun git(vararg args: String): String {
        val process = ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", *args)
            .directory(repo.toFile()).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        return out.trim()
    }

    private fun write(name: String, text: String) {
        Files.createDirectories(repo.resolve(name).parent)
        Files.writeString(repo.resolve(name), text)
    }

    private fun commit(message: String) {
        git("add", "-A")
        git("commit", "-q", "-m", message)
    }

    /** The real git behind [GitHistoryReader]. */
    private inner class ProcessReader : GitHistoryReader {
        override fun rootOf(file: Path): Path = repo
        override fun head(root: Path): String? = git("rev-parse", "HEAD").takeIf { it.length == 40 }
        override fun isShallow(root: Path): Boolean = git("rev-parse", "--is-shallow-repository") == "true"
        override fun commits(root: Path, paths: List<String>, limit: Int): List<String> =
            git("log", "--format=%H", "-n", "$limit", "--", *paths.toTypedArray()).lines().filter { it.isNotBlank() }
        override fun previousPaths(root: Path, path: String, limit: Int): List<String> =
            RenameLog.previousPaths(path, git("log", "--follow", "--name-status", "--format=", "-n", "$limit", "--", path).lines())
        override fun contentAt(root: Path, commit: String, path: String): String? =
            git("show", "$commit:$path").takeIf { !it.startsWith("fatal:") }
    }

    @BeforeEach
    fun init() {
        assumeTrue(runCatching { ProcessBuilder("git", "--version").start().waitFor() == 0 }.getOrDefault(false))
        git("init", "-q")
        write("locales/en.json", """{"save": "Save", "cancel": "Cancel"}""")
        write("locales/fr.json", """{"save": "Enregistrer", "cancel": "Annuler"}""")
        commit("one")
    }

    private fun freshness(loader: TranslationHistoryLoader) =
        loader.freshness(repo, "locales/en.json", "locales/fr.json")

    @Test
    fun `a source going from null to a text is no change, from the word null it is`() {
        write("locales/en.json", """{"save": null, "cancel": "null"}""")
        commit("two")
        write("locales/fr.json", """{"save": "Enregistrer !", "cancel": "Annuler !"}""")
        commit("three")
        write("locales/en.json", """{"save": "Save", "cancel": "Cancel"}""")
        commit("four")

        val result = freshness(TranslationHistoryLoader(ProcessReader()))

        assertTrue(result[save]?.status != Freshness.STALE, "$result")
        assertEquals(Freshness.STALE, result.getValue(listOf("cancel")).status)
    }

    @Test
    fun `a source changed after the translation is stale, a reformatted file is not`() {
        write("locales/en.json", "{\n  \"cancel\": \"Cancel\",\n  \"save\": \"Save and close\"\n}\n")
        commit("two")
        // Sorting and indenting the translation file changes no value.
        write("locales/fr.json", "{\n  \"cancel\": \"Annuler\",\n  \"save\": \"Enregistrer\"\n}\n")
        commit("three")

        val result = freshness(TranslationHistoryLoader(ProcessReader()))

        val state = result.getValue(save)
        assertEquals(Freshness.STALE, state.status)
        assertEquals("Save", state.oldSource)
        assertEquals("Save and close", state.newSource)
        assertEquals(Freshness.UP_TO_DATE, result.getValue(listOf("cancel")).status)
    }

    @Test
    fun `a byte order mark added to a file hides none of its later versions`() {
        write("locales/en.json", "\uFEFF" + """{"save": "Save and close", "cancel": "Cancel"}""")
        commit("two")
        write("locales/fr.json", "\uFEFF" + """{"save": "Enregistrer et fermer", "cancel": "Annuler"}""")
        commit("three")
        write("locales/en.json", "\uFEFF" + """{"save": "Save and close", "cancel": "Cancel all"}""")
        commit("four")

        val result = freshness(TranslationHistoryLoader(ProcessReader()))

        assertEquals(Freshness.UP_TO_DATE, result.getValue(save).status)
        assertEquals(Freshness.STALE, result.getValue(listOf("cancel")).status)
    }

    @Test
    fun `a translation updated after the source is up to date`() {
        write("locales/en.json", """{"save": "Save and close", "cancel": "Cancel"}""")
        commit("two")
        write("locales/fr.json", """{"save": "Enregistrer et fermer", "cancel": "Annuler"}""")
        commit("three")

        assertEquals(Freshness.UP_TO_DATE, freshness(TranslationHistoryLoader(ProcessReader())).getValue(save).status)
    }

    @Test
    fun `a depth cut makes the history truncated and an unchanged translation unknown`() {
        write("locales/en.json", """{"save": "Save and close", "cancel": "Cancel"}""")
        commit("two")
        write("locales/en.json", """{"save": "Save and close", "cancel": "Cancel", "x": "x"}""")
        commit("three")

        val result = freshness(TranslationHistoryLoader(ProcessReader(), limit = 2))

        assertEquals(Freshness.UNKNOWN, result.getValue(save).status)
    }

    @Test
    fun `the result is kept by HEAD and read again after the next commit`() {
        var reads = 0
        val counting = object : GitHistoryReader by ProcessReader() {
            override fun commits(root: Path, paths: List<String>, limit: Int): List<String> {
                reads++
                return ProcessReader().commits(root, paths, limit)
            }
        }
        val loader = TranslationHistoryLoader(counting)
        assertEquals(null, loader.cached(repo, "locales/en.json", "locales/fr.json"))

        freshness(loader)
        freshness(loader)
        assertEquals(1, reads)
        assertTrue(loader.cached(repo, "locales/en.json", "locales/fr.json") != null)

        write("locales/en.json", """{"save": "Save and close", "cancel": "Cancel"}""")
        commit("two")
        assertEquals(null, loader.cached(repo, "locales/en.json", "locales/fr.json"))
        assertEquals(Freshness.STALE, freshness(loader).getValue(save).status)
        assertEquals(2, reads)
    }

    @Test
    fun `a format without a parser has no answer`() {
        write("locales/en.ts", "export default { save: 'Save' }")
        write("locales/fr.ts", "export default { save: 'Enregistrer' }")
        commit("ts")

        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationHistoryLoader(ProcessReader()).freshness(repo, "locales/en.ts", "locales/fr.ts"))
    }

    @Test
    fun `without a HEAD the cached answer is empty, so no read is asked for again and again`() {
        val noHead = object : GitHistoryReader by ProcessReader() {
            override fun head(root: Path): String? = null
        }

        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationHistoryLoader(noHead).cached(repo, "locales/en.json", "locales/fr.json"))
    }

    /** Commits [reference] then its [changed] text, [translation] staying as it was, and returns the states read. */
    private fun afterSourceChange(reference: Pair<String, String>, translation: Pair<String, String>, changed: String): Map<List<String>, KeyFreshness> {
        write(reference.first, reference.second)
        write(translation.first, translation.second)
        commit("add")
        write(reference.first, changed)
        commit("change the source")
        return TranslationHistoryLoader(ProcessReader()).freshness(repo, reference.first, translation.first)
    }

    private fun assertStale(state: KeyFreshness?) {
        assertEquals(listOf(Freshness.STALE, "Save", "Save and close", "Enregistrer"), state?.let { listOf(it.status, it.oldSource, it.newSource, it.value) })
    }

    @Test
    fun `properties, ARB, PO and PHP files are read`() {
        assertStale(
            afterSourceChange("i18n/messages.properties" to "form.save=Save", "i18n/messages_fr.properties" to "form.save=Enregistrer", "form.save=Save and close")[listOf("form.save")],
        )
        val arb = afterSourceChange(
            "l10n/app_en.arb" to """{"@@locale": "en", "save": "Save", "@save": {"description": "Button"}}""",
            "l10n/app_fr.arb" to """{"@@locale": "fr", "save": "Enregistrer"}""",
            """{"@@locale": "en", "save": "Save and close", "@save": {"description": "A button"}}""",
        )
        assertStale(arb[save])
        assertEquals(setOf(save), arb.keys, "the metadata is no key")
        assertStale(
            afterSourceChange("po/en.po" to "msgid \"save\"\nmsgstr \"Save\"\n", "po/fr.po" to "msgid \"save\"\nmsgstr \"Enregistrer\"\n", "msgid \"save\"\nmsgstr \"Save and close\"\n")[save],
        )
        assertStale(
            afterSourceChange(
                "lang/en/form.php" to "<?php return ['form' => ['save' => 'Save']];",
                "lang/fr/form.php" to "<?php return ['form' => ['save' => 'Enregistrer']];",
                "<?php return ['form' => ['save' => 'Save and close']];",
            )[listOf("form", "save")],
        )
    }

    private fun xliff(unit: String) =
        """<?xml version="1.0"?><xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2"><file source-language="en"><body>$unit</body></file></xliff>"""

    @Test
    fun `an XLIFF file is read as Symfony or Angular keys it`() {
        fun symfony(text: String) = xliff("""<trans-unit id="1" resname="save"><source>save</source><target>$text</target></trans-unit>""")
        assertStale(afterSourceChange("translations/messages.en.xlf" to symfony("Save"), "translations/messages.fr.xlf" to symfony("Enregistrer"), symfony("Save and close"))[save])

        fun source(text: String) = xliff("""<trans-unit id="save"><source>$text</source></trans-unit>""")
        val fr = xliff("""<trans-unit id="save"><source>Save</source><target>Enregistrer</target></trans-unit>""")
        assertStale(afterSourceChange("src/locale/messages.xlf" to source("Save"), "src/locale/messages.fr.xlf" to fr, source("Save and close"))[save])
    }

    /** A fuzzy draft counts as untranslated, so it has no freshness: the tool window warns of the draft itself. */
    @Test
    fun `a fuzzy PO entry is not called stale`() {
        val result = afterSourceChange(
            "po/en.po" to "msgid \"save\"\nmsgstr \"Save\"\n",
            "po/fr.po" to "#, fuzzy\nmsgid \"save\"\nmsgstr \"Enregistrer\"\n",
            "msgid \"save\"\nmsgstr \"Save and close\"\n",
        )

        assertEquals(null, result[save])
    }

    @Test
    fun `a source filled after the translation is no change of the source`() {
        val result = afterSourceChange("po/en.po" to "msgid \"save\"\nmsgstr \"\"\n", "po/fr.po" to "msgid \"save\"\nmsgstr \"Enregistrer\"\n", "msgid \"save\"\nmsgstr \"Save\"\n")

        assertEquals(Freshness.UNKNOWN, result.getValue(save).status)
    }

    @Test
    fun `a source changed before both files moved is still stale`() {
        write("locales/en.json", """{"save": "Save and close", "cancel": "Cancel"}""")
        commit("two")
        git("mv", "locales", "i18n")
        commit("move the folder")
        Files.createDirectories(repo.resolve("app"))
        git("mv", "i18n/fr.json", "app/fr.json")
        commit("move the translation again")

        val result = TranslationHistoryLoader(ProcessReader()).freshness(repo, "i18n/en.json", "app/fr.json")

        assertStale(result[save])
        assertEquals(Freshness.UP_TO_DATE, result.getValue(listOf("cancel")).status)
    }

    @Test
    fun `the earlier names stop at a copy`() {
        val lines = listOf("M\tc.json", "R100\tb.json\tc.json", "R080\ta.json\tb.json", "C090\ten.json\ta.json", "R100\told.json\ten.json")

        assertEquals(listOf("b.json", "a.json"), RenameLog.previousPaths("c.json", lines))
    }
}
