package com.ibrahimdans.i18n.plugin.history

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Each format from the project's files to the table's row: the translation finds its reference file, and
 * the key and value read from git are those the table shows. The history is a fake of two commits, the
 * source reading `Save` in the first and what the file holds now in the second.
 */
class GitStaleFormatsTest : PlatformBaseTest() {

    private inner class TwoCommits : GitHistoryReader {
        override fun rootOf(file: Path): Path = Path.of("/")
        override fun head(root: Path) = "new"
        override fun isShallow(root: Path) = false
        override fun commits(root: Path, paths: List<String>, limit: Int) = listOf("new", "old")
        override fun previousPaths(root: Path, path: String, limit: Int) = emptyList<String>()
        override fun contentAt(root: Path, commit: String, path: String): String {
            val text = String(myFixture.findFileInTempDir(path).contentsToByteArray())
            return if (commit == "old") text.replace("Save and close", "Save") else text
        }
    }

    private fun assertStale(key: String) {
        val loader = TranslationHistoryLoader(TwoCommits())
        fun relative(file: VirtualFile) = file.path.removePrefix(myFixture.tempDirFixture.getFile("")!!.path).trimStart('/')
        val service = object : GitStaleTranslations {
            override fun cachedFreshness(translation: VirtualFile, reference: VirtualFile) = freshness(translation, reference)
            override fun freshness(translation: VirtualFile, reference: VirtualFile) =
                loader.freshness(Path.of("/"), relative(reference), relative(translation))
        }
        project.replaceService(GitStaleTranslations::class.java, service, testRootDisposable)

        val stale = GitStaleKeys.staleByLocale(project, TranslationDataLoader.findSources(project))

        Assertions.assertEquals(setOf("fr"), stale.keys)
        val (row, state) = stale.getValue("fr").entries.single()
        Assertions.assertEquals(key, row)
        Assertions.assertEquals("Save" to "Save and close", state.oldSource to state.newSource)
        Assertions.assertEquals(state.value, TranslationDataLoader.loadAllTranslations(project)[row]?.get("fr"), "the value the table shows")
    }

    private fun xliff(unit: String) =
        """<?xml version="1.0"?><xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2"><file source-language="en" datatype="plaintext" original="x"><body>$unit</body></file></xliff>"""

    @Test
    fun arb() {
        addFileToProject("lib/l10n/app_en.arb", """{"@@locale": "en", "save": "Save and close", "@save": {"description": "Button"}}""")
        addFileToProject("lib/l10n/app_fr.arb", """{"save": "Enregistrer"}""")

        assertStale("save")
    }

    @Test
    fun properties() {
        addFileToProject("src/main/resources/messages.properties", "form.save=Save and close\n")
        addFileToProject("src/main/resources/messages_fr.properties", "form.save=Enregistr\\u00e9\n")

        assertStale("form.save")
    }

    @Test
    fun po() {
        addFileToProject("locales/en/common.po", "msgid \"\"\nmsgstr \"\"\n\nmsgid \"save\"\nmsgstr \"Save and close\"\n")
        addFileToProject("locales/fr/common.po", "msgid \"\"\nmsgstr \"\"\n\nmsgid \"save\"\nmsgstr \"Enregistrer\"\n")

        assertStale("common:save")
    }

    @Test
    fun php() {
        addFileToProject("lang/en/form.php", "<?php\nreturn ['actions' => ['save' => 'Save and close']];\n")
        addFileToProject("lang/fr/form.php", "<?php\nreturn ['actions' => ['save' => 'Enregistrer']];\n")

        assertStale("form:actions.save")
    }

    @Test
    fun symfonyXliff() {
        addFileToProject("composer.json", """{"require": {"symfony/translation": "7.1.*"}}""")
        fun unit(text: String) = xliff("""<trans-unit id="1" resname="form.save"><source>form.save</source><target>$text</target></trans-unit>""")
        addFileToProject("translations/admin.en.xlf", unit("Save and close"))
        addFileToProject("translations/admin.fr.xlf", unit("Enregistrer"))

        assertStale("admin:form.save")
    }

    @Test
    fun angularXliff() {
        addFileToProject(
            "angular.json",
            """{"version": 1, "projects": {"shop": {"root": "", "sourceRoot": "src", "i18n": {"sourceLocale": "en", "locales": {"fr": "src/locale/messages.fr.xlf"}}}}}""",
        )
        addFileToProject("src/locale/messages.xlf", xliff("""<trans-unit id="form.save"><source>Save and close</source></trans-unit>"""))
        addFileToProject("src/locale/messages.fr.xlf", xliff("""<trans-unit id="form.save"><source>Save</source><target>Enregistrer</target></trans-unit>"""))

        assertStale("form.save")
    }
}
