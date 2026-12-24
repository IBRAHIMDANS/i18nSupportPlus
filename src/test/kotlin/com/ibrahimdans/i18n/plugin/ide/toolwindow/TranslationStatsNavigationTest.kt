package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** Which file a key listed as missing by [TranslationStatsPanel] opens. */
class TranslationStatsNavigationTest : PlatformBaseTest() {

    @Test
    fun `a module's tab opens that module's file among two of the same name`() {
        addFileToProject("web/locales/en/common.json", """{"menu":{"home":"Home web"}}""")
        addFileToProject("mobile/locales/en/common.json", """{"menu":{"home":"Home mobile"}}""")

        for (module in listOf("web", "mobile")) {
            // The light fixture keeps the project files under src/, see TableViewModelSaveValueTest.
            val panel = TranslationStatsPanel(project, ModuleConfig(name = module, rootDirectory = "src/$module"))

            val file = panel.locateInReferenceFile("common:menu.home", "en")?.first

            Assertions.assertTrue(file?.path.orEmpty().endsWith("$module/locales/en/common.json"), "$module opened ${file?.path}")
        }
    }
}
