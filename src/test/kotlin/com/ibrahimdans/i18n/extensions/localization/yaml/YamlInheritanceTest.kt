package com.ibrahimdans.i18n.extensions.localization.yaml

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.format.YamlTranslationTree
import com.ibrahimdans.i18n.plugin.ide.actions.DeleteI18nKeyAction
import com.ibrahimdans.i18n.plugin.ide.actions.KeyMerge
import com.ibrahimdans.i18n.plugin.ide.actions.MoveI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.RenameI18nKeyHandler
import com.ibrahimdans.i18n.plugin.ide.actions.TranslationKeyDeletion
import com.ibrahimdans.i18n.plugin.ide.inspection.TranslationFileKeys
import com.ibrahimdans.i18n.plugin.ide.inspection.UnusedTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.tree.Tree
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.TranslationPsi
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * Keys a YAML mapping inherits (`<<: *defaults`) or aliases (`home: *home`) are read like its own,
 * and writing one never adds it to the mapping that inherits it, nor deletes what others share.
 */
class YamlInheritanceTest : PlatformBaseTest() {

    private val path = "locales/en/common.yml"
    private val text = "defaults: &defaults\n  save: Save\n  sub:\n    ok: OK\ntitle: &title Title\n" +
        "menu:\n  <<: *defaults\n  open: Open\nheading: *title\ncopy: *defaults\n"

    private fun fileText(): String = ReadAction.compute<String, RuntimeException> {
        PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path)!!)!!.text
    }

    private fun shown(key: String): String? = TranslationDataLoader.loadAllTranslations(project)["common:$key"]?.get("en")

    private fun <T> flatten(tree: Tree<T>, value: (T) -> String?, prefix: List<String> = emptyList()): List<Pair<List<String>, String?>> =
        tree.entries()!!.flatMap { (name, child) ->
            if (child.isTree()) flatten(child, value, prefix + name) else listOf((prefix + name) to value(child.value()))
        }

    @Test
    fun theTreeReadsWhatTheParserReads() {
        val file = myFixture.configureByText("en.yml", text)
        ReadAction.run<RuntimeException> {
            val expected = flatten(YamlTranslationTree.parse(text)!!, { it.value })
            Assertions.assertTrue(listOf("menu", "sub", "ok") to "OK" in expected, "$expected")
            Assertions.assertEquals(expected, flatten(YamlElementTree.create(file)!!, TranslationPsi::readValue))
            Assertions.assertEquals(expected.toMap(), TranslationFileKeys.translationLeaves(file))
        }
    }

    @Test
    fun anInheritedKeyIsFoundAndTellsItIs() {
        val file = myFixture.configureByText("en.yml", text)
        ReadAction.run<RuntimeException> {
            val menu = YamlElementTree.create(file)!!.findChild("menu")!!
            Assertions.assertTrue(menu.findChild("save")!!.isInherited())
            Assertions.assertTrue(menu.findChild("sub")!!.findChild("ok")!!.isInherited())
            Assertions.assertFalse(menu.findChild("open")!!.isInherited())
            Assertions.assertFalse(menu.isInherited())
        }
    }

    @Test
    fun anAliasToTheMappingHoldingItIsNotFollowed() {
        val file = myFixture.configureByText("en.yml", "a: &a\n  b: *a\n  <<: *a\n")
        ReadAction.run<RuntimeException> {
            val alias = YamlElementTree.create(file)!!.findChild("a")!!.findChild("b")!!
            Assertions.assertTrue(alias.isLeaf())
        }
    }

    @Test
    fun editingAnInheritedKeyChangesTheSharedValue() {
        addFileToProject(path, text)

        Assertions.assertTrue(TableViewModel().saveValue(project, "common:menu.save", "en", "Keep"))

        Assertions.assertEquals(text.replace("save: Save", "save: Keep"), fileText())
        Assertions.assertEquals("Keep", shown("menu.save"))
    }

    @Test
    fun anAnchorIsNoPartOfTheValueAndSurvivesAnEdit() {
        addFileToProject(path, "title: &title 'It''s'\nheading: *title\n")
        Assertions.assertEquals("It's", shown("title"))
        Assertions.assertEquals("It's", shown("heading"))

        Assertions.assertTrue(TableViewModel().saveValue(project, "common:title", "en", "It's here"))

        Assertions.assertEquals("title: &title 'It''s here'\nheading: *title\n", fileText())
    }

    @Test
    fun deletingAnInheritedKeyLeavesTheSharedOne() {
        addFileToProject(path, text)

        Assertions.assertEquals(0, TranslationKeyDeletion.deleteKeys(project, listOf("common:menu.save", "common:copy.save")))

        Assertions.assertEquals(text, fileText())
    }

    @Test
    fun anInheritedKeyIsNeitherDeletedMovedNorRenamedFromTheHeir() {
        addFileToProject(path, text)
        // This locale writes the key itself: moved or deleted there alone, the key would be split.
        addFileToProject("locales/fr/common.yml", "menu:\n  save: Enregistrer\n")
        myFixture.configureByText("App.js", "export const a = (t) => t('common:menu.sa<caret>ve');")
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { message -> shown += message; Messages.OK }
        try {
            RenameI18nKeyHandler().invoke(project, myFixture.editor, myFixture.file, DataContext.EMPTY_CONTEXT)
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        Assertions.assertEquals(listOf(PluginBundle.message("action.key.inherited", "common:menu.save", "en/common.yml")), shown)

        ReadAction.run<RuntimeException> {
            val literal = myFixture.file.findElementAt(myFixture.caretOffset)!!
            Assertions.assertNotNull(DeleteI18nKeyAction.planOf(literal)!!.refusal)
            Assertions.assertNotNull(DeleteI18nKeyAction.planOf(project, "common:menu.save", null).refusal)
            Assertions.assertNull(MoveI18nKeyHandler().resolveKey(myFixture.editor, myFixture.file))
            Assertions.assertNull(MoveI18nKeyHandler().resolveKey(project, "common:menu.save", null))
            Assertions.assertNotNull(MoveI18nKeyHandler().resolveKey(project, "common:menu.open", null))
        }
        Assertions.assertEquals(text, fileText())
    }

    @Test
    fun aTextIsNotWrittenOverAnAliasedGroup() {
        addFileToProject(path, text)

        TableViewModel().saveValue(project, "common:copy", "en", "Text")

        Assertions.assertEquals(text, fileText())
    }

    private val anchors = "defaults: &defaults\n  save: Save\nmenu:\n  <<: *defaults\n  open: Open\ntitle: &title Title\nheading: *title\nlone: &lone Lone\nplain: Plain\n"

    /** `lone` has an anchor nothing refers to, `heading` is its own alias: both stay deletable, like `plain`. */
    @Test
    fun aSharedKeyIsNoOrphanAndIsNotMerged() {
        addFileToProject(path, anchors)
        addFileToProject("src/App.js", "export const a = (t) => t('common:menu.save') + t('common:menu.open');")

        val counts = KeyUsageCounts.count(project, TableViewModel().loadRows(project)).associate { it.key to it.usageCount }

        Assertions.assertEquals(setOf("common:heading", "common:lone", "common:plain"), counts.filterValues { it == 0 }.keys, "$counts")
        Assertions.assertEquals(1, counts["common:menu.save"])
        Assertions.assertEquals(KeyUsageCounts.NOT_SCANNED, counts["common:defaults.save"])
        Assertions.assertEquals(
            PluginBundle.message("action.merge.shared", "common:defaults.save"),
            KeyMerge.plan(project, null, "common:defaults.save", "common:menu.save").refusal,
        )
    }

    @Test
    fun theInspectionLeavesASharedKeyAlone() {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        val file = myFixture.addFileToProject(path, anchors)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)

        val reported = myFixture.doHighlighting()
            .filter { it.description == PluginBundle.message("inspection.unused.message") }
            .map { it.text }

        Assertions.assertEquals(listOf("open", "lone", "plain"), reported)
    }
}
