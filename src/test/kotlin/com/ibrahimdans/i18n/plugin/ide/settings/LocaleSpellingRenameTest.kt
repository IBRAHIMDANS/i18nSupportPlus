package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.utils.LocalizationSourceService
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The banner's *Rename to 'zh-CN'*: offered only when no file of the wanted name is in the way. */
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

    @Test
    fun anExistingFileOfTheWantedNameMeansNoRename() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/zh-CN.json", """{"a": "甲"}""")
        addFileToProject("locales/zh_CN.json", """{"b": "乙"}""")

        assertNull(plans()["zh-cn"], "both files hold keys: renaming would overwrite one")
    }
}
