package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.DamagedTextInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.InconsistentTranslationInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.NumberConsistencyInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.ValueStyleInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.WrongAlphabetInspection
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.encoding.EncodingProjectManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.TestActionEvent
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

/**
 * The checks on the text of a value, and the editor's actions on a key, on files half typed, empty or of no
 * translation at all: an exception there is an IDE error on every keystroke, as #1176 was.
 */
class TextChecksOnOddFilesTest : PlatformBaseTest() {

    private val actions by lazy {
        listOf("DuplicateI18nKey", "EditTranslationAtCaret", "CopyI18nKey", "MoveI18nKey", "DeleteI18nKey")
            .map { ActionManager.getInstance().getAction("com.ibrahimdans.i18n.$it") }
    }

    private fun enableAll() = myFixture.enableInspections(
        DamagedTextInspection(), WrongAlphabetInspection(), NumberConsistencyInspection(), InconsistentTranslationInspection(),
        ValueStyleInspection().apply { checkCapital = true },
    )

    /** Highlights [text] at [path] and asks every action whether it applies, the caret at each offset. */
    private fun survives(path: String, text: String) {
        myFixture.configureFromExistingVirtualFile(addFileToProject(path, text).virtualFile)
        myFixture.doHighlighting()
        for (offset in 0..myFixture.editor.document.textLength) {
            myFixture.editor.caretModel.moveToOffset(offset)
            actions.forEach { update(it) }
        }
    }

    private fun update(action: AnAction) = ActionUtil.updateAction(action, TestActionEvent.createTestEvent(action))

    @Test
    fun jsonFilesInEveryState() {
        enableAll()
        addFileToProject("locales/en/common.json", """{"a": "Save 1", "b": {"c": "Two\nlines"}, "n": null, "l": ["x"], "d_one": "One", "": "Empty"}""")
        listOf(
            "", "{", "{}", "[]", "\"a\"", "null", """{"a"}""", """{"a": }""", """{"a": "Sa""", """{"a": "RÃ©", "a": "RÃ©"}""", """{"b": "text"}""",
            """{"a": 1, "b": [], "n": null, "l": [{"x": "RÃ©"}], "": "RÃ©"}""", """{"a": "\u200b", "d_one": "\ud83d"}""", """{"a": "\q\"}""",
        ).forEachIndexed { index, text -> survives("locales/l$index/common.json", text) }
    }

    @Test
    fun yamlAndPropertiesFilesInEveryState() {
        enableAll()
        addFileToProject("locales/en/common.yml", "a: Save 1\nb:\n  c: Two\nl:\n  - x\n")
        listOf(
            "", "a", "a:", "a: \"RÃ©", "a: &x RÃ©\nb: *x\n", "a: |\n  RÃ©\n  two\n", "a: >\n  RÃ©\n", "- a\n- b\n", "a: 1\n---\na: RÃ©\n", "? a\n: b\n", "a: !!str\n",
            "<<: *none\na: b\n",
        ).forEachIndexed { index, text -> survives("locales/l$index/common.yml", text) }
        addFileToProject("src/main/resources/messages.properties", "a=Save 1\nb=\n")
        listOf("", "=", "a", "a=R\\u00c3\\u00a9", "a = \\", "a=\\uZZZZ").forEachIndexed { index, text ->
            survives("src/main/resources/messages_${listOf("fr", "de", "es", "it", "ja", "ru")[index]}.properties", text)
        }
    }

    @Test
    fun filesThatHoldNoTranslation() {
        enableAll()
        addFileToProject("locales/en/common.json", """{"a": "Save"}""")
        listOf(
            "a.ts" to "`x`", "b.ts" to "`a \${b}`", "c.ts" to "", "d.tsx" to "t(", "e.ts" to "t('common:a", "f.tsx" to "<Trans i18nKey=", "g.ts" to "t(`common:\${x}.a`)",
            "package.json" to """{"name": "RÃ©"}""", "h.html" to "{{ 'common:a' | translate", "i.vue" to "<template>{{ \$t('common:a') }}</template><i18n>{\"en\": {\"a\": \"RÃ©\"}}</i18n>",
            "j.php" to "<?php echo __('common.a", "k.txt" to "RÃ©",
        ).forEach { (name, text) -> survives("src/$name", text) }
    }

    @Test
    fun whileTheIdeIsIndexing() {
        enableAll()
        addFileToProject("locales/en/common.json", """{"a": "Save"}""")
        myFixture.configureFromExistingVirtualFile(addFileToProject("locales/fr/common.json", """{"a": "RÃ©"}""").virtualFile)
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            myFixture.editor.caretModel.moveToOffset(3)
            actions.forEach { update(it) }
        }
    }

    /** Each keystroke rereads the file: the checks run on the text of the moment. */
    @Test
    fun aValueTypedOneCharacterAtATime() {
        enableAll()
        addFileToProject("locales/en/common.json", """{"a": "Save 30 files.", "b": "Save"}""")
        myFixture.configureFromExistingVirtualFile(addFileToProject("locales/fr/common.json", "").virtualFile)
        for (char in """{"a": "Enregistrer {{n}} RÃ©""") {
            WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(myFixture.editor.document.textLength, char.toString()) }
            myFixture.doHighlighting()
        }
    }

    /** The application reads the file in UTF-8, the IDE in Latin-1: the text only looks damaged, and rewriting it would break it. */
    @Test
    fun aFileReadInAnotherCharsetIsLeftAlone() {
        myFixture.enableInspections(DamagedTextInspection())
        addFileToProject("src/main/resources/messages.properties", "a=Settings\n")
        val file = addFileToProject("src/main/resources/messages_fr.properties", "a=RÃ©glages\n").virtualFile
        fun damaged(): Boolean {
            myFixture.configureFromExistingVirtualFile(file)
            return myFixture.doHighlighting().any { it.description?.startsWith("Damaged") == true }
        }
        EncodingProjectManager.getInstance(project).setEncoding(file, StandardCharsets.UTF_8)
        Assertions.assertTrue(damaged(), "read in UTF-8: ${file.charset}")
        WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(file, "a=Réglages\n") }
        EncodingProjectManager.getInstance(project).setEncoding(file, StandardCharsets.ISO_8859_1)
        Assertions.assertEquals(StandardCharsets.ISO_8859_1, file.charset)
        Assertions.assertFalse(damaged())
    }
}
