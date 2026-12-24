package com.ibrahimdans.i18n.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/** `--since`: what a pull request changes, and the locales it leaves behind. */
class TranslationsSinceTest {

    @TempDir
    lateinit var folder: Path

    private val before get() = Files.createDirectories(folder.resolve("before"))
    private val after get() = Files.createDirectories(folder.resolve("after"))

    private fun write(project: Path, path: String, text: String) {
        val file = project.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    /** Exit code, then what is printed. */
    private fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val exit = I18nCheck.run(args.toList(), PrintStream(out, true, Charsets.UTF_8), PrintStream(out, true, Charsets.UTF_8))
        return exit to out.toString(Charsets.UTF_8)
    }

    private fun since(vararg more: String) = run("$after", "--since", "$before", *more)

    @Test
    fun `keys added or changed and not followed are left behind, the followed and removed ones are not`() {
        write(before, "locales/en/common.json", """{"save": "Save", "exit": "Exit", "old": "Old", "same": "Same"}""")
        write(before, "locales/fr/common.json", """{"save": "Sauver", "exit": "Sortir", "old": "Vieux"}""")
        write(after, "locales/en/common.json", """{"save": "Save all", "exit": "Quit", "new": "New", "same": "Same"}""")
        write(after, "locales/fr/common.json", """{"save": "Sauver", "exit": "Quitter", "old": "Vieux"}""")

        val (exit, report) = since()

        assertEquals(I18nCheck.PROBLEMS, exit)
        val behind = report.substringAfter("###")
        assertTrue("| `common:save` | fr |" in behind && "| `common:new` | fr |" in behind, report)
        assertFalse("exit" in behind || "old" in behind || "same" in report, report)
        assertEquals(I18nCheck.OK, since("--max-problems", "2").first)
    }

    @Test
    fun `the report is in English or French, whatever other languages the IDE has`() {
        assertEquals(Locale.FRANCE, reportLocale(Locale.FRANCE))
        for (tag in listOf("en-US", "zh-CN", "ja-JP", "ko-KR", "de-DE", "es-ES", "pt-BR")) {
            assertEquals(Locale.ENGLISH, reportLocale(Locale.forLanguageTag(tag)), tag)
        }
    }

    @Test
    fun `nothing changed, nothing to report`() {
        for (project in listOf(before, after)) write(project, "locales/en/common.json", """{"save": "Save"}""")
        val (exit, report) = since()
        assertEquals(I18nCheck.OK, exit)
        assertFalse("|" in report, report)
    }

    @Test
    fun `a project that had no translation yet has every key added`() {
        write(after, "locales/en/common.json", """{"save": "Save"}""")
        write(after, "locales/fr/common.json", "{}")
        val (exit, report) = since()
        assertEquals(I18nCheck.PROBLEMS, exit)
        assertTrue("| `common:save` | fr |" in report, report)
    }

    @Test
    fun `a regional locale inheriting the key is not left behind`() {
        write(before, "locales/en/common.json", """{"save": "Save"}""")
        write(after, "locales/en/common.json", """{"save": "Save all"}""")
        for (project in listOf(before, after)) write(project, "locales/en-GB/common.json", """{"colour": "Colour"}""")
        assertEquals(I18nCheck.OK, since().first)
    }

    @Test
    fun `it goes with no other report, and needs its directory`() {
        assertEquals(I18nCheck.CANNOT_CHECK, since("--code").first)
        assertEquals(I18nCheck.CANNOT_CHECK, since("--format", "json").first)
        assertEquals(I18nCheck.CANNOT_CHECK, run("$after", "--since", "${folder.resolve("gone")}").first)
    }
}
