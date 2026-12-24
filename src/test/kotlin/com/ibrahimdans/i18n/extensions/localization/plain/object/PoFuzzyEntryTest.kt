package com.ibrahimdans.i18n.extensions.localization.plain.`object`

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.MachineFill
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.StatusFilter
import com.ibrahimdans.i18n.plugin.ide.toolwindow.FuzzyDrafts
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationStatsAnalyzer
import com.ibrahimdans.i18n.plugin.mcp.TranslationAgentTools
import com.ibrahimdans.i18n.plugin.mcp.readOffEdt
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** A `#, fuzzy` entry in the IDE: its draft is shown, counted as untranslated, and reviewed by writing it. */
class PoFuzzyEntryTest : PlatformBaseTest() {

    private companion object {
        const val CATALOGUE = "src/locales/fr/messages.po"
        const val HEADER = "msgid \"\"\nmsgstr \"\"\n\"Language: fr\\n\"\n"
    }

    private fun withCatalogue(entries: String, block: () -> Unit) {
        val getText = PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.plugins.localization"))
        assumeTrue(getText != null && getText.isEnabled, "the GNU GetText plugin is not loaded in this sandbox")
        myFixture.runWithConfig(Config(gettext = true, defaultNs = "messages")) {
            addFileToProject(CATALOGUE, "$HEADER\n$entries")
            block()
        }
    }

    private fun catalogue(): String = FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(CATALOGUE))!!.text

    @Test
    fun aDraftIsShownCountedAsUntranslatedAndReviewedByWritingIt() = withCatalogue(
        "#, fuzzy, php-format\n#| msgid \"Helo\"\nmsgid \"hello\"\nmsgstr \"Bonjour\"\n\nmsgid \"bye\"\nmsgstr \"Salut\"\n"
    ) {
        val viewModel = TableViewModel()
        val rows = viewModel.loadRows(project)
        val hello = rows.single { it.key == "hello" }

        Assertions.assertEquals("Bonjour", hello.values["fr"])
        Assertions.assertEquals(setOf("fr"), hello.fuzzy)
        Assertions.assertEquals(listOf("hello"), viewModel.filterByStatus(StatusFilter.MISSING, rows, listOf("fr")).map { it.key })
        Assertions.assertEquals(listOf("hello"), TranslationStatsAnalyzer.analyze(project).single().emptyKeys)

        Assertions.assertTrue(viewModel.saveValue(project, "hello", "fr", "Bonjour \"toi\""))

        Assertions.assertTrue(
            "#, php-format\nmsgid \"hello\"\nmsgstr \"Bonjour \\\"toi\\\"\"\n" in catalogue(), catalogue()
        )
        val written = viewModel.loadRows(project).single { it.key == "hello" }
        Assertions.assertEquals("Bonjour \"toi\"", written.values["fr"])
        Assertions.assertTrue(written.fuzzy.isEmpty())
    }

    @Test
    fun anAgentIsOfferedADraftAndWritesOverIt() = withCatalogue(
        "#, fuzzy\nmsgid \"hello\"\nmsgstr \"Bonjour\"\n\nmsgid \"bye\"\nmsgstr \"Salut\"\n"
    ) {
        addFileToProject(
            "src/locales/en/messages.po",
            "msgid \"\"\nmsgstr \"\"\n\"Language: en\\n\"\n\nmsgid \"hello\"\nmsgstr \"Hello\"\n\nmsgid \"bye\"\nmsgstr \"Bye\"\n"
        )
        val tools = TranslationAgentTools(project).apply { reviewRootOf = { null } }

        val item = tools.missing(null, "fr", 100).items.single()
        Assertions.assertEquals("hello", item.key.substringAfter(':'))
        Assertions.assertEquals("Hello", item.source)
        Assertions.assertEquals("Bonjour", item.draft)

        val result = tools.applyWrite(readOffEdt { tools.planWrite(null, "fr", mapOf(item.key to "Coucou"), "agent") })

        Assertions.assertEquals(listOf(item.key), result.written, "${result.rejected}")
        Assertions.assertTrue("msgid \"hello\"\nmsgstr \"Coucou\"" in catalogue(), catalogue())
        Assertions.assertFalse("fuzzy" in catalogue(), catalogue())
    }

    @Test
    fun aFillWritesOverADraftAndLeavesATranslation() = withCatalogue(
        "#, fuzzy\nmsgid \"hello\"\nmsgstr \"Bonjour\"\n\nmsgid \"bye\"\nmsgstr \"Salut\"\n"
    ) {
        MachineFill.write(project, null, "fr", mapOf("hello" to "Coucou", "bye" to "Ciao"))

        Assertions.assertTrue("msgid \"hello\"\nmsgstr \"Coucou\"" in catalogue(), catalogue())
        Assertions.assertTrue("msgstr \"Salut\"" in catalogue(), catalogue())
        Assertions.assertFalse("fuzzy" in catalogue(), catalogue())
    }

    @Test
    fun draftsAcceptedAsTheyAreLoseTheirFlagInOneUndo() = withCatalogue(
        "#, fuzzy\nmsgid \"hello\"\nmsgstr \"Bonjour\"\n\n#, fuzzy\nmsgid \"bye\"\nmsgstr \"Salut\"\n"
    ) {
        val viewModel = TableViewModel()
        val file = myFixture.findFileInTempDir(CATALOGUE)
        myFixture.openFileInEditor(file)
        val before = catalogue()

        val left = FuzzyDrafts(viewModel).accept(project, listOf("hello" to "fr", "bye" to "fr"))

        Assertions.assertEquals(emptyList<Pair<String, String>>(), left)
        Assertions.assertFalse("fuzzy" in catalogue(), catalogue())
        Assertions.assertTrue("msgstr \"Bonjour\"" in catalogue() && "msgstr \"Salut\"" in catalogue(), catalogue())

        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor)
        Assertions.assertEquals(before, catalogue())
    }
}
