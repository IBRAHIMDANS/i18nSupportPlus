package com.ibrahimdans.i18n.plugin.ide.toolwindow

import com.ibrahimdans.i18n.LocalizationSource
import com.ibrahimdans.i18n.Localization
import com.ibrahimdans.i18n.plugin.ide.settings.ModuleConfig
import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationDataLoaderTest {

    // Minimal helper — tree and localization are irrelevant for these pure extraction tests
    @Suppress("UNCHECKED_CAST")
    private fun source(name: String, parent: String) = LocalizationSource(
        tree = null,
        name = name,
        parent = parent,
        displayPath = "$parent/$name",
        localization = mockk<Localization<*>>() as Localization<com.intellij.psi.PsiElement>
    )

    // ---- inValueOrder / valueShownOf ----

    @Test
    fun `sources are walked by path whatever order the index hands them out in, the last path wins`() {
        val a = source("en.json", "src/a/locales")
        val b = source("en.json", "src/b/locales")

        assertEquals(listOf(a, b), TranslationDataLoader.inValueOrder(listOf(b, a)))
        assertEquals(listOf(a, b), TranslationDataLoader.inValueOrder(listOf(a, b)))
        assertEquals("src/b/locales/en.json", TranslationDataLoader.valueShownOf(listOf("src/b/locales/en.json", "src/a/locales/en.json")))
    }

    // ---- projectPathOf ----

    @Test
    fun `a module holds its own sources but not those of a module whose name it prefixes`() {
        val web = ModuleConfig(name = "web", rootDirectory = "apps/web")
        val ownSource = TranslationDataLoader.projectPathOf(source("en.json", "apps/web/locales"))
        val adminSource = TranslationDataLoader.projectPathOf(source("en.json", "apps/web-admin/locales"))

        assertTrue(ModuleSources.contains(web, ownSource))
        assertFalse(ModuleSources.contains(web, adminSource), "apps/web-admin is not inside apps/web")
    }

    @Test
    fun `a nested source belongs to the innermost module`() {
        val modules = listOf(
            ModuleConfig(name = "apps", rootDirectory = "apps"),
            ModuleConfig(name = "web", rootDirectory = "apps/web/"),
        )
        val path = TranslationDataLoader.projectPathOf(source("en.json", "apps/web/locales"))

        assertEquals("web", ModuleSources.owner(modules, path)?.name)
    }

    // ---- extractLocale ----

    @Test
    fun `extractLocale uses parent dir when it looks like a locale`() {
        assertEquals("en", TranslationDataLoader.extractLocale(source("common.json", "en")))
        assertEquals("fr", TranslationDataLoader.extractLocale(source("translation.json", "fr")))
        assertEquals("zh", TranslationDataLoader.extractLocale(source("app.json", "zh")))
    }

    @Test
    fun `extractLocale uses parent dir for locale with region`() {
        assertEquals("en-US", TranslationDataLoader.extractLocale(source("common.json", "en-US")))
        assertEquals("pt-BR", TranslationDataLoader.extractLocale(source("auth.json", "pt-BR")))
        assertEquals("zh_CN", TranslationDataLoader.extractLocale(source("app.yaml", "zh_CN")))
    }

    @Test
    fun `extractLocale falls back to stem when parent is not a locale`() {
        // flat file: locales/en.json → stem "en"
        assertEquals("en", TranslationDataLoader.extractLocale(source("en.json", "locales")))
        assertEquals("fr", TranslationDataLoader.extractLocale(source("fr.yaml", "public")))
    }

    @Test
    fun `extractLocale does not treat long parent names as locale`() {
        // "locales" is not an ISO language → falls back to the stem
        assertEquals("translation", TranslationDataLoader.extractLocale(source("translation.json", "locales")))
    }

    @Test
    fun `extractLocale does not treat a source folder as a locale`() {
        // The regression this shared rule exists for: "api" passed the old shape-only regex,
        // so src/api/common.json was loaded — and counted in the stats — under the locale "api".
        assertEquals("common", TranslationDataLoader.extractLocale(source("common.json", "api")))
        assertEquals("settings", TranslationDataLoader.extractLocale(source("settings.json", "web")))
    }

    // ---- extractNamespace ----

    @Test
    fun `extractNamespace returns filename stem`() {
        assertEquals("common", TranslationDataLoader.extractNamespace(source("common.json", "en")))
        assertEquals("auth", TranslationDataLoader.extractNamespace(source("auth.yaml", "fr")))
        assertEquals("translation", TranslationDataLoader.extractNamespace(source("translation.json", "en")))
    }

    @Test
    fun `extractNamespace for a file named after its locale returns the default namespace`() {
        // "one file per locale": en.json holds no namespace at all, so its keys must not be
        // prefixed. Returning the stem made "en" and "fr" two namespaces and indexed every
        // key twice — en:menu.home in one locale, fr:menu.home in the other.
        assertEquals("translation", TranslationDataLoader.extractNamespace(source("en.json", "locales")))
        assertEquals("translation", TranslationDataLoader.extractNamespace(source("pt-BR.json", "locales")))
    }

    @Test
    fun `extractNamespace honours the configured default namespace`() {
        assertEquals("app", TranslationDataLoader.extractNamespace(source("en.json", "locales"), "app"))
        // A real namespace is unaffected by what the default one is.
        assertEquals("common", TranslationDataLoader.extractNamespace(source("common.json", "en"), "app"))
    }

    // ---- filterToRecognizedLocales ----

    @Test
    fun `filterToRecognizedLocales keeps sources whose locale is real`() {
        val sources = listOf(source("common.json", "en"), source("common.json", "fr"))

        assertEquals(sources, TranslationDataLoader.filterToRecognizedLocales(sources))
    }

    @Test
    fun `filterToRecognizedLocales drops a file that only names itself`() {
        // Issue #220: translationsRoot swept in "i18n/locales/my_page.json", a namespace with
        // no locale anywhere in its path. localeLabel() fell back to "my_page" so the file kept
        // surfacing its content, and that fallback name was then usable as a locale — a full
        // extra column in the tool window table, "Missing" under every real locale for every key.
        val realLocale = source("common.json", "en")
        val noLocaleAtAll = source("my_page.json", "locales")

        val result = TranslationDataLoader.filterToRecognizedLocales(listOf(realLocale, noLocaleAtAll))

        assertEquals(listOf(realLocale), result)
    }
}
