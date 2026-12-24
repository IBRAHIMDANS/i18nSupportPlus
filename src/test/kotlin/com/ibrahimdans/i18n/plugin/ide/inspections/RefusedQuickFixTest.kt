package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.MissingPluralFormsInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.MissingTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.OrphanTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.inspection.ValueStyleInspection
import com.ibrahimdans.i18n.plugin.ide.launchActionAndWait
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** A quick fix whose write is refused did nothing, without a word: it now says why, and still writes nothing. */
class RefusedQuickFixTest : PlatformBaseTest() {

    private fun document(file: PsiFile) = FileDocumentManager.getInstance().getDocument(file.virtualFile)!!

    /**
     * What the fix named [fix], offered on [translated], the French file, tells when its write is refused. With
     * [blocked], the file and text another tool leaves after the fix was offered.
     */
    private fun refusalOf(
        inspection: LocalInspectionTool, reference: String, translated: String, fix: String, blocked: Pair<String, String>? = null,
    ): String {
        val shown = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                shown += notification.content
            }
        })
        myFixture.enableInspections(inspection)
        val files = mapOf(
            "en" to addFileToProject("locales/en/common.json", reference),
            "fr" to addFileToProject("locales/fr/common.json", translated),
        )
        myFixture.configureFromExistingVirtualFile(files.getValue("fr").virtualFile)
        myFixture.doHighlighting()
        val action = myFixture.getAllQuickFixes().first { it.text == fix }
        blocked?.let { (locale, entry) ->
            WriteCommandAction.runWriteCommandAction(project) {
                document(files.getValue(locale)).insertString(1, entry)
                PsiDocumentManager.getInstance(project).commitAllDocuments()
            }
        }
        val before = files.values.map { document(it).text }

        myFixture.launchActionAndWait(action)

        Assertions.assertEquals(before, files.values.map { document(it).text })
        return shown.single { WriteResult.CONFLICT.reason() in it }
    }

    @Test
    fun aMissingKeyBlockedSinceByAText() {
        val told = refusalOf(
            MissingTranslationKeyInspection(), """{"user": {"name": "Name"}, "ok": "OK"}""", """{"ok": "OK"}""",
            PluginBundle.message("inspection.missing.key.fix.name", "user.name"), "fr" to """"user": "Utilisateur", """,
        )
        Assertions.assertTrue("fr/common.json" in told, told)
    }

    @Test
    fun anOrphanKeyBlockedSinceByATextOfTheReference() {
        val told = refusalOf(
            OrphanTranslationKeyInspection(), """{"ok": "OK"}""", """{"user": {"name": "Nom"}, "ok": "OK"}""",
            PluginBundle.message("inspection.orphan.key.fix.add.name", "user.name", "en"), "en" to """"user": "User", """,
        )
        Assertions.assertTrue("en/common.json" in told, told)
    }

    /** A key written twice is read where it comes first: a group of keys there is not a value to align. */
    @Test
    fun aValueWhoseKeyHoldsOtherKeysFirst() {
        val told = refusalOf(
            ValueStyleInspection(), """{"save": "Save."}""", """{"save": {"all": "Tout"}, "save": "Enregistrer"}""",
            PluginBundle.message("inspection.style.fix.name"),
        )
        Assertions.assertTrue("fr/common.json" in told, told)
    }

    /** The parent is written twice too, a text first: no form can be added below it. */
    @Test
    fun aPluralFormWhoseParentIsATextFirst() {
        val told = refusalOf(
            MissingPluralFormsInspection(), """{"cart": {"item_one": "Item", "item_other": "Items"}}""",
            """{"cart": "Panier", "cart": {"item_other": "Articles"}}""", PluginBundle.message("inspection.plural.forms.fix.name", "item_one"),
        )
        Assertions.assertTrue("item_one" in told, told)
    }
}
