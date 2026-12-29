package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The banner's *Rename to* / *Merge into 'zh-CN'*: offered only when no translation can be lost. */
class LocaleSpellingRenameTest : PlatformBaseTest() {

    private fun plans() = ReadAction.compute<Map<String, LocaleSpellingRename.Plan>, RuntimeException> {
        LocaleSpellingRename.plans(project.service<LocalizationSourceService>().findAllSources(project))
    }

    private fun exists(path: String) = myFixture.findFileInTempDir(path) != null

    @Test
    fun aLocaleNamedFileIsRenamedToTheSpellingMostFilesUse() = myFixture.runWithConfig(Config()) {
        addFileToProject("web/locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("admin/locales/zh-CN.json", """{"b": "乙"}""")
        addFileToProject("app/locales/zh_CN.json", """{"c": "丙"}""")

        val plan = plans()["zh-cn"]
        assertNotNull(plan)
        assertEquals("zh-CN", plan!!.target)

        LocaleSpellingRename.apply(project, plan)

        assertTrue(exists("app/locales/zh-CN.json"), "zh_CN.json must be renamed")
        assertFalse(exists("app/locales/zh_CN.json"))
        assertEquals(emptyMap<String, LocaleSpellingRename.Plan>(), plans())
    }

    @Test
    fun aLocaleFolderIsRenamedOnce() = myFixture.runWithConfig(Config()) {
        addFileToProject("web/locales/zh-CN/common.json", """{"a": "甲"}""")
        addFileToProject("web/locales/zh-CN/auth.json", """{"a": "甲"}""")
        addFileToProject("app/locales/zh_CN/common.json", """{"b": "乙"}""")

        LocaleSpellingRename.apply(project, plans().getValue("zh-cn"))

        assertTrue(exists("app/locales/zh-CN/common.json"), "the folder must be renamed")
    }

    private fun text(path: String) = FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path)!!)!!.text

    @Test
    fun twoSpellingsInOneFolderAreMerged() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN.json", """{"b": {"c": "乙"}, "a": "甲"}""")

        val plan = plans().getValue("zh-cn")
        assertTrue(plan.merges)
        LocaleSpellingRename.apply(project, plan)

        assertFalse(exists("locales/zh_CN.json"), "the merged file is deleted")
        val merged = text("locales/zh-CN.json")
        assertTrue(merged.contains("\"a\"") && merged.contains("\"c\": \"乙\""), merged)
        assertEquals(1, Regex("甲").findAll(merged).count(), "a key both files hold is written once: $merged")
    }

    /** The target changed since the banner was shown: its file kept, the merge said nothing. */
    @Test
    fun aValueTheTargetRefusesKeepsItsFileAndIsTold() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"b": "乙"}""")
        addFileToProject("locales/zh_CN.json", """{"b": {"c": "丙"}}""")
        val seen = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                seen += notification.content
            }
        })
        val into = ReadAction.compute<LocalizationSource, RuntimeException> {
            project.service<LocalizationSourceService>().findAllSources(project).single { it.name == "zh-CN.json" }
        }
        val merge = LocaleSpellingRename.Merge(myFixture.findFileInTempDir("locales/zh_CN.json")!!, into, mapOf(listOf("b", "c") to "丙"))

        LocaleSpellingRename.apply(project, LocaleSpellingRename.Plan("zh-CN", listOf(merge)))

        assertTrue(exists("locales/zh_CN.json"), "the value is only there")
        assertTrue("zh-CN.json" in seen.single(), "$seen")
    }

    @Test
    fun aFileMissingFromTheTargetFolderIsMovedIntoIt() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN/common.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN/auth.json", """{"b": "乙"}""")

        LocaleSpellingRename.apply(project, plans().getValue("zh-cn"))

        assertTrue(exists("locales/zh-CN/auth.json"), "auth.json must be moved")
        assertFalse(exists("locales/zh_CN"), "the emptied folder is deleted")
    }

    @Test
    fun aKeyWithTwoValuesMeansNoMerge() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN.json", """{"a": "乙"}""")

        assertNull(plans()["zh-cn"], "merging would drop one of the two values")
    }

    @Test
    fun aKeyHeldAsTextAndAsParentMeansNoMerge() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN.json", """{"a": {"b": "乙"}}""")

        assertNull(plans()["zh-cn"])
    }

    @Test
    fun aValueThatIsNotATextMeansNoMerge() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN.json", """{"b": "乙", "count": 3}""")

        assertNull(plans()["zh-cn"], "the number would be lost with the deleted file")
    }
}
