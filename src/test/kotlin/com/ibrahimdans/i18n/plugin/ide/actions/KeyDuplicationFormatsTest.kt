package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** *Duplicate Key…* in every format: the copy is written as the format writes it, or the refusal is told and nothing changes. */
class KeyDuplicationFormatsTest : PlatformBaseTest() {

    private fun textOf(file: PsiFile): String = PsiDocumentManager.getInstance(project).getDocument(file)!!.text

    private fun duplicate(key: String, name: String): List<String> {
        val told = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                told += notification.content
            }
        })
        val (duplication, copies) = ReadAction.compute<_, RuntimeException> { KeyDuplication(project, null, key).let { it to it.copiesAs(name) } }
        assertEquals(null, duplication.refusal(name))
        duplication.write(copies)
        return told
    }

    @Test
    fun yaml() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = addFileToProject("locales/en/common.yml", "menu:\n  # The start\n  home: \"Home: 1\"\nlast: x\n")
        assertEquals(emptyList<String>(), duplicate("common:menu.home", "menu.start"))
        assertEquals("menu:\n  # The start\n  home: \"Home: 1\"\n  start: \"Home: 1\"\nlast: x\n", textOf(en).replace("'Home: 1'", "\"Home: 1\""))
    }

    @Test
    fun properties() = myFixture.runWithConfig(Config()) {
        val en = addFileToProject("src/main/resources/messages.properties", "user.name=Name\n")
        val fr = addFileToProject("src/main/resources/messages_fr.properties", "user.name=Nom\n")
        assertEquals(emptyList<String>(), duplicate("user.name", "user.label"))
        assertEquals(listOf("user.name=Name", "user.label=Name"), textOf(en).trim().lines())
        assertEquals(listOf("user.name=Nom", "user.label=Nom"), textOf(fr).trim().lines())
    }

    @Test
    fun textsWithQuotesAndLineBreaks() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val en = addFileToProject("locales/en/common.json", """{"a": "Say \"hi\"\n\\ {{name}} é"}""")
        duplicate("common:a", "b")
        assertEquals(2, Regex(Regex.escape("""Say \"hi\"\n\\ {{name}} é""")).findAll(textOf(en)).count(), textOf(en))
    }

    @Test
    fun flatKeys() = myFixture.runWithConfig(Config(defaultNs = "translation", flatKeys = true)) {
        val en = addFileToProject("locales/en/common.json", """{"app.title": "Title"}""")
        duplicate("common:app.title", "app.name")
        assertEquals("""{"app.title":"Title","app.name":"Title"}""", textOf(en).replace(Regex("\\s"), ""))
    }

    /** Written or refused, never an exception, and never one locale without the other being told. */
    @Test
    fun theOtherFormatsWriteOrSayWhy() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        val files = mapOf(
            "title" to addFileToProject("lang/en/messages.php", "<?php\n\nreturn [\n    'title' => 'Title',\n];\n"),
            "hello" to addFileToProject("lib/l10n/app_en.arb", """{"@@locale": "en", "hello": "Hello", "@hello": {"description": "x"}}"""),
        )
        val keys = ReadAction.compute<Set<String>, RuntimeException> { TranslationDataLoader.loadAllTranslations(project).keys }
        for ((name, file) in files) {
            val key = keys.first { it.substringAfterLast(':') == name }
            val before = textOf(file)
            val told = duplicate(key, "copied")
            assertEquals(told.isEmpty(), "copied" in textOf(file), "$name: $told\n${textOf(file)}")
            if (told.isNotEmpty()) assertEquals(before, textOf(file))
        }
    }

    @Test
    fun gettext() = myFixture.runWithConfig(Config(gettext = true, defaultNs = "messages")) {
        val po = addFileToProject("src/locales/fr/messages.po", "msgid \"\"\nmsgstr \"\"\n\nmsgid \"Save\"\nmsgstr \"Enregistrer\"\n")
        val key = ReadAction.compute<Set<String>, RuntimeException> { TranslationDataLoader.loadAllTranslations(project).keys }.let { all -> all.firstOrNull { it.endsWith("Save") } ?: error("keys: $all") }
        val told = duplicate(key, "Keep")
        assertEquals(told.isEmpty(), "msgid \"Keep\"\nmsgstr \"Enregistrer\"" in textOf(po), "$told\n${textOf(po)}")
    }
}
