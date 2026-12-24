package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.DuplicateTranslationValueInspection
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** Two keys of the same text merged: the calls follow, the key goes; refused as soon as a text or a call would be lost. */
class KeyMergeTest : PlatformBaseTest() {

    private val config = Config(defaultNs = "translation")

    private fun compact(file: PsiFile): String = textOf(file).filterNot { it.isWhitespace() }

    private fun textOf(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    private fun locales(en: String, fr: String): Pair<PsiFile, PsiFile> =
        addFileToProject("locales/en/common.json", en) to addFileToProject("locales/fr/common.json", fr)

    @Test
    fun `every call names the kept key, and the other leaves every locale, in one undo`() = myFixture.runWithConfig(config) {
        val (en, fr) = locales(
            """{"form": {"save": "Save"}, "button": {"save": "Save", "ok": "OK"}}""",
            """{"form": {"save": "Enregistrer"}, "button": {"save": "Enregistrer", "ok": "OK"}}""",
        )
        val app = addFileToProject("src/App.tsx", "const a = t('common:button.save'); const b = t('common:button.ok');")
        val hook = addFileToProject(
            "src/Hook.tsx",
            "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('common'); return t(\"button.save\"); };"
        )
        val before = textOf(en)
        myFixture.openFileInEditor(en.virtualFile)

        val plan = KeyMerge.plan(project, null, "common:button.save", "common:form.save")
        Assertions.assertNull(plan.refusal)
        Assertions.assertEquals(2, plan.edits.size)
        KeyMerge.apply(project, plan)

        Assertions.assertEquals("const a = t('common:form.save'); const b = t('common:button.ok');", textOf(app))
        Assertions.assertTrue("t(\"form.save\")" in textOf(hook), textOf(hook))
        Assertions.assertEquals("""{"form":{"save":"Save"},"button":{"ok":"OK"}}""", compact(en))
        Assertions.assertEquals("""{"form":{"save":"Enregistrer"},"button":{"ok":"OK"}}""", compact(fr))

        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)

        Assertions.assertEquals(before, textOf(en))
        Assertions.assertTrue("common:button.save" in textOf(app), textOf(app))
    }

    @Test
    fun `keys differing in one locale, or read as a plural, are not merged`() = myFixture.runWithConfig(config) {
        locales(
            """{"a": "Open", "b": "Open", "item_one": "Item", "item_other": "Item", "friend": "Friend", "pal": "Friend", "friend_male": "Boy"}""",
            """{"a": "Ouvrir", "b": "Ouvert", "item_one": "Élément", "item_other": "Élément", "friend": "Ami", "pal": "Ami", "friend_male": "Garçon"}""",
        )

        Assertions.assertNotNull(KeyMerge.plan(project, null, "common:b", "common:a").refusal)
        Assertions.assertNotNull(KeyMerge.plan(project, null, "common:item_one", "common:item_other").refusal)
        Assertions.assertNotNull(KeyMerge.plan(project, null, "common:friend", "common:pal").refusal, "`friend_male` would stay behind")
    }

    @Test
    fun `a group named as the merged key in another locale is kept`() = myFixture.runWithConfig(config) {
        val (en, fr) = locales("""{"a": "Open", "b": "Open"}""", """{"b": {"x": "Ouvrir"}, "ok": "OK"}""")

        val plan = KeyMerge.plan(project, null, "common:b", "common:a")
        Assertions.assertNull(plan.refusal)
        KeyMerge.apply(project, plan)

        Assertions.assertEquals("""{"a":"Open"}""", compact(en))
        Assertions.assertEquals("""{"b":{"x":"Ouvrir"},"ok":"OK"}""", compact(fr))
    }

    @Test
    fun `keys of a format without deletion are not merged`() = myFixture.runWithConfig(config) {
        addFileToProject("src/i18n/translations.ts", "export const translations = {\n  en: { a: 'Open', b: 'Open' },\n  fr: { a: 'Ouvrir', b: 'Ouvrir' },\n};\n")

        val refusal = KeyMerge.plan(project, null, "translations:b", "translations:a").refusal

        Assertions.assertTrue(refusal != null && "translations.ts" in refusal, "$refusal")
    }

    /** The call was not seen: the key was deleted under it. */
    @Test
    fun `keys of a Laravel file are merged, their calls following`() = myFixture.runWithConfig(Config()) {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        val en = addFileToProject("lang/en/messages.php", "<?php\nreturn ['a' => 'Open', 'b' => 'Open'];\n")
        val code = addFileToProject("app/Home.php", "<?php echo __('messages.b');")

        val plan = KeyMerge.plan(project, null, "messages:b", "messages:a")
        Assertions.assertNull(plan.refusal)
        KeyMerge.apply(project, plan)

        Assertions.assertEquals("<?php\nreturn ['a' => 'Open'];\n", ReadAction.compute<String, RuntimeException> { en.text })
        Assertions.assertEquals("<?php echo __('messages.a');", ReadAction.compute<String, RuntimeException> { code.text })
    }

    @Test
    fun `keys of a resource bundle are merged`() = myFixture.runWithConfig(config) {
        val en = addFileToProject("src/main/resources/messages.properties", "a=Open\nb=Open\n# Last\nc=C\n")
        val fr = addFileToProject("src/main/resources/messages_fr.properties", "a=Ouvrir\nb=Ouvrir\n")

        val plan = KeyMerge.plan(project, null, "b", "a")
        Assertions.assertNull(plan.refusal)
        KeyMerge.apply(project, plan)

        Assertions.assertEquals("a=Open\n# Last\nc=C\n", textOf(en))
        Assertions.assertEquals("a=Ouvrir", textOf(fr).trim())
    }

    @Test
    fun `a call that cannot be rewritten refuses the merge and is named`() = myFixture.runWithConfig(config) {
        locales("""{"form": {"save": "Save"}, "button": {"save": "Save"}}""", """{"form": {"save": "OK"}, "button": {"save": "OK"}}""")
        addFileToProject(
            "src/Prefix.tsx",
            "import { useTranslation } from 'react-i18next';\nexport const C = () => { const { t } = useTranslation('common', { keyPrefix: 'button' }); return t('save'); };"
        )

        val refusal = KeyMerge.plan(project, null, "common:button.save", "common:form.save").refusal

        Assertions.assertTrue(refusal != null && "Prefix.tsx:2" in refusal, "$refusal")
    }

    @Test
    fun `a key a runtime key may reach is not merged`() = myFixture.runWithConfig(config) {
        locales("""{"form": {"save": "Save"}, "button": {"save": "Save"}}""", """{"form": {"save": "OK"}, "button": {"save": "OK"}}""")
        addFileToProject("src/App.tsx", "const a = t(`common:button.\${kind}`);")

        val refusal = KeyMerge.plan(project, null, "common:button.save", "common:form.save").refusal

        Assertions.assertTrue(refusal != null && "runtime" in refusal, "$refusal")
    }

    @Test
    fun `the merge is offered on a duplicate only when every locale agrees`() = myFixture.runWithConfig(config) {
        val (en, _) = locales(
            """{"a": "Open", "b": "Open", "c": "Open"}""",
            """{"a": "Ouvrir", "b": "Ouvrir", "c": "Ouvert"}""",
        )
        myFixture.enableInspections(DuplicateTranslationValueInspection())
        myFixture.configureFromExistingVirtualFile(en.virtualFile)
        fun offeredOn(key: String): List<String> {
            myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("\"$key\"") + 1)
            return myFixture.filterAvailableIntentions("Merge into").map { it.text }
        }

        Assertions.assertEquals(listOf("Merge into 'common:b'…"), offeredOn("a"))
        Assertions.assertEquals(emptyList<String>(), offeredOn("c"))
    }
}
