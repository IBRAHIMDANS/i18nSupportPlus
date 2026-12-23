package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.ide.usages.KeyUsageCounts
import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.inspection.UnusedTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.ide.toolwindow.TableViewModel
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.json.psi.JsonProperty
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Baseline: in the test environment no IDE-level references are configured for
// ReferencesSearch, so pure ReferencesSearch returns null for all properties.
// The inspection also checks the plugin's own TranslationToCodeReference (nameElement.references),
// which DOES work in tests when a code file is present — see testJsonKeyWithCodeReferenceNotFlagged.
class UnusedTranslationKeyInspectionTest : PlatformBaseTest() {

    private companion object {
        const val UNUSED_MSG = "No reference to this key found in code"
    }

    private fun unusedWarnings(content: String, fileName: String = "en.json"): List<String> {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        myFixture.configureByText(fileName, content)
        return myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it == UNUSED_MSG }
    }

    private fun unusedWarningsFromFile(content: String, relativePath: String): List<String> {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        val file = myFixture.addFileToProject(relativePath, content)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        return myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it == UNUSED_MSG }
    }

    /** While the code's usages are being read, a key the code does not name yet is not reported: it may be used. */
    @Test
    fun testNothingIsReportedBeforeTheUsagesAreRead() {
        val service = CodeUsageIndexService.getInstance(project)
        service.forget()
        service.holdBuilds = true
        try {
            assertTrue(unusedWarnings("""{"greeting": "Hello!"}""").isEmpty())
        } finally {
            service.holdBuilds = false
        }
        assertEquals(1, unusedWarnings("""{"greeting": "Hello!"}""").size)
    }

    /** A build that fails is not tried again on every pass: once, until the code or the settings change. */
    @Test
    fun testAFailingBuildIsTriedOnce() {
        val service = CodeUsageIndexService.getInstance(project)
        service.forget()
        service.buildFailure = { IllegalStateException("build failed for the test") }
        try {
            myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
            myFixture.configureByText("en.json", """{"greeting": "Hello!"}""")
            assertTrue(myFixture.doHighlighting().none { it.description == UNUSED_MSG })
            // Asked again with nothing changed, as the next passes would: the failed build is not tried again.
            val before = service.buildsTried()
            repeat(3) { assertFalse(ReadAction.compute<Boolean, RuntimeException> { service.readyForHighlighting() }) }
            assertEquals(0, service.buildsTried() - before)
        } finally {
            service.buildFailure = null
        }
        // The code changes: the build is tried again, and succeeds.
        myFixture.addFileToProject("src/App.js", "export const a = (t) => t('other');")
        assertEquals(1, myFixture.doHighlighting().count { it.description == UNUSED_MSG })
    }

    /** The IDE starts indexing while the usages are read: read again once it is done, nothing else having changed. */
    @Test
    fun testABuildInterruptedByIndexingIsTriedAgain() {
        val service = CodeUsageIndexService.getInstance(project)
        service.forget()
        service.buildFailure = { IndexNotReadyException.create() }
        try {
            assertFalse(ReadAction.compute<Boolean, RuntimeException> { service.readyForHighlighting() })
        } finally {
            service.buildFailure = null
        }
        assertTrue(ReadAction.compute<Boolean, RuntimeException> { service.readyForHighlighting() })
    }

    // JSON — leaf strings are flagged

    @Test
    fun testJsonLeafStringFlagged() {
        val warnings = unusedWarnings("""{"greeting": "Hello!"}""")
        assertTrue(warnings.isNotEmpty())
    }

    /** A Paraglide message file starts with `$schema`: no key, so never an unused one. A nested one still is. */
    @Test
    fun testRootSchemaNotFlagged() {
        val warnings = unusedWarnings("{\"\$schema\": \"https://inlang.com/schema/inlang-message-format\", \"greeting\": \"Hello!\"}")
        assertEquals(1, warnings.size, "only greeting: \$warnings")
        assertEquals(1, unusedWarnings("{\"form\": {\"\$schema\": \"x\"}}").size)
    }

    /** A Paraglide message with variants: the `match` object inside its array holds no key, only the message does. */
    @Test
    fun testPropertiesInsideAnArrayAreNoKeys() {
        val warnings = unusedWarnings(
            "{\"cart\": [{\"selectors\": [\"n\"], \"match\": {\"n=one\": \"One\", \"n=other\": \"Many\"}}]}"
        )
        assertTrue(warnings.isEmpty(), "\$warnings")
    }

    /** Paraglide's inlang settings configure the project: never translation keys, while its message files still are. */
    @Test
    fun testInlangSettingsAreNotTranslations() {
        val settings = """{"baseLocale": "en", "locales": ["en"], "plugin.inlang.messageFormat": {"pathPattern": "./messages/{locale}.json"}}"""
        assertTrue(unusedWarningsFromFile(settings, "project.inlang/settings.json").isEmpty())
        assertEquals(1, unusedWarningsFromFile("""{"hello": "Hello"}""", "messages/en.json").size)
    }

    // A JSON file that is not a translation file: its keys are configuration, never unused keys.
    // A headless run (Qodana, inspect.sh) inspects every file of the project, not only the open ones.

    @Test
    fun testConfigurationJsonNotFlagged() {
        assertTrue(unusedWarnings("""{"name": "app", "scripts": {"build": "vite build"}}""", "package.json").isEmpty())
        assertTrue(unusedWarnings("""{"compilerOptions": {"strict": "true"}}""", "tsconfig.json").isEmpty())
    }

    /**
     * A project saying where its translations are: a JSON file elsewhere is not one. (The file under
     * the root cannot be checked here: the fixture's VFS paths do not start with the project's
     * `basePath`, so no file is ever under a configured `translationsRoot` in a light test.)
     */
    @Test
    fun testJsonOutsideTheConfiguredRootNotFlagged() = myFixture.runWithConfig(Config(translationsRoot = "locales")) {
        assertTrue(unusedWarningsFromFile("""{"title": "Hello"}""", "fixtures/data.json").isEmpty())
    }

    /** `./` names no root, as the scan reads it: the project is checked as one without a root. */
    @Test
    fun testDotSlashRootChecksLikeNoRoot() {
        val withoutRoot = unusedWarningsFromFile("""{"title": "Hello"}""", "fixtures/data.json").size
        myFixture.runWithConfig(Config(translationsRoot = "./")) {
            assertEquals(withoutRoot, unusedWarningsFromFile("""{"title": "Hello"}""", "fixtures/other.json").size)
        }
        assertEquals(1, withoutRoot)
    }

    // JSON — object-valued properties are skipped (only leaves are leaf strings)

    @Test
    fun testJsonObjectValueNotFlagged() {
        // "root" → value is JsonObject → skipped; "key" → value is string → flagged
        val warnings = unusedWarnings("""{"root": {"key": "value"}}""")
        assertEquals(1, warnings.size)
    }

    @Test
    fun testJsonMultipleLeafsFlagged() {
        val warnings = unusedWarnings("""{"a": "one", "b": "two", "c": "three"}""")
        assertEquals(3, warnings.size)
    }

    // YAML — scalar values are flagged

    @Test
    fun testYamlScalarFlagged() {
        val warnings = unusedWarningsFromFile("greeting: Hello!", "en.yaml")
        assertTrue(warnings.isNotEmpty())
    }

    // YAML — mapping-valued keys are skipped (only leaf scalars are flagged)

    @Test
    fun testYamlNestedMappingNotFlagged() {
        val content = """
            nested:
              key: value
        """.trimIndent()
        val warnings = unusedWarningsFromFile(content, "en.yaml")
        // "nested" → mapping value → skipped; "key" → scalar → flagged
        assertEquals(1, warnings.size)
    }

    // JSON — a key that has a code reference is NOT flagged

    @Test
    fun testJsonKeyWithCodeReferenceNotFlagged() {
        // Add a PHP code file that calls t('test:greeting'), establishing a reference to the "greeting" key
        addFileToProject("src/App.php", "<?php echo t('test:greeting');")
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        val jsonFile = addFileToProject(
            "assets/test.json",
            """{"greeting": "Hello!", "unused": "World"}"""
        )
        myFixture.configureFromExistingVirtualFile(jsonFile.virtualFile)
        val warnings = myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it == UNUSED_MSG }
        // "greeting" is referenced in PHP code → must NOT be flagged
        // "unused" has no code reference → must be flagged
        assertEquals(1, warnings.size)
    }

    // Quick fix — deleting a property must also remove its separating comma,
    // whatever its position, or the JSON file is left corrupted ({,"b":…}).

    /**
     * Applies the "Delete key with no reference found" quick fix at the caret and compares the
     * result ignoring whitespace: the intention infrastructure reformats the
     * modified range (inserting newlines/indent), which is irrelevant here.
     * What must hold is that no dangling comma survives — `{,"b":…}` would
     * still differ from the expected text once whitespace is stripped.
     */
    private fun applyDeleteFixAtCaret(content: String, expected: String) {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        myFixture.configureByText("en.json", content)
        val fix = myFixture.getAvailableIntention(PluginBundle.getMessage("inspection.unused.fix.name"))
        assertTrue(fix != null, "quick fix should be offered at caret")
        myFixture.launchAction(fix!!)
        val actual = myFixture.file.text.filterNot { it.isWhitespace() }
        assertEquals(expected.filterNot { it.isWhitespace() }, actual)
    }

    @Test
    fun testDeleteFixOnFirstPropertyKeepsFileValid() {
        applyDeleteFixAtCaret(
            """{"<caret>a":"1","b":"2","c":"3"}""",
            """{"b":"2","c":"3"}"""
        )
    }

    @Test
    fun testDeleteFixOnMiddlePropertyKeepsFileValid() {
        applyDeleteFixAtCaret(
            """{"a":"1","<caret>b":"2","c":"3"}""",
            """{"a":"1","c":"3"}"""
        )
    }

    @Test
    fun testDeleteFixOnLastPropertyKeepsFileValid() {
        applyDeleteFixAtCaret(
            """{"a":"1","b":"2","<caret>c":"3"}""",
            """{"a":"1","b":"2"}"""
        )
    }

    /**
     * The defect the tool window's scan carried, in the editor — where the *Delete* quick fix
     * is one click away and no preview stands between the user and the deletion.
     * `t(`common:status.${kind}`)` writes no name to search for, so both signals the
     * inspection reads come back empty on keys that are in use.
     */
    @Test
    fun `a key reached by a runtime-built key is not reported`() {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        addFileToProject(
            "src/Status.tsx",
            "export const label = (kind: string) => i18n.t(`test:status.\${kind}`);"
        )
        val file = addFileToProject(
            "assets/test.json",
            """{"status":{"pending":"Pending"},"menu":{"home":"Home"}}"""
        )
        myFixture.configureFromExistingVirtualFile(file.virtualFile)

        val flagged = myFixture.doHighlighting()
            .filter { it.description == UNUSED_MSG }
            .map { it.text.trim('"') }

        assertFalse("pending" in flagged, "reached through the dynamic head")
        assertTrue("home" in flagged, "nothing reaches it: still reported")
    }

    // A call site naming the key without leaving a reference on it — #408

    /**
     * A key the index does not find is searched for the references another plugin gives it — once,
     * until the code changes: a pass with no edit since reads the count kept, an edit searches again.
     */
    @Test
    fun testAnotherPluginsReferenceIsSearchedOncePerCodeChange() {
        val code = myFixture.addFileToProject("src/App.js", "export const a = 1;")
        myFixture.addFileToProject("locales/en/common.json", """{"foreign": "Foreign", "dead": "Dead"}""")
        val searched = AtomicInteger()
        var referenced = true
        // Another plugin's reference onto `foreign`, held by the code file: what the platform's search finds.
        ReferencesSearch.EP_NAME.point.registerExtension(object : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
            override fun processQuery(parameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
                val target = parameters.elementToSearch as? JsonProperty ?: return
                if (target.name != "foreign") return
                searched.incrementAndGet()
                if (referenced) consumer.process(PsiReferenceBase.Immediate(code, TextRange(0, 1), target))
            }
        }, testRootDisposable)

        assertEquals(listOf("dead"), unusedIn("locales/en/common.json"))
        val firstPass = searched.get()
        assertTrue(firstPass > 0, "the key the index does not find is searched")
        assertEquals(listOf("dead"), unusedIn("locales/en/common.json"), "the count kept")
        assertEquals(firstPass, searched.get(), "no edit since: nothing searched again")

        referenced = false
        WriteCommandAction.runWriteCommandAction(project) { PsiDocumentManager.getInstance(project).getDocument(code)!!.setText("export const b = 2;") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        assertEquals(listOf("foreign", "dead"), unusedIn("locales/en/common.json"), "searched again after the edit")
        assertTrue(searched.get() > firstPass)
    }

    private fun unusedIn(path: String): List<String> {
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir(path))
        return myFixture.doHighlighting().filter { it.description == UNUSED_MSG }
            .map { myFixture.file.text.substring(it.startOffset, it.endOffset).trim('"') }
    }

    @Test
    fun testKeyUsedUnderAHookKeyPrefixNotFlagged() {
        myFixture.addFileToProject("locales/en/common.json", """{"profile": {"name": "Name", "age": "Age"}}""")
        myFixture.addFileToProject(
            "src/Profile.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const P = () => { const { t } = useTranslation('common', { keyPrefix: 'profile' }); return t('name'); };"
        )
        assertEquals(listOf("age"), unusedIn("locales/en/common.json"))
    }

    /** `t(KEYS.save)` and `t(SAVE)` name the key in a constant: used, in the constant's file. */
    @Test
    fun testKeyPassedThroughAConstantNotFlagged() {
        myFixture.addFileToProject("src/Keys.ts", "export const KEYS = { save: 'common:menu.save' } as const;\nexport const FAR = 'common:menu.far';")
        myFixture.addFileToProject("src/Save.tsx", "import { KEYS, FAR } from './Keys';\nexport const S = (t) => [t(KEYS.save), t(FAR)];")
        val warnings = unusedWarningsFromFile("""{"menu": {"save": "Save", "far": "Far", "unused": "x"}}""", "locales/en/common.json")
        assertEquals(1, warnings.size)
    }

    @Test
    fun testKeyUsedWithAnNsOptionNotFlagged() {
        myFixture.addFileToProject("locales/en/other.json", """{"label": "Label", "hint": "Hint"}""")
        myFixture.addFileToProject(
            "src/Other.tsx",
            "import { useTranslation } from 'react-i18next';\n" +
                "export const O = () => { const { t } = useTranslation('common'); return t('label', { ns: 'other' }); };"
        )
        assertEquals(listOf("hint"), unusedIn("locales/en/other.json"))
    }

    // The JSON plugin's name reference of a same-named property is not a use by the code — #410

    @Test
    fun testTwoLocalesWithoutCodeReportEveryKey() {
        myFixture.addFileToProject("locales/en/common.json", """{"menu": {"home": "Home", "about": "About"}}""")
        myFixture.addFileToProject("locales/fr/common.json", """{"menu": {"home": "Accueil", "about": "À propos"}}""")
        assertEquals(listOf("home", "about"), unusedIn("locales/en/common.json"))
    }

    /**
     * `t([`common:errors.${code}`, 'common:fallback.unknown'])`: the fallback key is used though no call
     * names it first, and the template's head reaches `errors.*`; only `spare` is unused.
     */
    @Test
    fun testKeysOfAKeyArrayNotFlagged() {
        myFixture.addFileToProject(
            "locales/en/common.json",
            """{"errors": {"timeout": "Timeout"}, "fallback": {"unknown": "Unknown error", "spare": "Spare"}}"""
        )
        myFixture.addFileToProject(
            "src/Error.js",
            "export const message = (t, code) => t([`common:errors.\${code}`, 'common:fallback.unknown']);"
        )
        assertEquals(listOf("spare"), unusedIn("locales/en/common.json"))
    }

    /**
     * `t(`errors.${'$'}{code}`)` under the default namespace: the usual message per error code. Its
     * head is a bare first segment, once left out as a word too common to search for, so every
     * `errors.*` was reported with a *Delete* quick fix one click away.
     */
    @Test
    fun testKeysUnderAOneSegmentDynamicKeyOfTheDefaultNamespaceNotFlagged() {
        myFixture.addFileToProject(
            "locales/en/translation.json",
            """{"errors": {"timeout": "Timeout", "denied": "Denied"}, "menu": {"home": "Home"}}"""
        )
        myFixture.addFileToProject("src/Error.js", "export const message = (t, code) => t(`errors.\${code}`);")
        assertEquals(listOf("home"), unusedIn("locales/en/translation.json"))
    }

    @Test
    fun testOneSegmentDynamicKeyInAKeyArrayNotFlagged() {
        myFixture.addFileToProject(
            "locales/en/translation.json",
            """{"errors": {"timeout": "Timeout", "unknown": "Unknown"}, "menu": {"home": "Home"}}"""
        )
        myFixture.addFileToProject(
            "src/Error.js",
            "export const message = (t, code) => t([`errors.\${code}`, 'errors.unknown']);"
        )
        assertEquals(listOf("home"), unusedIn("locales/en/translation.json"))
    }

    /** `errors` written as a plain word, or as an object in code, reaches no key. */
    @Test
    fun testFirstSegmentAsAPlainWordProtectsNothing() {
        myFixture.addFileToProject("locales/en/translation.json", """{"errors": {"timeout": "Timeout"}}""")
        myFixture.addFileToProject(
            "src/Form.js",
            "export const check = (form, n) => { form.errors.push(n); return `errors: \${n}`; };"
        )
        assertEquals(listOf("timeout"), unusedIn("locales/en/translation.json"))
    }

    /** The one-segment head names no namespace: it reaches the default namespace, not `auth`. */
    @Test
    fun testOneSegmentDynamicKeyDoesNotReachAnotherNamespace() {
        myFixture.addFileToProject("locales/en/auth.json", """{"errors": {"timeout": "Timeout"}}""")
        myFixture.addFileToProject("src/Error.js", "export const message = (t, code) => t(`errors.\${code}`);")
        assertEquals(listOf("timeout"), unusedIn("locales/en/auth.json"))
    }

    @Test
    fun testSameNamedPropertyOfAnUnrelatedJsonFileIsNotAUsage() {
        myFixture.addFileToProject("locales/en/common.json", """{"title": "Title", "home": "Home"}""")
        myFixture.addFileToProject("config/site.json", """{"title": "unrelated"}""")
        myFixture.addFileToProject("src/App.js", "export const a = (t) => t('common:home');")
        assertEquals(listOf("title"), unusedIn("locales/en/common.json"))
    }

    // A file named after its locale (`messages/en.json`: next-intl, vue-i18n, Paraglide) holds keys of the default
    // namespace: the table reads `common.save`, and the inspection must decide on the same key, not on `en:common.save`.

    private val localeNamedCatalog =
        """{"common": {"save": "Save", "cancel": "Cancel", "dead": "Dead", "status": {"ok": "OK"}}, "errors": {"timeout": "Timed out"}}"""

    /** The keys of `messages/en.json` the inspection reports, then those the table counts at zero, by last segment. */
    private fun localeNamedVerdicts(): Pair<Set<String>, Set<String>> {
        addFileToProject("messages/en.json", localeNamedCatalog)
        addFileToProject("src/Save.ts", "export const save = (t: (k: string) => string) => t('common.save');")
        addFileToProject("src/Status.ts", "export const status = (t: (k: string) => string, kind: string) => t(`common.status.${'$'}{kind}`);")
        addFileToProject(
            "src/Cancel.tsx",
            "import { useTranslations } from 'next-intl';\n" +
                "export default function Cancel() { const t = useTranslations('common'); return t('cancel'); }",
        )
        val reported = unusedIn("messages/en.json").toSet()
        val viewModel = TableViewModel()
        val counted = KeyUsageCounts.count(project, viewModel.loadRows(project))
        val orphans = counted.filter { it.usageCount == 0 }.map { it.key.substringAfterLast('.') }.toSet()
        return reported to orphans
    }

    @Test
    fun testLocaleNamedFileIsDecidedOnTheKeyTheTableReads() = myFixture.runWithConfig(Config(keptKeys = "errors.*")) {
        val (reported, orphans) = localeNamedVerdicts()
        assertEquals(setOf("dead"), orphans, "the table")
        assertEquals(orphans, reported, "the inspection agrees with the table")
    }
}
