package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.WriteResult
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TranslationDataLoader
import com.ibrahimdans.i18n.plugin.utils.localeLabel
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** The writes of an import and of *Sync Keys*: one command for every file, each value told as written or refused. */
class TranslationBatchTest : PlatformBaseTest() {

    private val english = """{"title": "Title"}"""
    private val french = """{"title": "Titre"}"""

    private fun textOf(path: String): String = FileDocumentManager.getInstance().getDocument(myFixture.findFileInTempDir(path))!!.text

    /** Writes [values], `locale to key`, each as `New`. */
    private fun write(vararg values: Pair<String, String>): List<WriteResult> {
        val sources = TranslationDataLoader.findSources(project).associateBy { it.localeLabel() }
        val entries = values.map { (locale, key) -> TranslationBatch.Entry(sources.getValue(locale), KeysSynchronizer().buildFullKey(key), "New") }
        return TranslationBatch.write(project, entries, "Batch")
    }

    @Test
    fun `one undo takes every file back`() {
        addFileToProject("locales/en/common.json", english)
        addFileToProject("locales/fr/common.json", french)

        Assertions.assertEquals(listOf(WriteResult.WRITTEN, WriteResult.WRITTEN), write("en" to "common:title", "fr" to "common:title"))
        Assertions.assertTrue("New" in textOf("locales/en/common.json") && "New" in textOf("locales/fr/common.json"))
        UndoManager.getInstance(project).undo(null)

        Assertions.assertEquals(english, textOf("locales/en/common.json"))
        Assertions.assertEquals(french, textOf("locales/fr/common.json"))
    }

    /** The first write into it stopped the batch halfway, the files after it left without their values. */
    @Test
    fun `a read-only file takes none of its values, the others all of theirs`() {
        val readOnly = addFileToProject("locales/en/common.json", english).virtualFile
        addFileToProject("locales/fr/common.json", french)
        WriteAction.runAndWait<Exception> { readOnly.isWritable = false }
        try {
            Assertions.assertEquals(listOf(WriteResult.READ_ONLY, WriteResult.WRITTEN), write("en" to "common:title", "fr" to "common:title"))
        } finally {
            WriteAction.runAndWait<Exception> { readOnly.isWritable = true }
        }

        Assertions.assertEquals(english, textOf("locales/en/common.json"))
        Assertions.assertTrue("New" in textOf("locales/fr/common.json"), textOf("locales/fr/common.json"))
    }

    @Test
    fun `a value on a group of keys is refused, those around it written`() {
        addFileToProject("locales/en/common.json", """{"menu": {"home": "Home"}, "title": "Title"}""")

        Assertions.assertEquals(listOf(WriteResult.CONFLICT, WriteResult.WRITTEN), write("en" to "common:menu", "en" to "common:title"))
        Assertions.assertTrue("\"home\": \"Home\"" in textOf("locales/en/common.json"), textOf("locales/en/common.json"))
    }
}
