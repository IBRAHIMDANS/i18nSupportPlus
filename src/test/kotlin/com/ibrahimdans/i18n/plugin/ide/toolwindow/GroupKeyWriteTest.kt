package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.KeysSynchronizer
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Settings
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** A value written on a group, a list or below a text: nothing is lost, and the caller is told. */
class GroupKeyWriteTest : PlatformBaseTest() {

    private val viewModel = TableViewModel()

    private fun textOf(path: String): String = ReadAction.compute<String, RuntimeException> {
        PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path)!!)!!.text
    }

    private fun assertRefused(path: String, content: String, key: String) {
        addFileToProject(path, content)

        val saved = viewModel.saveValue(project, key, "en", "Menu")

        Assertions.assertEquals(content, textOf(path))
        Assertions.assertFalse(saved, "nothing was written: the caller must be told")
    }

    @Test
    fun jsonGroupIsKept() =
        assertRefused("locales/en/common.json", """{"menu":{"home":"Home"}}""", "common:menu")

    @Test
    fun yamlGroupIsKept() =
        assertRefused("locales/en/common.yml", "menu:\n  home: Home\n", "common:menu")

    @Test
    fun jsonListIsKept() =
        assertRefused("locales/en/common.json", """{"days":["Mon","Tue"]}""", "common:days")

    @Test
    fun yamlListIsKept() =
        assertRefused("locales/en/common.yml", "days:\n  - Mon\n  - Tue\n", "common:days")

    @Test
    fun jsonKeyBelowATextIsRefused() =
        assertRefused("locales/en/common.json", """{"menu":"Menu"}""", "common:menu.home")

    @Test
    fun yamlKeyBelowATextIsRefused() =
        assertRefused("locales/en/common.yml", "menu: Menu\n", "common:menu.home")

    private fun assertWritten(content: String, key: String, expected: String) {
        addFileToProject("locales/en/common.yml", content)

        Assertions.assertTrue(viewModel.saveValue(project, key, "en", "Menu"))

        Assertions.assertEquals(expected, textOf("locales/en/common.yml"))
    }

    @Test
    fun yamlKeyWithoutValueIsFilledNotDuplicated() =
        assertWritten("title:\nother: x\n", "common:title", "title: Menu\nother: x\n")

    @Test
    fun yamlGroupWithoutValueReceivesItsFirstKey() =
        assertWritten("menu:\nother: x\n", "common:menu.home", "menu:\n  home: Menu\nother: x\n")

    private fun missing(): List<Pair<String, String>> =
        ReadAction.compute<List<Pair<String, String>>, RuntimeException> {
            KeysSynchronizer().missingEntries(project, Settings.getInstance(project).config()).map { it.locale to it.key }
        }

    @Test
    fun syncProposesNeitherAGroupNorAKeyBelowAText() {
        addFileToProject("locales/en/common.json", """{"menu":{"home":"Home"},"title":"Title"}""")
        addFileToProject("locales/fr/common.json", """{"menu":"Menu"}""")

        Assertions.assertEquals(listOf("fr" to "common:title"), missing())
    }

    @Test
    fun syncKeepsFlatKeysSharingAPrefix() = myFixture.runWithConfig(Settings.getInstance(project).config().copy(keySeparator = "")) {
        addFileToProject("locales/en/common.json", """{"app.title":"Title"}""")
        addFileToProject("locales/fr/common.json", """{"app":"App"}""")

        Assertions.assertEquals(listOf("en" to "common:app", "fr" to "common:app.title"), missing())
    }
}
