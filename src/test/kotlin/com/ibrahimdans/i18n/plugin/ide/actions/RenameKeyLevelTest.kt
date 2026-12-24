package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiElement
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Shift+F6 on an intermediate level of a key — `button` in `common:button.save` — moves every key
 * under it (`button.*` → `actions.*`): every locale, every call site however it is written, a hook's
 * `keyPrefix`; nothing that resolves elsewhere. A level that already exists is refused, and keys
 * built at runtime are listed, not rewritten.
 */
class RenameKeyLevelTest : PlatformBaseTest() {

    /** The messages the confirmation and error dialogs showed. */
    private val shown = mutableListOf<String>()

    @AfterEach
    fun resetDialogs() {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
    }

    private fun text(path: String): String = ReadAction.compute<String, RuntimeException> {
        PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path))!!.text
    }

    private fun renameAtCaret(newName: String, answer: Int = Messages.YES) {
        TestDialogManager.setTestInputDialog(object : TestInputDialog {
            override fun show(message: String): String = newName
            override fun show(message: String, validator: InputValidator?): String = newName
        })
        TestDialogManager.setTestDialog { message -> shown += message; answer }
        RenameI18nKeyHandler().invoke(project, myFixture.editor, myFixture.file, DataContext.EMPTY_CONTEXT)
    }

    private fun addProject() {
        addFileToProject("locales/en/common.json", """{"button": {"save": "Save", "cancel": "Cancel"}, "form": {"button": {"save": "Submit"}}}""")
        addFileToProject("locales/fr/common.json", """{"button": {"save": "Enregistrer", "cancel": "Annuler"}}""")
        addFileToProject("locales/en/other.json", """{"button": {"save": "Other"}}""")
        addFileToProject("src/Explicit.js", "export const b = (t) => t('common:button.cancel');")
        addFileToProject(
            "src/Hook.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const H = () => { const { t } = useTranslation('common'); return t('button.save'); };"
        )
        addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const P = () => { const { t } = useTranslation('common', { keyPrefix: 'button' }); return t('save'); };"
        )
        addFileToProject("src/Unrelated.js", "export const u = (t) => [t('other:button.save'), t('common:form.button.save')];")
        addFileToProject("src/Dynamic.js", "export const d = (t, action) => t(`common:button.\${action}`);")
    }

    @Test
    fun fromTheCodeTheLevelMovesEverywhereItIsWritten() {
        addProject()
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")

        renameAtCaret("actions")

        assertEquals("export const a = (t) => t('common:actions.save');", myFixture.editor.document.text)
        assertTrue(text("locales/en/common.json").contains("\"actions\": {\"save\": \"Save\", \"cancel\": \"Cancel\"}"), text("locales/en/common.json"))
        assertTrue(text("locales/fr/common.json").contains("\"actions\": {"), text("locales/fr/common.json"))
        assertTrue(text("src/Explicit.js").contains("t('common:actions.cancel')"), text("src/Explicit.js"))
        assertTrue(text("src/Hook.tsx").contains("t('actions.save')"), text("src/Hook.tsx"))
        assertTrue(text("src/Prefix.tsx").contains("keyPrefix: 'actions'"), text("src/Prefix.tsx"))
        assertTrue(text("src/Prefix.tsx").contains("t('save')"), "a key under the prefix is left as written: ${text("src/Prefix.tsx")}")
    }

    /** Under `useTranslation('admin')`, `shared` is a level of the fallback namespace `common`. */
    @Test
    fun aLevelOfTheFallbackNamespaceMovesThere() = myFixture.runWithConfig(Config(fallbackNs = "common")) {
        addFileToProject("locales/en/admin.json", """{"shared": {"title": "Admin"}}""")
        addFileToProject("locales/en/common.json", """{"shared": {"ok": "OK"}}""")
        addFileToProject("src/Explicit.js", "export const b = (t) => t('common:shared.ok');")
        myFixture.configureByText(
            "Admin.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const A = () => { const { t } = useTranslation('admin'); return t('sha<caret>red.ok'); };"
        )

        renameAtCaret("actions")

        assertTrue(text("locales/en/common.json").contains("\"actions\": {\"ok\": \"OK\"}"), text("locales/en/common.json"))
        assertTrue(text("locales/en/admin.json").contains("\"shared\": {\"title\": \"Admin\"}"), text("locales/en/admin.json"))
        assertTrue(myFixture.editor.document.text.contains("t('actions.ok')"), myFixture.editor.document.text)
        assertTrue(text("src/Explicit.js").contains("t('common:actions.ok')"), text("src/Explicit.js"))
    }

    private fun addFallbackProject(admin: String) {
        addFileToProject("locales/en/admin.json", admin)
        addFileToProject("locales/en/common.json", """{"shared": {"ok": "OK"}}""")
        addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const P = () => { const { t } = useTranslation('admin', { keyPrefix: 'shared' }); return t('ok'); };"
        )
    }

    /** `admin` has no `shared`: every call under the prefix reads the fallback namespace. */
    @Test
    fun aKeyPrefixReadThroughTheFallbackNamespaceFollowsIt() = myFixture.runWithConfig(Config(fallbackNs = "common")) {
        addFallbackProject("""{"title": "Admin"}""")
        myFixture.configureByText("First.js", "export const a = (t) => t('common:sha<caret>red.ok');")

        renameAtCaret("actions")

        assertTrue(text("src/Prefix.tsx").contains("keyPrefix: 'actions'"), text("src/Prefix.tsx"))
        assertFalse(shown.any { it.contains("Prefix.tsx") }, "$shown")
    }

    /** `shared` exists in both: one prefix cannot name the two levels. */
    @Test
    fun aKeyPrefixReadingTheLevelFromTwoNamespacesIsNamed() = myFixture.runWithConfig(Config(fallbackNs = "common")) {
        addFallbackProject("""{"shared": {"title": "Admin"}}""")
        myFixture.configureByText("First.js", "export const a = (t) => t('common:sha<caret>red.ok');")

        renameAtCaret("actions")

        assertTrue(text("locales/en/common.json").contains("\"actions\": {"), text("locales/en/common.json"))
        assertTrue(text("src/Prefix.tsx").contains("keyPrefix: 'shared'"), text("src/Prefix.tsx"))
        assertTrue(shown.any { it.contains("Prefix.tsx:2") }, "$shown")
    }

    /** The other way round: the hook's own level is renamed, its calls to the fallback's are named. */
    @Test
    fun aKeyPrefixOfTheRenamedNamespaceNamesItsCallsToTheFallback() = myFixture.runWithConfig(Config(fallbackNs = "common")) {
        addFallbackProject("""{"shared": {"title": "Admin"}}""")
        myFixture.configureByText("First.js", "export const a = (t) => t('admin:sha<caret>red.title');")

        renameAtCaret("actions")

        assertTrue(text("src/Prefix.tsx").contains("keyPrefix: 'actions'"), text("src/Prefix.tsx"))
        assertTrue(shown.any { it.contains("Prefix.tsx:2") }, "$shown")
    }

    /** One file per locale, none named after a namespace. */
    @Test
    fun aLevelMovesInFilesNamedAfterTheirLocale() {
        addFileToProject("locales/en.json", """{"button": {"save": "Save"}}""")
        addFileToProject("locales/fr.json", """{"button": {"save": "Enregistrer"}}""")
        addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const P = () => { const { t } = useTranslation(undefined, { keyPrefix: 'button' }); return t('save'); };"
        )
        myFixture.configureByText("First.js", "export const a = (t) => t('but<caret>ton.save');")

        renameAtCaret("actions")

        assertEquals("export const a = (t) => t('actions.save');", myFixture.editor.document.text)
        assertTrue(text("locales/en.json").contains("\"actions\": {"), text("locales/en.json"))
        assertTrue(text("locales/fr.json").contains("\"actions\": {"), text("locales/fr.json"))
        assertTrue(text("src/Prefix.tsx").contains("keyPrefix: 'actions'"), text("src/Prefix.tsx"))
    }

    @Test
    fun whatResolvesElsewhereIsLeftAlone() {
        addProject()
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")

        renameAtCaret("actions")

        assertTrue(text("locales/en/other.json").contains("\"button\""), text("locales/en/other.json"))
        assertTrue(text("locales/en/common.json").contains("\"form\": {\"button\": {\"save\": \"Submit\"}}"), text("locales/en/common.json"))
        assertTrue(text("src/Unrelated.js").contains("t('other:button.save')"), text("src/Unrelated.js"))
        assertTrue(text("src/Unrelated.js").contains("t('common:form.button.save')"), text("src/Unrelated.js"))
    }

    @Test
    fun keysBuiltAtRuntimeAreListedNotRewritten() {
        addProject()
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")

        renameAtCaret("actions")

        assertTrue(shown.single().contains("Dynamic.js:1"), shown.single())
        assertTrue(text("src/Dynamic.js").contains("common:button.\${action}"), text("src/Dynamic.js"))
    }

    @Test
    fun fromATranslationFileTheLevelUnderTheCaretIsRenamed() {
        addProject()
        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir("locales/fr/common.json"))
        myFixture.editor.caretModel.moveToOffset(myFixture.file.text.indexOf("button") + 2)

        renameAtCaret("actions")

        assertTrue(text("locales/en/common.json").contains("\"actions\": {"), text("locales/en/common.json"))
        assertTrue(text("locales/fr/common.json").contains("\"actions\": {"), text("locales/fr/common.json"))
        assertTrue(text("src/Explicit.js").contains("t('common:actions.cancel')"), text("src/Explicit.js"))
    }

    @Test
    fun anExistingLevelIsRefusedNotMerged() {
        addProject()
        addFileToProject("locales/de/common.json", """{"button": {"save": "Speichern"}, "actions": {"edit": "Bearbeiten"}}""")
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")
        val before = text("locales/en/common.json")

        renameAtCaret("actions")

        assertTrue(shown.single().contains("already exists"), shown.single())
        assertEquals(before, text("locales/en/common.json"))
        assertTrue(text("src/Explicit.js").contains("t('common:button.cancel')"))
    }

    @Test
    fun aCancelledConfirmationChangesNothing() {
        addProject()
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")
        val before = text("locales/en/common.json")

        renameAtCaret("actions", answer = Messages.NO)

        assertEquals(before, text("locales/en/common.json"))
        assertEquals("export const a = (t) => t('common:button.save');", myFixture.editor.document.text)
    }

    /** On the last segment, Shift+F6 still renames the key alone. */
    @Test
    fun theLastSegmentIsStillAPlainRename() {
        addProject()
        myFixture.configureByText("First.js", "export const a = (t) => t('common:button.sa<caret>ve');")

        renameAtCaret("store")

        assertTrue(text("locales/en/common.json").contains("\"button\": {\"store\": \"Save\""), text("locales/en/common.json"))
        assertFalse(text("locales/en/common.json").contains("\"actions\""))
    }

    @Test
    fun aYamlLevelIsRenamedToo() {
        addFileToProject("locales/en/common.yml", "button:\n  save: Save\n  cancel: Cancel\n")
        addFileToProject("src/Explicit.js", "export const b = (t) => t('common:button.cancel');")
        myFixture.configureByText("First.js", "export const a = (t) => t('common:but<caret>ton.save');")

        renameAtCaret("actions")

        assertTrue(text("locales/en/common.yml").startsWith("actions:\n  save: Save"), text("locales/en/common.yml"))
        assertTrue(text("src/Explicit.js").contains("t('common:actions.cancel')"), text("src/Explicit.js"))
    }

    /**
     * The word search hands its files to several threads at once: on a project large enough for it to,
     * every call site is rewritten, whatever the run. Planned three times, as the loss came and went.
     */
    @Test
    fun everyCallSiteIsPlannedOnALargeProject() {
        addFileToProject("locales/en/common.json", """{"button": {"save": "Save"}}""")
        repeat(FILES) { i -> addFileToProject("src/C$i.tsx", "const button = $i;\nexport const s$i = (t) => t('common:button.save');") }
        val property = ReadAction.compute<PsiElement, RuntimeException> {
            val file = PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir("locales/en/common.json")) as JsonFile
            (file.topLevelValue as JsonObject).findProperty("button")!!
        }
        repeat(3) { round ->
            val plan = ReadAction.compute<KeyLevelRename.Plan, RuntimeException> { KeyLevelRename.inTranslationFile(property)!!.plan("actions") }
            assertEquals(FILES, plan.callSites, "round $round")
        }
    }

    private companion object {
        const val FILES = 150
    }
}
