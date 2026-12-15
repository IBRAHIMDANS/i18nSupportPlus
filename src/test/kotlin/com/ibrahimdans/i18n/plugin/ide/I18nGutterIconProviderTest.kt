package com.ibrahimdans.i18n.plugin.ide

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.lineMarkersOf
import com.ibrahimdans.i18n.plugin.ide.settings.Config
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.ibrahimdans.i18n.plugin.utils.generator.code.TsCodeGenerator
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviders
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiRecursiveElementVisitor
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * Gutter icons, and the fallback they used to carry on their own.
 *
 * This provider was the only consumer that worked around `findSources` returning nothing for a
 * key without a namespace: it substituted the default namespaces, then fell back to the whole
 * scan. #159 moved that fallback into `findSources` — confined to keys that request no
 * namespace — so the local one became *wider* than the shared rule rather than redundant, and
 * the gutter disagreed with the annotator on `t('common:user.name')` without `common.json`.
 */
class I18nGutterIconProviderTest : PlatformBaseTest() {

    private val cg = TsCodeGenerator()

    /**
     * Asks the provider itself rather than going through `findAllGutters()`, which collects the
     * markers of every registered provider and needs the Kotlin plugin to initialise — absent
     * from the test sandbox.
     */
    private fun gutterCount(file: PsiFile): Int = markers(file).size

    private fun markers(file: PsiFile, provider: I18nGutterIconProvider = I18nGutterIconProvider()): List<LineMarkerInfo<*>> {
        val markers = mutableListOf<LineMarkerInfo<*>>()
        ReadAction.run<RuntimeException> {
            file.accept(object : PsiRecursiveElementVisitor() {
                override fun visitElement(element: PsiElement) {
                    provider.getLineMarkerInfo(element)?.let { markers += it }
                    super.visitElement(element)
                }
            })
        }
        return markers
    }

    private fun tooltip(file: PsiFile): String? = ReadAction.compute<String?, RuntimeException> {
        markers(file).single().lineMarkerTooltip
    }

    private fun addDashboardAndCommon() {
        addFileToProject("locales/en/dashboard.json", """{"stats": {"title": "Stats"}}""")
        addFileToProject("locales/fr/dashboard.json", """{"stats": {"title": "Statistiques"}}""")
        addFileToProject("locales/en/common.json", """{"shared": {"label": "Label"}}""")
        addFileToProject("locales/fr/common.json", """{"shared": {"label": "Libellé"}}""")
    }

    private fun twoNamespaceComponent(key: String): String = """
        import { useTranslation } from 'react-i18next';
        export default function Dashboard() {
            const { t } = useTranslation(['dashboard', 'common']);
            return t('$key');
        }
    """.trimIndent()

    /** The layout the local fallback existed for; it must keep working through the service. */
    @Test
    fun keyWithoutNamespaceStillGetsItsIcon() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/fr.json", """{"dashboard": {"title": "Ma pharmacie"}}""")
        addFileToProject("locales/en.json", """{"dashboard": {"title": "My pharmacy"}}""")
        val file = myFixture.configureByText("test.${cg.ext()}", cg.generate("\"dashboard.title\""))

        Assertions.assertEquals(1, gutterCount(file), "a resolvable key must carry a gutter icon")
    }

    /**
     * The disagreement this task removes: an explicit namespace matching no file is a
     * configuration error the annotator reports, so the gutter must not quietly compute
     * per-locale statuses against unrelated files.
     */
    @Test
    fun explicitNamespaceWithNoFileGetsNoIcon() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/fr.json", """{"dashboard": {"title": "Ma pharmacie"}}""")
        addFileToProject("locales/en.json", """{"dashboard": {"title": "My pharmacy"}}""")
        val file = myFixture.configureByText("test.${cg.ext()}", cg.generate("\"common:user.name\""))

        Assertions.assertEquals(
            0, gutterCount(file),
            "an unresolved namespace must not be papered over with the files that happen to exist"
        )
    }

    /** Anti-regression: a namespaced project keeps its icons, resolved through the file name. */
    @Test
    fun namespacedProjectKeepsItsIcon() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en/common.json", """{"user": {"name": "Name"}}""")
        val file = myFixture.configureByText("test.${cg.ext()}", cg.generate("\"common:user.name\""))

        Assertions.assertEquals(1, gutterCount(file), "a resolved namespace must still be marked")
    }

    /** The default namespace path, unaffected by the change. */
    @Test
    fun defaultNamespaceKeepsItsIcon() = myFixture.runWithConfig(Config(defaultNs = "translation")) {
        addFileToProject("assets/translation.json", """{"app": {"title": "Titre"}}""")
        val file = myFixture.configureByText("test.${cg.ext()}", cg.generate("\"app.title\""))

        Assertions.assertEquals(1, gutterCount(file))
    }

    /**
     * A file declaring two namespaces yields one source per namespace per locale. The badge used
     * to count those sources, so a key translated in both locales of its namespace read 2/4.
     */
    @Test
    fun explicitNamespaceInTwoNamespaceFileCountsLocalesNotSources() = myFixture.runWithConfig(Config()) {
        addDashboardAndCommon()
        val file = myFixture.configureByText("Dashboard.tsx", twoNamespaceComponent("dashboard:stats.title"))

        val tooltip = tooltip(file)!!
        Assertions.assertTrue(tooltip.contains(PluginBundle.message("gutter.tooltip.resolved", "2")), tooltip)
        Assertions.assertEquals(1, Regex(">en<").findAll(tooltip).count(), "each locale is listed once: $tooltip")
    }

    /** Without an explicit namespace, a locale is resolved as soon as one declared namespace holds the key. */
    @Test
    fun implicitNamespaceResolvesThroughAnyDeclaredNamespace() = myFixture.runWithConfig(Config()) {
        addDashboardAndCommon()
        val file = myFixture.configureByText("Dashboard.tsx", twoNamespaceComponent("shared.label"))

        val tooltip = tooltip(file)!!
        Assertions.assertTrue(tooltip.contains(PluginBundle.message("gutter.tooltip.resolved", "2")), tooltip)
    }

    /** #620: a locale not checked for missing keys is listed, but turned the badge to "partial". */
    @Test
    fun anIgnoredLocaleIsListedButNotCounted() = myFixture.runWithConfig(Config(ignoredLocales = "es")) {
        addDashboardAndCommon()
        addFileToProject("locales/es/dashboard.json", """{"other": "Otro"}""")
        val file = myFixture.configureByText("Dashboard.tsx", twoNamespaceComponent("dashboard:stats.title"))

        val tooltip = tooltip(file)!!
        Assertions.assertTrue(tooltip.contains(PluginBundle.message("gutter.tooltip.resolved", "2")), tooltip)
        Assertions.assertTrue(tooltip.contains("es " + PluginBundle.message("gutter.tooltip.not.checked")), tooltip)
    }

    @Test
    fun aCheckedLocaleLackingTheKeyIsStillPartial() = myFixture.runWithConfig(Config(ignoredLocales = "fr")) {
        addDashboardAndCommon()
        addFileToProject("locales/es/dashboard.json", """{"other": "Otro"}""")
        val file = myFixture.configureByText("Dashboard.tsx", twoNamespaceComponent("dashboard:stats.title"))

        val tooltip = tooltip(file)!!
        Assertions.assertTrue(tooltip.contains(PluginBundle.message("gutter.tooltip.partial", "1", "2")), tooltip)
    }

    /**
     * The daemon replays the line-marker pass without any edit (focus, scroll, restart). The
     * former de-duplication cache lived until the next edit, so the second pass returned nothing
     * and the gutter emptied until the user typed.
     */
    @Test
    fun secondPassOnUnchangedDocumentKeepsItsMarkers() = myFixture.runWithConfig(Config()) {
        addDashboardAndCommon()
        val file = myFixture.configureByText("Dashboard.tsx", twoNamespaceComponent("dashboard:stats.title"))
        val provider = I18nGutterIconProvider()

        Assertions.assertEquals(1, markers(file, provider).size)
        Assertions.assertEquals(1, markers(file, provider).size, "an unchanged document must keep its badge")
    }

    /**
     * The provider is declared on JavaScript only: a .tsx inherits it through TypeScript JSX →
     * TypeScript → JavaScript. One declaration per dialect made the daemon collect it three times
     * for the same element, which is what the removed cache was papering over.
     */
    /**
     * A runtime segment cannot be verified statically. The provider showed such a key as
     * missing in every locale, and its click created a property literally named `${'$'}{status}`.
     * The annotator reports nothing on it; the gutter now agrees.
     */
    @Test
    fun dynamicKeyGetsNoIcon() = myFixture.runWithConfig(Config()) {
        addDashboardAndCommon()
        fun templateComponent(key: String) = twoNamespaceComponent(key).replace("t('", "t(`").replace("')", "`)")
        // The same template literal with a static key is marked: what follows tests the
        // dynamic segment, not the backticks.
        val static = myFixture.configureByText("Static.tsx", templateComponent("dashboard:stats.title"))
        Assertions.assertEquals(1, gutterCount(static), "a template literal holding a plain key is a key")

        val dynamic = myFixture.configureByText("Dynamic.tsx", templateComponent("dashboard:stats.${'$'}{kind}"))
        Assertions.assertEquals(0, gutterCount(dynamic), "nothing to verify, nothing to create")
    }

    @Test
    fun providerIsRegisteredOncePerDialect() {
        for (ext in listOf("js", "jsx", "ts", "tsx")) {
            val language = myFixture.configureByText("dialect.$ext", "").language
            val count = LineMarkerProviders.getInstance().allForLanguage(language)
                .count { it is I18nGutterIconProvider }
            Assertions.assertEquals(1, count, ".$ext (${language.id}) must see the gutter provider exactly once")
        }
    }

    /**
     * A Vue template's `{{ $t('key') }}` is an injected fragment, whose markers the platform rebuilds
     * on the element it asked: one returned for the literal expression tripped its leaf-only check
     * ("LineMarker is supposed to be registered for leaf elements only"), logged as an error in tests.
     */
    @Test
    fun aKeyInAVueTemplateGetsOneBadgeOnALeaf() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en.json", """{"order": {"title": "Your order"}}""")
        myFixture.configureByText("Order.vue", "<script setup lang=\"ts\">\n</script>\n<template><p>{{ ${'$'}t('order.title') }}</p></template>")

        myFixture.doHighlighting()

        val badges = lineMarkersOf(myFixture.editor.document, project)
            .filter { it.lineMarkerTooltip?.contains("i18n:") == true }
        Assertions.assertEquals(1, badges.size, "${badges.map { it.lineMarkerTooltip }}")
        Assertions.assertEquals("'order.title'", myFixture.editor.document.text.substring(badges.single().startOffset, badges.single().endOffset))
    }

    /** `zh_CN.json` beside `zh-CN.json` is one locale, resolved when either file holds the key. */
    @Test
    fun twoSpellingsOfOneLocaleAreOneRow() = myFixture.runWithConfig(Config()) {
        addFileToProject("locales/en.json", """{"dashboard": {"title": "Pharmacy"}}""")
        addFileToProject("locales/zh-CN.json", """{"dashboard": {"title": "药房"}}""")
        addFileToProject("locales/zh_CN.json", """{"other": "其他"}""")
        val file = myFixture.configureByText("test.${cg.ext()}", cg.generate("\"dashboard.title\""))

        val tooltip = tooltip(file)!!
        Assertions.assertTrue(tooltip.contains(PluginBundle.message("gutter.tooltip.resolved", "2")), tooltip)
    }

    /** The tooltip texts come from the bundle; the English wording is the one shown before they moved there. */
    @Test
    fun tooltipTextsKeepTheirEnglishWording() {
        Assertions.assertEquals("All locales resolved (3/3)", PluginBundle.message("gutter.tooltip.resolved", "3"))
        Assertions.assertEquals("Missing in all locales (0/3)", PluginBundle.message("gutter.tooltip.missing", "3"))
        Assertions.assertEquals(
            "Partial translation (1/3 locales)",
            PluginBundle.message("gutter.tooltip.partial", "1", "3"),
        )
        Assertions.assertEquals("(not checked)", PluginBundle.message("gutter.tooltip.not.checked"))
    }
}
