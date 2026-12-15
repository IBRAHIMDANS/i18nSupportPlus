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
    fun `a format other than JSON or YAML has no answer`() {
        write("locales/en.properties", "save=Save")
        write("locales/fr.properties", "save=Enregistrer")
        commit("props")

        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationHistoryLoader(ProcessReader()).freshness(repo, "locales/en.properties", "locales/fr.properties"))
    }

    @Test
    fun `without a HEAD the cached answer is empty, so no read is asked for again and again`() {
        val noHead = object : GitHistoryReader by ProcessReader() {
            override fun head(root: Path): String? = null
        }

        assertEquals(emptyMap<List<String>, KeyFreshness>(), TranslationHistoryLoader(noHead).cached(repo, "locales/en.json", "locales/fr.json"))
    }
}
