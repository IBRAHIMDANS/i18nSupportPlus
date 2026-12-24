package com.ibrahimdans.i18n.plugin.ide.diff.git

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ContentRevision
import com.intellij.openapi.vcs.history.VcsRevisionNumber
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** The commit option: the keys whose last use goes with the code the commit removes. */
class UnusedKeysCheckinHandlerTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    @AfterEach
    fun resetOption() = CommitUnusedKeysCheck.setEnabled(project, false)

    private fun leftUnused(name: String, before: String): List<String> {
        val sites = ReadAction.compute<_, RuntimeException> { CommitUnusedKeysCheck.sitesOf(project, name, before) }
        return CommitUnusedKeysCheck.leftUnused(project, sites).map { it.second.key }
    }

    private fun locales() {
        addFileToProject("locales/en/common.json", """{"save": "Save", "cancel": "Cancel", "old": "Old", "item_one": "Item", "item_other": "Items"}""")
        addFileToProject("locales/en/other.json", """{"save": "Save"}""")
    }

    @Test
    fun `a key whose last call is removed is named, one still used or unused before is not`() = myFixture.runWithConfig(config) {
        locales()
        addFileToProject("src/App.tsx", "const a = t('common:cancel');")

        Assertions.assertEquals(
            listOf("common:save", "common:item_one", "common:item_other").sorted(),
            leftUnused("App.tsx", "const a = t('common:cancel'); const b = t('common:save'); const c = t('common:item', { count: 2 });").sorted()
        )
    }

    @Test
    fun `a context variant goes with its base, a key merely starting like it does not`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.json", """{"friend": "Friend", "friend_male": "Boy", "save": "Save", "save_all": "Save all"}""")

        Assertions.assertEquals(
            listOf("common:friend", "common:friend_male", "common:save"),
            leftUnused("App.tsx", "const a = t('common:friend', { context: 'male' }); const b = t('common:save');").sorted()
        )
    }

    @Test
    fun `a key other keys share through a YAML anchor is not named`() = myFixture.runWithConfig(config) {
        addFileToProject("locales/en/common.yml", "defaults: &defaults\n  save: Save\nmenu:\n  <<: *defaults\nplain: Plain\n")

        Assertions.assertEquals(
            listOf("common:plain"),
            leftUnused("App.tsx", "const a = t('common:defaults.save'); const b = t('common:menu.save'); const c = t('common:plain');")
        )
    }

    @Test
    fun `the namespace of the hook is the key's`() = myFixture.runWithConfig(config) {
        locales()
        val before = "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('other'); return t('save'); };"

        Assertions.assertEquals(listOf("other:save"), leftUnused("App.tsx", before))
    }

    @Test
    fun `a key used elsewhere is kept, and code without keys removes none`() = myFixture.runWithConfig(config) {
        locales()
        addFileToProject("src/Other.tsx", "const a = t('common:save');")

        Assertions.assertEquals(emptyList<String>(), leftUnused("App.tsx", "const b = t('common:save');"))
        Assertions.assertEquals(emptyList<String>(), leftUnused("App.tsx", "const b = 1;"))
    }

    @Test
    fun `only the changes of a code file that existed are read`() {
        fun revision(path: String) = object : ContentRevision {
            override fun getContent() = "t('common:save')"
            override fun getFile() = VcsUtil.getFilePath(path, false)
            override fun getRevisionNumber(): VcsRevisionNumber = VcsRevisionNumber.NULL
        }
        val deleted = Change(revision("/src/App.tsx"), null)

        Assertions.assertEquals(
            listOf(deleted),
            CommitUnusedKeysCheck.codeChanges(listOf(deleted, Change(null, revision("/src/New.tsx")), Change(revision("/README.md"), null)))
        )
        Assertions.assertEquals("App.tsx" to "t('common:save')", CommitUnusedKeysCheck.beforeOf(deleted))
    }

    @Test
    fun `the option is off by default and remembered`() {
        Assertions.assertFalse(UnusedKeysCheckinHandler(project).isEnabled())
        CommitUnusedKeysCheck.setEnabled(project, true)
        Assertions.assertTrue(UnusedKeysCheckinHandler(project).isEnabled())
    }
}
