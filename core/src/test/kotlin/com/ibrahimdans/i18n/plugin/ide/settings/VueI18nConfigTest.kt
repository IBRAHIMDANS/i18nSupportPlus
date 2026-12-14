package com.ibrahimdans.i18n.plugin.ide.settings

import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/** Where a Nuxt `langDir`, or the catalogues a `createI18n` call imports, point in the project. */
class VueI18nConfigTest {

    private fun nuxtRoot(
        langDir: String? = null,
        restructureDir: String? = null,
        srcDir: String? = null,
        folders: Set<String> = emptySet(),
    ): String? = VueI18nConfig.nuxtTranslationsRoot(langDir, restructureDir, srcDir) { it in folders }

    @Test
    fun `langDir is resolved from the i18n folder, as nuxt i18n v9 and later do`() {
        Assertions.assertEquals("i18n/lang", nuxtRoot(langDir = "lang"))
        Assertions.assertEquals("i18n/locales", nuxtRoot(), "langDir defaults to locales")
    }

    @Test
    fun `a v8 project keeps its langDir under srcDir when only that folder exists`() {
        Assertions.assertEquals("app/lang", nuxtRoot(langDir = "lang", srcDir = "app/", folders = setOf("app/lang")))
        Assertions.assertEquals("lang", nuxtRoot(langDir = "./lang", folders = setOf("lang")))
    }

    @Test
    fun `the v9 folder wins when both exist`() {
        Assertions.assertEquals("i18n/lang", nuxtRoot(langDir = "lang", folders = setOf("lang", "i18n/lang")))
    }

    @Test
    fun `restructureDir moves the base, and false puts it back on srcDir`() {
        Assertions.assertEquals("translations/locales", nuxtRoot(restructureDir = "translations"))
        Assertions.assertEquals("src/locales", nuxtRoot(restructureDir = "", srcDir = "src"))
    }

    @Test
    fun `a langDir climbing out of the i18n folder is normalized, out of the project or absolute it is dropped`() {
        Assertions.assertEquals("locales", nuxtRoot(langDir = "../locales"))
        Assertions.assertNull(nuxtRoot(langDir = "../../locales"))
        Assertions.assertNull(nuxtRoot(langDir = "/var/locales"))
    }

    @Test
    fun `the imported catalogues give their common folder, resolved from the importing file`() {
        Assertions.assertEquals("src/locales", VueI18nConfig.commonFolder("src", listOf("./locales/en.json", "./locales/fr.json")))
        Assertions.assertEquals(
            "locales",
            VueI18nConfig.commonFolder("src/i18n", listOf("../../locales/en/app.json", "../../locales/fr/app.json")),
        )
    }

    @Test
    fun `a catalogue imported from a package, or no catalogue, gives no folder`() {
        Assertions.assertNull(VueI18nConfig.commonFolder("src", listOf("./locales/en.json", "@acme/messages/fr.json")))
        Assertions.assertNull(VueI18nConfig.commonFolder("src", emptyList()))
    }

    // -- Nuxt layers

    @Test
    fun `a relative extends entry is a local layer, resolved from the configuration's folder`() {
        Assertions.assertEquals("layers/base", VueI18nConfig.localLayer("", "./layers/base"))
        Assertions.assertEquals("shared", VueI18nConfig.localLayer("apps/web", "../../shared/"))
    }

    @Test
    fun `a package, a remote source, an absolute path or one out of the project is no local layer`() {
        Assertions.assertNull(VueI18nConfig.localLayer("", "@acme/theme"))
        Assertions.assertNull(VueI18nConfig.localLayer("", "github:acme/theme#v1"))
        Assertions.assertNull(VueI18nConfig.localLayer("", "https://example.com/theme.tar.gz"))
        Assertions.assertNull(VueI18nConfig.localLayer("", "/srv/theme"))
        Assertions.assertNull(VueI18nConfig.localLayer("", "../theme"))
    }

    @Test
    fun `a layer's catalogues are where its own config says, else at the module's default under the layer`() {
        val stated = VueI18nConfig("layers/base/nuxt.config.ts", translationsRoot = "layers/base/i18n/lang")
        Assertions.assertEquals("layers/base/i18n/lang", VueI18nConfig.layerTranslationsRoot("layers/base", stated) { false })
        Assertions.assertEquals("layers/base/i18n/locales", VueI18nConfig.layerTranslationsRoot("layers/base", null) { false })
        Assertions.assertEquals(
            "layers/base/locales",
            VueI18nConfig.layerTranslationsRoot("layers/base", VueI18nConfig("layers/base/nuxt.config.ts")) { it == "layers/base/locales" },
        )
    }

    @Test
    fun `the layers a layer extends are followed every level down, breadth first`() {
        val extends = mapOf("base" to listOf("theme"), "theme" to listOf("tokens"))
        Assertions.assertEquals(
            listOf("base", "layers/ui", "theme", "tokens"),
            VueI18nConfig.layerFolders(listOf("base", "layers/ui")) { extends[it].orEmpty() },
        )
    }

    @Test
    fun `a cycle between layers, or one reached twice, gives each layer once and never the project`() {
        val extends = mapOf("a" to listOf("b", "shared"), "b" to listOf("a", "shared", ""), "shared" to listOf("shared/"))
        Assertions.assertEquals(
            listOf("a", "b", "shared"),
            VueI18nConfig.layerFolders(listOf("a", "b/")) { extends[it].orEmpty() },
        )
    }
}
