package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.history.GitHistoryReader
import com.ibrahimdans.i18n.plugin.history.GitStaleTranslations
import com.ibrahimdans.i18n.plugin.history.KeyFreshness
import com.ibrahimdans.i18n.plugin.history.commitBeforeArguments
import com.ibrahimdans.i18n.plugin.history.contentBefore
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

/**
 * A value the project changed after the export, told by a real temporary repository read with the `git` of the
 * machine and the arguments the IDE runs: the export carries the text the platform held, which would undo it.
 */
class BundleConflictsTest : PlatformBaseTest() {

    @TempDir
    lateinit var dir: Path

    private val repo: Path get() = dir.resolve("repo")
    private val export: Path get() = dir.resolve("export")

    private fun git(at: Long?, vararg args: String): String {
        val builder = ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", *args)
            .directory(repo.toFile()).redirectErrorStream(true)
        at?.let { builder.environment() += mapOf("GIT_AUTHOR_DATE" to "@$it +0000", "GIT_COMMITTER_DATE" to "@$it +0000") }
        val process = builder.start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        return out.trim()
    }

    private fun write(root: Path, name: String, text: String) {
        Files.createDirectories(root.resolve(name).parent)
        Files.writeString(root.resolve(name), text)
    }

    private fun commit(at: Long, name: String, text: String) {
        write(repo, name, text)
        git(at, "add", "-A")
        git(at, "commit", "-q", "-m", "at $at")
    }

    /** The real git, as [com.ibrahimdans.i18n.plugin.history.git.GitCommandHistoryReader] runs it. */
    private inner class ProcessReader : GitHistoryReader {
        override fun rootOf(file: Path): Path = repo
        override fun head(root: Path): String? = null
        override fun isShallow(root: Path) = false
        override fun commits(root: Path, paths: List<String>, limit: Int) = emptyList<String>()
        override fun previousPaths(root: Path, path: String, limit: Int) = emptyList<String>()
        override fun commitBefore(root: Path, path: String, epochMillis: Long): String? =
            git(null, *commitBeforeArguments(path, epochMillis).toTypedArray()).takeIf { it.length == 40 }
        override fun contentAt(root: Path, commit: String, path: String): String? =
            git(null, "show", "$commit:$path").takeIf { !it.startsWith("fatal:") }
    }

    @Test
    fun aValueChangedInTheProjectAfterTheExportIsAConflict() {
        assumeTrue(runCatching { ProcessBuilder("git", "--version").start().waitFor() == 0 }.getOrDefault(false))
        Files.createDirectories(repo)
        git(null, "init", "-q")
        val start = 1_700_000_000L
        // Committed before the export: `title` then held "Paramètres". After it: "Mes réglages".
        commit(start, "locales/fr/common.json", """{"save": "Enregistrer", "title": "Paramètres"}""")
        commit(start + 2_000, "locales/fr/common.json", """{"save": "Enregistrer", "title": "Mes réglages"}""")
        addFileToProject("locales/en/common.json", """{"save": "Save", "title": "Settings"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer", "title": "Mes réglages"}""")
        write(export, "fr/common.json", """{"save": "Enregistrer tout", "title": "Réglages"}""")
        Files.setLastModifiedTime(export.resolve("fr/common.json"), FileTime.fromMillis((start + 1_000) * 1_000))

        val reader = ProcessReader()
        val root = myFixture.tempDirFixture.getFile("")!!.path
        val service = object : GitStaleTranslations {
            override fun cachedFreshness(translation: VirtualFile, reference: VirtualFile): Map<List<String>, KeyFreshness>? = null
            override fun freshness(translation: VirtualFile, reference: VirtualFile) = emptyMap<List<String>, KeyFreshness>()
            override fun contentBefore(file: VirtualFile, epochMillis: Long) =
                reader.contentBefore(repo.resolve(file.path.removePrefix(root).trimStart('/')), epochMillis)
        }
        project.replaceService(GitStaleTranslations::class.java, service, testRootDisposable)

        val found = ApplicationManager.getApplication().executeOnPooledThread<_> {
            CheckTranslationBundleAction.check(project, null, export)
        }
        PlatformTestUtil.waitWithEventsDispatching("the check never ended", { found.isDone }, 60)

        val checked = found.get()!!
        Assertions.assertEquals(setOf("common:save", "common:title"), checked.importable.updates.map { it.key }.toSet())
        Assertions.assertEquals(
            mapOf(("common:title" to "fr") to PluginBundle.message("action.bundle.import.conflict")),
            checked.conflicts,
            "`save` holds what it held before the export: only `title` changed since",
        )
    }
}
