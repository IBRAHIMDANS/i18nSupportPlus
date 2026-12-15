package com.ibrahimdans.i18n.extensions.lang.js

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.runWithConfig
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.WriteAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A namespace the component does not load, with on-demand loading, is reported; any doubt keeps quiet. */
class NamespaceNotLoadedInspectionTest : PlatformBaseTest() {

    private val onDemandInit = """
        import i18n from 'i18next';
        import Backend from 'i18next-http-backend';
        i18n.use(Backend).init({ lng: 'en', defaultNS: 'common', INIT_EXTRA });
    """.trimIndent()

    private fun component(hook: String, call: String) = """
        import { useTranslation } from 'react-i18next';
        export default function App() {
            const { t } = $hook;
            return $call;
        }
    """.trimIndent()

    private fun run(init: String, hook: String, call: String, block: () -> Unit = {}): List<String> {
        var warnings = emptyList<String>()
        myFixture.runWithConfig(Config(defaultNs = "common")) {
            myFixture.enableInspections(NamespaceNotLoadedInspection::class.java)
            // One init per test run: a test calls this several times.
            myFixture.findFileInTempDir("src/i18n.ts")?.let { WriteAction.runAndWait<java.io.IOException> { it.delete(null) } }
            myFixture.addFileToProject("src/i18n.ts", init)
            myFixture.configureByText("App.tsx", component(hook, call))
            warnings = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.WARNING }.mapNotNull { it.description }
            block()
        }
        return warnings
    }

    private fun init(extra: String = "") = onDemandInit.replace("INIT_EXTRA", extra)

    @Test
    fun aNamespaceNeitherLoadedNorPreloadedIsReported() {
        val warnings = run(init(), "useTranslation('common')", "t('admin:title')")
        assertEquals(1, warnings.size, "$warnings")
        assertTrue("'admin'" in warnings.single(), "$warnings")
    }

    @Test
    fun aNamespaceTheHookLoadsIsNotReported() {
        assertTrue(run(init(), "useTranslation(['common', 'admin'])", "t('admin:title')").isEmpty())
    }

    @Test
    fun aNamespacePreloadedInTheInitIsNotReported() {
        assertTrue(run(init("ns: ['common', 'admin']"), "useTranslation('common')", "t('admin:title')").isEmpty())
        assertTrue(run(init("fallbackNS: 'admin'"), "useTranslation('common')", "t('admin:title')").isEmpty())
    }

    @Test
    fun theDefaultNamespaceIsNotReported() {
        assertTrue(run(init(), "useTranslation()", "t('common:title')").isEmpty())
    }

    @Test
    fun silentWhenTheTranslationsAreBundled() {
        assertTrue(run(init("resources: {}"), "useTranslation('common')", "t('admin:title')").isEmpty())
    }

    @Test
    fun silentWithoutAnOnDemandBackend() {
        val bundled = "import i18n from 'i18next';\ni18n.init({ lng: 'en' });"
        assertTrue(run(bundled, "useTranslation('common')", "t('admin:title')").isEmpty())
    }

    @Test
    fun silentWhenTheInitListIsComputed() {
        assertTrue(run(init("ns: NAMESPACES"), "useTranslation('common')", "t('admin:title')").isEmpty())
    }

    @Test
    fun silentWhenUnsure() {
        assertTrue(run(init(), "useTranslation(NS)", "t('admin:title')").isEmpty(), "computed hook argument")
        assertTrue(run(init(), "useTranslation('common')", "t('admin:title', { ns: 'admin' })").isEmpty(), "ns option")
        assertTrue(run(init(), "useTranslation('common')", "t('title')").isEmpty(), "no namespace in the key")
        assertTrue(run(init(), "useTranslation('common', { keyPrefix: 'a' })", "t('admin:title')").isEmpty(), "keyPrefix")
    }

    private fun withOtherFile(code: String): List<String> {
        myFixture.findFileInTempDir("src/loader.tsx")?.let { WriteAction.runAndWait<java.io.IOException> { it.delete(null) } }
        myFixture.addFileToProject("src/loader.tsx", code)
        return run(init(), "useTranslation('common')", "t('admin:title')")
    }

    @Test
    fun aNamespaceLoadedByLoadNamespacesIsNotReported() {
        assertTrue(withOtherFile("import i18n from 'i18next';\ni18n.loadNamespaces('admin');").isEmpty())
        assertTrue(withOtherFile("import i18n from 'i18next';\ni18n.loadNamespaces(['common', 'admin']);").isEmpty())
    }

    @Test
    fun aComputedLoadNamespacesArgumentSilencesTheInspection() {
        assertTrue(withOtherFile("import i18n from 'i18next';\ni18n.loadNamespaces(names);").isEmpty())
    }

    @Test
    fun aNamespaceLoadedForAnotherNameIsStillReported() {
        assertEquals(1, withOtherFile("import i18n from 'i18next';\ni18n.loadNamespaces('billing');").size)
    }

    @Test
    fun withTranslationAndTheTranslationComponentLoadTheirNamespace() {
        assertTrue(withOtherFile("export default withTranslation('admin')(Page);").isEmpty())
        assertTrue(withOtherFile("export const P = () => <Translation ns=\"admin\">{(t) => t('x')}</Translation>;").isEmpty())
    }

    @Test
    fun theQuickFixTurnsAStringIntoAnArray() {
        run(init(), "useTranslation('common')", "t('admin:title')") {
            val fix = myFixture.getAllQuickFixes().single { it.text.startsWith("Add 'admin'") }
            myFixture.launchAction(fix)
            assertTrue("useTranslation(['common', 'admin'])" in myFixture.editor.document.text, myFixture.editor.document.text)
        }
    }

    @Test
    fun theQuickFixAppendsToAnArray() {
        run(init(), "useTranslation([\"common\", \"shared\"])", "t('admin:title')") {
            val fix = myFixture.getAllQuickFixes().single { it.text.startsWith("Add 'admin'") }
            myFixture.launchAction(fix)
            assertTrue("useTranslation([\"common\", \"shared\", \"admin\"])" in myFixture.editor.document.text, myFixture.editor.document.text)
        }
    }
}
