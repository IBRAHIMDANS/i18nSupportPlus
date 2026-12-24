package com.ibrahimdans.i18n.plugin.ide.actions

import com.ibrahimdans.i18n.plugin.ide.actions.i18nize.I18nizePreviewModel
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.waitForAsyncWork
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.TestDialogManager.setTestInputDialog
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Batch extraction replaces each literal only once its key has been created, so every
 * replacement lands after the ones before it have already changed the text. The ranges used
 * to be plain offsets computed up front, and the second literal of a file was overwritten at
 * the position the first one used to end.
 */
class BatchExtractI18nActionTest : ExtractionTestBase() {

    @Test
    fun extractsSeveralLiteralsOfTheSameFile() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", "{}")
        myFixture.configureByText(
            "batch.js",
            """
                export const greet = (i18n) => {
                    return "Hello";
                };
                export const leave = (i18n) => {
                    return "Goodbye everyone";
                };
            """.trimIndent()
        )
        val action = BatchExtractI18nAction()
        val candidates = ReadAction.compute<List<Candidate>, RuntimeException> {
            action.collectCandidates(myFixture.file)
        }
        assertEquals(listOf("Hello", "Goodbye everyone"), candidates.map { it.originalText })

        acceptDefaultValues()
        action.extract(project, myFixture.editor, candidates.zip(listOf("test:greeting.hello", "test:greeting.goodbye")))
        waitForAsyncWork()

        myFixture.checkResult(
            """
                export const greet = (i18n) => {
                    return i18n.t('test:greeting.hello');
                };
                export const leave = (i18n) => {
                    return i18n.t('test:greeting.goodbye');
                };
            """.trimIndent()
        )
        val translations = ReadAction.compute<String, RuntimeException> {
            PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir("assets/test.json"))!!.text
        }
        assertTrue(translations.contains("\"hello\": \"Hello\""), translations)
        assertTrue(translations.contains("\"goodbye\": \"Goodbye everyone\""), translations)
    }

    /** The candidates of a component written in a file named [name]. */
    private fun candidatesIn(name: String, code: String): List<Candidate> {
        myFixture.configureByText(name, code.trimIndent())
        return ReadAction.compute<List<Candidate>, RuntimeException> {
            BatchExtractI18nAction().collectCandidates(myFixture.file)
        }
    }

    /** The texts *Hardcoded text in JSX* reports are offered too, once per tag, in file order. */
    @Test
    fun jsxTextsAndVisibleAttributesAreCandidates() = myFixture.runWithConfig(config("json")) {
        val candidates = candidatesIn(
            "Menu.tsx",
            """
                export const Menu = () => <nav><img alt="Logo" className="logo"/><p>Go <b>home</b></p><p>Save</p><code>npm</code><p>—</p></nav>;
            """
        )
        // `Go` sits in a tag holding another tag, `npm` is code and `—` no text: all left out, as
        // the inspection leaves them out.
        assertEquals(listOf("Logo", "home", "Save"), candidates.map { it.originalText })
    }

    @Test
    fun aJsxTextKeepsItsVariables() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", "{}")
        val candidates = candidatesIn(
            "Greeting.tsx",
            """
                export const Greeting = ({ name }: any) => <p>Hello {name}</p>;
            """
        )
        assertEquals(listOf("Hello {{name}}"), candidates.map { it.originalText })

        acceptDefaultValues()
        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("test:greeting")))
        waitForAsyncWork()

        myFixture.checkResult("export const Greeting = ({ name }: any) => <p>{i18n.t('test:greeting', { name })}</p>;")
        assertTrue(translationsText("assets/test.json").contains("\"greeting\": \"Hello {{name}}\""))
    }

    @Test
    fun aFileWithoutJsxKeepsItsLiteralsOnly() = myFixture.runWithConfig(config("json")) {
        val candidates = candidatesIn("labels.ts", "export const label = 'Save';")
        assertEquals(listOf("Save"), candidates.map { it.originalText })
    }

    private fun candidatesOf(code: String): List<Candidate> {
        myFixture.configureByText("batch.js", code.trimIndent())
        return ReadAction.compute<List<Candidate>, RuntimeException> {
            BatchExtractI18nAction().collectCandidates(myFixture.file)
        }
    }

    private fun translationsText(path: String): String = ReadAction.compute<String, RuntimeException> {
        PsiManager.getInstance(project).findFile(myFixture.findFileInTempDir(path))!!.text
    }

    /** The translation value dialog of each key: left empty, the literal's text is written. */
    private fun acceptDefaultValues() = answerValues { "" }

    private fun answerValues(answer: () -> String?) = setTestInputDialog(object : TestInputDialog {
        override fun show(message: String): String? = answer()
        override fun show(message: String, validator: InputValidator?): String? = answer()
    })

    private val twoTexts = """
        export const a = (i18n) => "Hello";
        export const b = (i18n) => "Goodbye";
    """.trimIndent()

    /** `menu` is a text: `menu.open` cannot be written under it, and the code must not point at it. */
    @Test
    fun aKeyUnderAnExistingTextLeavesTheCodeAsItIs() = myFixture.runWithConfig(config("json")) {
        val content = """{"menu": "Menu"}"""
        myFixture.addFileToProject("assets/test.json", content)
        val candidates = candidatesOf(twoTexts)
        acceptDefaultValues()

        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("test:menu.open", "test:goodbye")))
        waitForAsyncWork()

        myFixture.checkResult(twoTexts.replace("\"Goodbye\"", "i18n.t('test:goodbye')"))
        val translations = translationsText("assets/test.json")
        assertTrue(translations.contains("\"menu\": \"Menu\""), translations)
        assertFalse(translations.contains("Hello"), translations)
    }

    @Test
    fun cancellingAValueWritesNothingOfTheBatch() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", "{}")
        val candidates = candidatesOf(twoTexts)
        val answers = ArrayDeque(listOf("Hi", null))
        answerValues { answers.removeFirst() }

        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("test:hello", "test:goodbye")))
        waitForAsyncWork()

        assertTrue(answers.isEmpty())
        myFixture.checkResult(twoTexts)
        assertEquals("{}", translationsText("assets/test.json"))
    }

    @Test
    fun oneUndoRevertsTheWholeBatch() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", """{"save": "Save"}""")
        val code = twoTexts + "\nexport const c = (i18n) => \"Save\";"
        val (hello, goodbye, save) = candidatesOf(code)
        acceptDefaultValues()

        BatchExtractI18nAction().extract(
            project, myFixture.editor,
            listOf(hello to "test:hello", goodbye to "test:goodbye", save.copy(existingKeys = listOf("test:save")) to "test:save")
        )
        waitForAsyncWork()
        listOf("test:hello", "test:goodbye", "test:save").forEach {
            assertTrue("i18n.t('$it')" in myFixture.editor.document.text, myFixture.editor.document.text)
        }

        UndoManager.getInstance(project).undo(FileEditorManager.getInstance(project).selectedEditor!!)
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        myFixture.checkResult(code)
        assertEquals("""{"save": "Save"}""", translationsText("assets/test.json"))
    }

    @Test
    fun severalKeysOfAGroupGoToAnEmptyYamlFile() = extractsToAnEmptyYamlFile("ref.", listOf("ref:", "hello: Hello", "goodbye: Goodbye"))

    @Test
    fun severalKeysGoToAnEmptyYamlFile() = extractsToAnEmptyYamlFile("", listOf("hello: Hello", "goodbye: Goodbye"))

    private fun extractsToAnEmptyYamlFile(group: String, expected: List<String>) = myFixture.runWithConfig(config("yml")) {
        myFixture.addFileToProject("assets/test.yml", "")
        val candidates = candidatesOf(twoTexts)
        acceptDefaultValues()

        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("test:${group}hello", "test:${group}goodbye")))
        waitForAsyncWork()

        val lines = translationsText("assets/test.yml").lines().filter { it.isNotBlank() }
        assertEquals(expected, lines.map { it.trim() })
        val (hello, goodbye) = lines.takeLast(2).map { line -> line.takeWhile { it == ' ' } }
        Assertions.assertEquals(hello, goodbye, "both keys on the same level")
    }

    private fun previewOf(candidates: List<Candidate>): I18nizePreviewModel =
        ReadAction.compute<I18nizePreviewModel, RuntimeException> { BatchExtractI18nAction().preview(candidates, myFixture.file) }

    /** The preview refuses a key that cannot be written, and says when one holds another text. */
    @Test
    fun thePreviewChecksTheKeysTyped() = myFixture.runWithConfig(config("json").copy(defaultNs = "common")) {
        myFixture.addFileToProject("locales/en/common.json", """{"menu": "Menu", "actions": {"save": "Save"}}""")
        val model = previewOf(candidatesOf(twoTexts))
        val (hello, goodbye) = model.rows
        assertEquals(I18nizePreviewModel.Status.NEW, hello.status())

        hello.key = "menu.open"
        assertEquals(I18nizePreviewModel.Status.CONFLICT, hello.status())
        assertEquals(ExtractKeyModel.Conflict.LeafAsParent("menu"), hello.conflict())
        assertEquals(hello, model.firstError())
        hello.key = "common:actions"
        assertEquals(ExtractKeyModel.Conflict.GroupAsLeaf("actions"), hello.conflict())
        hello.key = "actions.save"
        assertEquals(I18nizePreviewModel.Status.TAKEN, hello.status())

        hello.key = "greeting"
        goodbye.key = "greeting.end"
        assertEquals(I18nizePreviewModel.Status.CONFLICT, hello.status())
        goodbye.selected = false
        assertEquals(I18nizePreviewModel.Status.NEW, hello.status())
    }

    /** The first key creates the file of the namespace, the others join it. */
    @Test
    fun severalKeysOfANamespaceWithoutFileAreAllWritten() = myFixture.runWithConfig(config("json")) {
        val candidates = candidatesOf(twoTexts)
        acceptDefaultValues()

        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("fresh:hello", "fresh:goodbye")))
        waitForAsyncWork()
        waitForAsyncWork()

        myFixture.checkResult(twoTexts.replace("\"Hello\"", "i18n.t('fresh:hello')").replace("\"Goodbye\"", "i18n.t('fresh:goodbye')"))
        val translations = translationsText("fresh.json")
        assertTrue("\"hello\": \"Hello\"" in translations && "\"goodbye\": \"Goodbye\"" in translations, translations)
    }

    private val accountComponent = """
        import { useTranslation } from 'react-i18next';
        export function Account() {
            const { t } = useTranslation('account');
            return <p>Delete</p>;
        }
    """.trimIndent()

    /** The `t` of the hook reads `account`: the key goes there, not to the default namespace. */
    @Test
    fun aKeyGoesToTheNamespaceOfItsHook() = myFixture.runWithConfig(config("json").copy(defaultNs = "common")) {
        myFixture.addFileToProject("locales/en/account.json", "{}")
        myFixture.addFileToProject("locales/en/common.json", "{}")
        val candidates = candidatesIn("Account.tsx", accountComponent)
        acceptDefaultValues()

        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("remove")))
        waitForAsyncWork()

        myFixture.checkResult(accountComponent.replace("Delete", "{t('remove')}"))
        assertTrue("\"remove\": \"Delete\"" in translationsText("locales/en/account.json"))
        assertEquals("{}", translationsText("locales/en/common.json"))
    }

    /** A key of the default namespace, reused under another hook, says its namespace. */
    @Test
    fun aDefaultNamespaceKeyReusedUnderAHookIsQualified() = myFixture.runWithConfig(config("json").copy(defaultNs = "common")) {
        myFixture.addFileToProject("locales/en/account.json", "{}")
        myFixture.addFileToProject("locales/en/common.json", """{"delete": "Delete"}""")
        val candidates = candidatesIn("Account.tsx", accountComponent)
        val found = ReadAction.compute<List<Candidate>, RuntimeException> {
            BatchExtractI18nAction().withExistingKeys(candidates, myFixture.file)
        }

        BatchExtractI18nAction().extract(project, myFixture.editor, found.map { it to it.proposedKey })
        waitForAsyncWork()

        myFixture.checkResult(accountComponent.replace("Delete", "{t('common:delete')}"))
        assertEquals("{}", translationsText("locales/en/account.json"))
    }

    @Test
    fun aTextAlreadyTranslatedIsProposedItsKey() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        val candidates = candidatesOf(
            """
                export const a = (i18n) => "Save";
                export const b = (i18n) => "Cancel";
            """
        )
        val found = ReadAction.compute<List<Candidate>, RuntimeException> {
            BatchExtractI18nAction().withExistingKeys(candidates, myFixture.file)
        }
        assertEquals(listOf("common:actions.save", "cancel"), found.map { it.proposedKey })
        assertEquals(listOf(listOf("common:actions.save"), emptyList()), found.map { it.existingKeys })
    }

    @Test
    fun anExistingKeyIsReusedWithoutWritingTheTranslations() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", """{"actions": {"save": "Save"}}""")
        val candidates = candidatesOf(
            """
                export const a = (i18n) => "Save";
                export const b = (i18n) => "Goodbye";
            """
        )
        val save = candidates[0].copy(existingKeys = listOf("test:actions.save"))
        acceptDefaultValues()
        BatchExtractI18nAction().extract(
            project, myFixture.editor,
            listOf(save to "test:actions.save", candidates[1] to "test:greeting.goodbye")
        )
        waitForAsyncWork()

        myFixture.checkResult(
            """
                export const a = (i18n) => i18n.t('test:actions.save');
                export const b = (i18n) => i18n.t('test:greeting.goodbye');
            """.trimIndent()
        )
        val translations = translationsText("assets/test.json")
        assertEquals(1, Regex("\"Save\"").findAll(translations).count(), translations)
        assertTrue(translations.contains("\"goodbye\": \"Goodbye\""), translations)
    }

    @Test
    fun literalsSharingAKeyCreateItOnce() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", "{}")
        val candidates = candidatesOf(
            """
                export const a = (i18n) => "Hello";
                export const b = (i18n) => "Hello";
            """
        )
        Assertions.assertEquals(candidates[0].proposedKey, candidates[1].proposedKey, "The same text proposes the same key")
        acceptDefaultValues()
        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.map { it to "test:greeting.hello" })
        waitForAsyncWork()

        myFixture.checkResult(
            """
                export const a = (i18n) => i18n.t('test:greeting.hello');
                export const b = (i18n) => i18n.t('test:greeting.hello');
            """.trimIndent()
        )
        val translations = translationsText("assets/test.json")
        assertEquals(1, Regex("\"hello\"").findAll(translations).count(), translations)
    }

    /**
     * A key typed by hand that already exists with another text — not one of the keys the row
     * was offered: the literal is replaced, and the existing translation is never overwritten.
     */
    @Test
    fun anExistingKeyTypedByHandKeepsItsTranslation_json() =
        existingKeyTypedByHand("json", "assets/test.json", """{"ref": {"save": "Save"}}""")

    @Test
    fun anExistingKeyTypedByHandKeepsItsTranslation_yaml() =
        existingKeyTypedByHand("yml", "assets/test.yml", "ref:\n  save: Save\n")

    private fun existingKeyTypedByHand(ext: String, path: String, content: String) = myFixture.runWithConfig(config(ext)) {
        myFixture.addFileToProject(path, content)
        val candidates = candidatesOf(
            """
                export const cancel = (i18n) => {
                    return "Cancel";
                };
            """
        )
        assertEquals(emptyList<String>(), candidates.single().existingKeys)
        acceptDefaultValues()
        BatchExtractI18nAction().extract(project, myFixture.editor, candidates.zip(listOf("test:ref.save")))
        waitForAsyncWork()

        myFixture.checkResult(
            """
                export const cancel = (i18n) => {
                    return i18n.t('test:ref.save');
                };
            """.trimIndent()
        )
        assertEquals(content, translationsText(path))
    }

    /** The literals of a concatenation are one message: offered, and replaced, once. */
    @Test
    fun aConcatenationIsOneCandidate() {
        val candidates = candidatesOf("export const greeting = (user) => 'Hello ' + user.name + '!';")
        assertEquals(listOf("Hello {{name}}!"), candidates.map { it.originalText })
    }

    /** A hook's namespace and a `{ ns }` option are code: extracting them breaks the call, so they are not offered. */
    @Test
    fun aHookNamespaceIsNotACandidate() = myFixture.runWithConfig(config("json")) {
        val candidates = candidatesIn(
            "Account.tsx",
            """
                import { useTranslation } from 'react-i18next';
                export function Account() {
                    const { t } = useTranslation('account');
                    const options = { ns: 'x' };
                    return <p>Save</p>;
                }
            """
        )
        assertEquals(listOf("Save"), candidates.map { it.originalText })
    }

    /** A URL is offered, unchecked, with the reason; a message is checked. */
    @Test
    fun aUrlStartsUncheckedWithItsReason() = myFixture.runWithConfig(config("json")) {
        val candidates = candidatesOf(
            """
                export const home = 'https://example.com';
                export const label = 'Save';
            """
        )
        assertEquals(listOf("https://example.com", "Save"), candidates.map { it.originalText })
        val (url, save) = previewOf(candidates).rows

        assertFalse(url.selected)
        assertEquals(PluginBundle.message("action.i18nize.reason.url"), url.entry.uncheckedReason?.message())
        assertTrue(save.selected)
        assertNull(save.entry.uncheckedReason)
    }

    /** react-intl: a string with no `useIntl()` in scope is listed, unchecked with the reason, and never replaced. */
    @Test
    fun aRefusedStringIsShownButNotReplaced() = myFixture.runWithConfig(config("json")) {
        myFixture.addFileToProject("assets/test.json", "{}")
        val code = "import { useIntl } from 'react-intl';\nexport function label() {\n    return 'Save changes';\n}"
        val candidates = candidatesIn("label.js", code)
        val refused = candidates.single()
        assertTrue(refused.refusal != null, "$refused")
        val row = previewOf(candidates).rows.single()
        assertFalse(row.selected)
        assertFalse(row.selectable)
        assertEquals(refused.refusal, row.entry.refusal)

        acceptDefaultValues()
        BatchExtractI18nAction().extract(project, myFixture.editor, listOf(refused to "test:save"))
        waitForAsyncWork()

        myFixture.checkResult(code)
    }
}
