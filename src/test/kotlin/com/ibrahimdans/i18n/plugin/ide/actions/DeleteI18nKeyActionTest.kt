package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.waitForAsyncWork
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeleteI18nKeyActionTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    /** The element of [path] at the first occurrence of [marker], once the file is open in the editor. */
    private fun elementIn(path: String, marker: String): PsiElement {
        val file = myFixture.findFileInTempDir(path)
        myFixture.configureFromExistingVirtualFile(file)
        val offset = myFixture.editor.document.text.indexOf(marker)
        myFixture.editor.caretModel.moveToOffset(offset)
        return myFixture.file.findElementAt(offset)!!
    }

    private fun planAt(path: String, marker: String): DeleteI18nKeyAction.Plan? =
        ReadAction.compute<DeleteI18nKeyAction.Plan?, RuntimeException> { DeleteI18nKeyAction.planOf(elementIn(path, marker)) }

    private fun valueAt(path: String, vararg key: String): String? = ReadAction.compute<String?, RuntimeException> {
        val file = PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path)) as JsonFile
        var node = file.topLevelValue as JsonObject
        for (segment in key.dropLast(1)) node = node.findProperty(segment)?.value as? JsonObject ?: return@compute null
        (node.findProperty(key.last())?.value as? JsonStringLiteral)?.value
    }

    @Test
    fun anUnusedKeyOfATranslationFileIsPlannedWithoutUsages() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "about": "About"}}""")
        val plan = planAt("locales/en/common.json", "home")
        assertNotNull(plan)
        assertEquals(listOf("common:menu.home"), plan!!.keys)
        assertTrue(plan.usages.isEmpty(), "${plan.usages}")
    }

    @Test
    fun aKeyUsedInTheCodeListsWhere() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        addFileToProject("src/App.js", "export const label = (t) => t('common:menu.home');")
        val plan = planAt("locales/en/common.json", "home")!!
        assertEquals(listOf("App.js:1"), plan.usages)
    }

    @Test
    fun theKeyIsFoundFromTheCode() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        addFileToProject("src/App.js", "export const label = (t) => t('common:menu.home');")
        val plan = planAt("src/App.js", "menu.home")!!
        assertEquals(listOf("common:menu.home"), plan.keys)
    }

    @Test
    fun aPluralIsDeletedWithAllItsForms() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"item_one": "{{count}} item", "item_other": "{{count}} items", "other": "x"}""")
        val plan = planAt("locales/en/common.json", "item_one")!!
        assertEquals(setOf("common:item_one", "common:item_other"), plan.keys.toSet())
    }

    /** Deleting `menu` would take every key below it. */
    @Test
    fun anObjectIsNotOffered() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        val element = elementIn("locales/en/common.json", "menu")
        assertNull(ReadAction.compute<List<String>?, RuntimeException> { DeleteI18nKeyAction.translationPathAt(element) })
    }

    @Test
    fun theKeyIsDeletedFromEveryLocaleOnceConfirmed() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "about": "About"}}""")
        addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil", "about": "À propos"}}""")
        elementIn("locales/fr/common.json", "home")
        TestDialogManager.setTestDialog(TestDialog.OK)
        try {
            myFixture.testAction(DeleteI18nKeyAction())
            waitForAsyncWork()
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        assertNull(valueAt("locales/en/common.json", "menu", "home"))
        assertNull(valueAt("locales/fr/common.json", "menu", "home"))
        assertEquals("À propos", valueAt("locales/fr/common.json", "menu", "about"))
    }

    /** The messages shown while the key at [marker] of [path] is deleted, every question answered yes. */
    private fun deleteAt(path: String, marker: String): List<String> {
        elementIn(path, marker)
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { shown += it; Messages.YES }
        try {
            myFixture.testAction(DeleteI18nKeyAction())
            waitForAsyncWork()
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        return shown
    }

    /** `step_one` and `step_two` read as forms of one plural: the confirmation names both. */
    @Test
    fun theConfirmationNamesEveryKeyDeleted() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"step_one": "Sign in", "step_two": "Pay", "other": "x"}""")

        val shown = deleteAt("locales/en/common.json", "step_one").single()

        assertTrue("common:step_one" in shown && "common:step_two" in shown, shown)
        assertNull(valueAt("locales/en/common.json", "step_two"))
        assertEquals("x", valueAt("locales/en/common.json", "other"))
    }

    @Test
    fun theConfirmationNamesEveryKeyDeletedWithAKeyInUse() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"step_one": "Sign in", "step_two": "Pay", "other": "x"}""")
        addFileToProject("src/App.js", "export const label = (t) => t('common:step_one');")

        val shown = deleteAt("locales/en/common.json", "step_one").single()

        assertTrue("App.js:1" in shown, shown)
        assertTrue("common:step_two" in shown, shown)
    }

    @Test
    fun aFormatWithoutDeletionSaysSoInsteadOfAsking() = myFixture.runWithConfig(config) {
        val file = addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { home: 'Home' },\n  fr: { home: 'Accueil' },\n};\n")
        val before = ReadAction.compute<String, RuntimeException> { file.text }
        var deleted = false
        val shown = mutableListOf<String>()
        TestDialogManager.setTestDialog { shown += it; Messages.YES }
        try {
            val plan = ReadAction.compute<DeleteI18nKeyAction.Plan, RuntimeException> { DeleteI18nKeyAction.planOf(project, "translations:home", null) }
            val closed = DeleteI18nKeyAction.confirmAndDelete(project, plan, "title") { deleted = true }
            waitForAsyncWork()
            assertEquals(false, closed)
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        }
        assertEquals(false, deleted)
        assertTrue("translations.ts" in shown.single(), "$shown")
        assertEquals(before, ReadAction.compute<String, RuntimeException> { file.text })
    }

    /** The call of a group deleted every key below it, the confirmation naming the group only. */
    @Test
    fun aGroupOfKeysIsNotDeletedFromTheCode() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "about": "About"}, "ok": "OK"}""")
        addFileToProject("src/App.js", "export const labels = (t) => t('common:menu', { returnObjects: true });")

        val shown = deleteAt("src/App.js", "menu")

        assertEquals("Home", valueAt("locales/en/common.json", "menu", "home"))
        assertEquals(1, shown.size, "$shown")
    }

    /** `menu.missing` refers to the deepest part that exists, `menu`: deleting it deleted the whole group. */
    @Test
    fun aMissingKeyOfAGroupDeletesNothing() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "about": "About"}, "ok": "OK"}""")
        addFileToProject("src/App.js", "export const label = (t) => t('common:menu.missing');")

        deleteAt("src/App.js", "missing")

        assertEquals("Home", valueAt("locales/en/common.json", "menu", "home"))
    }

    /**
     * The word search hands its files to several threads at once: on a project large enough for it to,
     * every usage is listed, whatever the run. Counted three times, as the loss came and went.
     */
    @Test
    fun everyUsageIsListedOnALargeProject() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        repeat(FILES) { i -> addFileToProject("src/C$i.tsx", "const home = $i;\nexport const l$i = (t) => t('common:menu.home');") }
        repeat(3) { round ->
            val plan = ReadAction.compute<DeleteI18nKeyAction.Plan, RuntimeException> { DeleteI18nKeyAction.planOf(project, "common:menu.home", null) }
            assertEquals(FILES, plan.usages.size, "round $round")
        }
    }

    private companion object {
        const val FILES = 150
    }
}
