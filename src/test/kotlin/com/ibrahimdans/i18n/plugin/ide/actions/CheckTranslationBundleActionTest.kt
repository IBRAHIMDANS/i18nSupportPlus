package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.check.BundleProblem
import com.ibrahimdans.i18n.plugin.check.BundleProblemKind
import com.ibrahimdans.i18n.plugin.check.BundleReport
import com.ibrahimdans.i18n.plugin.check.BundleImportPlan
import com.ibrahimdans.i18n.plugin.check.BundleNewLocale
import com.ibrahimdans.i18n.plugin.check.BundleRename
import com.ibrahimdans.i18n.plugin.utils.CsvTranslationCodec.ImportEntry
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The export compared with the project's own files and with the keys its code uses. */
class CheckTranslationBundleActionTest : PlatformBaseTest() {

    @TempDir
    lateinit var export: File

    @Test
    fun theExportIsComparedWithTheProjectAndItsCode() {
        addFileToProject("locales/en/common.json", """{"save": "Save", "mail": "Write to {{email}}"}""")
        addFileToProject("locales/fr/common.json", """{"save": "Enregistrer"}""")
        addFileToProject("src/App.js", "i18n.t('common:added')")
        File(export, "fr").mkdirs()
        File(export, "fr/common.json").writeText("""{"mail": "Écrire à {{value}}", "added": "Ajouté", "figma": "Frame"}""")

        val found = ApplicationManager.getApplication().executeOnPooledThread<_> {
            CheckTranslationBundleAction.check(project, null, export.toPath())
        }
        PlatformTestUtil.waitWithEventsDispatching("the check never ended", { found.isDone }, 60)

        Assertions.assertEquals(
            listOf(
                BundleProblemKind.MISSING to "common:save",
                BundleProblemKind.VARIABLES to "common:mail",
                BundleProblemKind.NEW to "common:added",
                BundleProblemKind.NEW to "common:figma",
            ),
            found.get()!!.report.problems.map { it.kind to it.key },
        )
        // Only `mail` is in the project's files: `added` is used by the code without a translation yet.
        Assertions.assertEquals(3 to 1, found.get()!!.let { it.exportedKeys to it.sharedKeys })
        Assertions.assertEquals("""{"save": "Enregistrer"}""", String(myFixture.findFileInTempDir("locales/fr/common.json").contentsToByteArray()))
    }

    @Test
    fun theReportHandsOverTheRowsItsFiltersLeave() {
        val report = BundleReport(
            "en", listOf("de", "fr"),
            listOf(
                BundleProblem(BundleProblemKind.MISSING, listOf("fr"), "save"),
                BundleProblem(BundleProblemKind.VARIABLES, listOf("de"), "mail"),
                BundleProblem(BundleProblemKind.NEW, listOf("de", "fr"), "figma"),
            ),
        )
        val panel = BundleReportPanel(project, CheckedBundle(report, BundleImportPlan(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), 3, 2), ModuleScope(null))
        panel.filter(null, "fr")
        Assertions.assertEquals(listOf("save", "figma"), panel.shown().problems.map { it.key })
        panel.filter(BundleProblemKind.VARIABLES, null)
        Assertions.assertEquals(listOf("mail"), panel.shown().problems.map { it.key })
    }

    @Test
    fun aKeyLeftOutOfTheImportTakesItsValuesInANewLanguageWithIt() {
        val archive = listOf(ImportEntry("archive", "en", "Archive", null), ImportEntry("archive", "fr", "Archiver", null))
        val rename = BundleRename("login.title", "logIn_title", listOf(ImportEntry("logIn_title", "fr", "Connexion", "Se connecter")))
        val german = BundleNewLocale("de_DE", "de", listOf(ImportEntry("archive", "de", "Archivieren", null), ImportEntry("save", "de", "Speichern", null)))
        val update = ImportEntry("save", "fr", "Enregistrer", "Garder")
        val plan = BundleImportPlan(listOf(update), archive, listOf(rename), emptyList(), listOf(german), emptyList())
        val rows = BundleImport.rowsOf(plan, conflicts = mapOf(("save" to "fr") to "changed"))

        Assertions.assertEquals(listOf(false, true, true, true, true, true), rows.map { it.chosen }, "a value changed since the export starts unchosen")
        rows.filter { it.entry in archive || it.rename != null }.forEach { it.chosen = false }
        val choice = BundleImport.choiceOf(plan, rows)

        Assertions.assertEquals(emptyList<ImportEntry>(), choice.values)
        Assertions.assertEquals(emptyList<BundleRename>(), choice.renames)
        Assertions.assertEquals(listOf(german.copy(values = listOf(ImportEntry("save", "de", "Speichern", null)))), choice.newLocales)
    }
}
