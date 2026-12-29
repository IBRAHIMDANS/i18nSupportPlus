package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class DuplicateI18nKeyActionTest : PlatformBaseTest() {

    @AfterEach
    fun resetDialogs() {
        TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
    }

    private fun json(file: PsiFile): String =
        PsiDocumentManager.getInstance(project).getDocument(file)!!.text.replace(Regex("\\s+"), "")

    private fun open(file: PsiFile, at: String) {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(at) + 1)
    }

    private fun duplicateAs(name: String) {
        TestDialogManager.setTestInputDialog(object : TestInputDialog {
            override fun show(message: String): String = name
            override fun show(message: String, validator: InputValidator?): String = name
        })
        Assertions.assertTrue(myFixture.testAction(DuplicateI18nKeyAction()).isEnabledAndVisible)
    }

    @Test
    fun aKeyIsDuplicatedFromTheCodeAndFromATranslationFile() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}""")
        val fr = addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil"}}""")
        val app = addFileToProject("src/App.tsx", "const a = t('common:menu.home');")

        open(app, "menu.home")
        duplicateAs("menu.start")
        open(fr, "Accueil")
        duplicateAs("top")

        Assertions.assertEquals("""{"menu":{"home":"Home","start":"Home"},"top":"Home"}""", json(en))
        Assertions.assertEquals("""{"menu":{"home":"Accueil","start":"Accueil"},"top":"Accueil"}""", json(fr))
        Assertions.assertEquals("consta=t('common:menu.home');", json(app))
    }

    @Test
    fun aGroupOfKeysIsNotOffered() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        open(addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}}"""), "menu")
        Assertions.assertFalse(myFixture.testAction(DuplicateI18nKeyAction()).isVisible)
    }
}
