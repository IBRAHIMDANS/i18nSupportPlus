package com.ibrahimdans.i18n.plugin.ide

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.actions.EditTranslationAtCaretAction
import com.ibrahimdans.i18n.plugin.ide.dialog.TranslationDialog
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.lineMarkersOf
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.psi.PsiElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.event.MouseEvent
import javax.swing.JLabel

/** The icon of a translation file's keys another locale lacks or leaves empty. */
class TranslationGapGutterProviderTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun gapMarkers(path: String): List<LineMarkerInfo<*>> {
        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir(path))
        myFixture.doHighlighting()
        return lineMarkersOf(myFixture.editor.document, project).filter { it.lineMarkerTooltip.orEmpty().startsWith(PREFIX) }
    }

    /** The locales named on each marked key of [path]. */
    private fun gaps(path: String): Map<String, String> = gapMarkers(path).associate {
        it.element!!.text.trim('"') to it.lineMarkerTooltip!!.removePrefix(PREFIX).substringBefore(".")
    }

    @Test
    fun onlyTheKeysALocaleLacksOrLeavesEmptyAreMarked() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "out": "Out", "in": "In"}, "title": "Title"}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil", "out": ""}, "title": "Titre"}""")
        addFileToProject("locales/de/common.json", """{"menu": {"home": "Start", "in": null}, "title": "Titel"}""")
        assertEquals(mapOf("out" to "de, fr", "in" to "de, fr"), gaps("locales/en/common.json"))
    }

    @Test
    fun aYamlFileIsMarkedToo() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.yml", "menu:\n  home: Home\n  out: Out\n")
        addFileToProject("locales/fr/common.yml", "menu:\n  home: Accueil\n")
        assertEquals(mapOf("out" to "fr"), gaps("locales/en/common.yml"))
    }

    /** A language takes the forms it has: Japanese lacks no `item_one`, nor `steps.one`. */
    @Test
    fun aPluralIsLackedAsAWhole() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"item_one": "1", "item_other": "n", "row_one": "1", "row_other": "n", "steps": {"one": "1", "other": "n"}}""")
        addFileToProject("locales/ja/common.json", """{"item_other": "n", "steps": {"other": "n"}}""")
        assertEquals(mapOf("row_one" to "ja", "row_other" to "ja"), gaps("locales/en/common.json"))
    }

    @Test
    fun aLocaleNotCheckedIsLeftOut() = myFixture.runWithConfig(config.copy(ignoredLocales = "de")) {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        addFileToProject("locales/de/common.json", "{}")
        assertEquals(emptyMap<String, String>(), gaps("locales/en/common.json"))
    }

    @Test
    fun aRegionalLocaleIsCompletedByItsLanguage() = myFixture.runWithConfig(config.copy(regionalFallback = true)) {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        addFileToProject("locales/en-GB/common.json", "{}")
        addFileToProject("locales/fr/common.json", "{}")
        assertEquals(mapOf("title" to "fr"), gaps("locales/en/common.json"))
    }

    /** A number, a list or a group is there: other inspections speak of it. */
    @Test
    fun aValueOfAnotherKindIsNoGap() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"a": "A", "b": "B", "c": "C"}""")
        addFileToProject("locales/fr/common.json", """{"a": 1, "b": ["B"], "c": {"d": "D"}}""")
        assertEquals(emptyMap<String, String>(), gaps("locales/en/common.json"))
    }

    @Test
    fun theSettingTurnsTheIconsOff() = myFixture.runWithConfig(config.copy(gutterIconsEnabled = false)) {
        addFileToProject("locales/en/common.json", """{"title": "Title"}""")
        addFileToProject("locales/fr/common.json", "{}")
        assertEquals(emptyMap<String, String>(), gaps("locales/en/common.json"))
    }

    @Test
    fun aClickEditsTheKey() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        addFileToProject("locales/fr/common.json", "{}")
        val opened = mutableListOf<List<String>>()
        EditTranslationAtCaretAction.opener = { _, target -> opened += target.fullKey.compositeKey.map { it.text }; false }
        @Suppress("UNCHECKED_CAST")
        val marker = gapMarkers("locales/en/common.json").single() as LineMarkerInfo<PsiElement>
        marker.navigationHandler!!.navigate(MouseEvent(JLabel(), MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false), marker.element)
        assertEquals(listOf(listOf("menu", "home")), opened)
    }

    @AfterEach
    fun restoreDialog() {
        EditTranslationAtCaretAction.opener = { project, target ->
            TranslationDialog(project, target.fullKey, target.mode, target.caller, target.module).showAndGet()
        }
    }

    private companion object {
        const val PREFIX = "Missing or empty in: "
    }
}
