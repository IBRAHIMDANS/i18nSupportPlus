package com.ibrahimdans.i18n.plugin.ide.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The settings diagnostics, checked without a running IDE.
 *
 * The rules used to live inside the banner's `JPanel`, where the only way to reach them was to
 * build the panel — so they were never tested at all, and a check that stopped firing would
 * have shipped silently: a banner that says nothing looks exactly like a healthy config.
 * [ConfigDiagnostics] takes a [DirectoryProbe] precisely so the file system can be stubbed here.
 */
class ConfigDiagnosticsTest {

    /** A probe answering from a fixed table; anything unlisted is reported as missing. */
    private fun probe(vararg states: Pair<String, DirectoryState>): DirectoryProbe {
        val table = states.toMap()
        return DirectoryProbe { path -> table[path] ?: DirectoryState.MISSING }
    }

    private val healthy = DirectoryProbe { DirectoryState.OK }

    @Test
    fun `a configured directory that does not exist is reported with its path`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "src/locales"),
            probe("src/locales" to DirectoryState.MISSING)
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.ROOT_MISSING, module = null, path = "src/locales")),
            diagnostics
        )
    }

    @Test
    fun `an unconfigured root is reported so the wizard can be offered`() {
        val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = ""), healthy)

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.ROOT_NOT_CONFIGURED)),
            diagnostics
        )
    }

    @Test
    fun `a directory holding no translation file is reported`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales"),
            probe("locales" to DirectoryState.WITHOUT_TRANSLATIONS)
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.ROOT_WITHOUT_TRANSLATIONS, module = null, path = "locales")),
            diagnostics
        )
    }

    @Test
    fun `a healthy config produces no diagnostic at all`() {
        val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = "locales"), healthy)

        assertTrue(diagnostics.isEmpty(), "no banner should be shown for a sound configuration")
    }

    @Test
    fun `a broken module root names the module, not only the path`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(
                translationsRoot = "locales",
                modules = listOf(ModuleConfig(name = "frontend", rootDirectory = "apps/web/locales"))
            ),
            probe("locales" to DirectoryState.OK, "apps/web/locales" to DirectoryState.MISSING)
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.ROOT_MISSING, module = "frontend", path = "apps/web/locales")),
            diagnostics
        )
    }

    @Test
    fun `an unnamed module falls back to its root directory`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(
                translationsRoot = "locales",
                modules = listOf(ModuleConfig(name = "", rootDirectory = "apps/web/locales"))
            ),
            probe("locales" to DirectoryState.OK, "apps/web/locales" to DirectoryState.WITHOUT_TRANSLATIONS)
        )

        assertEquals(
            listOf(
                ConfigDiagnostic(
                    ConfigIssue.ROOT_WITHOUT_TRANSLATIONS,
                    module = "apps/web/locales",
                    path = "apps/web/locales"
                )
            ),
            diagnostics
        )
    }

    @Test
    fun `modules carrying their own roots make the project-wide one optional`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(
                translationsRoot = "",
                modules = listOf(ModuleConfig(name = "frontend", rootDirectory = "apps/web/locales"))
            ),
            healthy
        )

        assertTrue(diagnostics.isEmpty(), "the wizard must not be offered when a module already points at the files")
    }

    @Test
    fun `an empty default namespace and key separator are still reported`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales", defaultNs = "", keySeparator = ""),
            healthy
        )

        assertEquals(
            listOf(
                ConfigDiagnostic(ConfigIssue.DEFAULT_NS_EMPTY),
                ConfigDiagnostic(ConfigIssue.KEY_SEPARATOR_EMPTY)
            ),
            diagnostics
        )
    }

    @Test
    fun `a stored two-character namespace separator is reported with the rule's problem`() {
        val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = "locales", nsSeparator = "::"), healthy)

        assertEquals(
            listOf(
                ConfigDiagnostic(
                    ConfigIssue.SEPARATOR_INVALID,
                    path = "::",
                    separator = SeparatorRules.Problem(SeparatorRules.Separator.NAMESPACE, SeparatorRules.Fault.SEVERAL_CHARACTERS, "::")
                )
            ),
            diagnostics
        )
    }

    @Test
    fun `the namespace and key separators holding the same character are reported once`() {
        val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = "locales", nsSeparator = ".", keySeparator = "."), healthy)

        assertEquals(
            listOf(
                ConfigDiagnostic(
                    ConfigIssue.SEPARATOR_INVALID,
                    path = ".",
                    separator = SeparatorRules.Problem(
                        SeparatorRules.Separator.KEY, SeparatorRules.Fault.SAME_AS_ANOTHER, ".", other = SeparatorRules.Separator.NAMESPACE
                    )
                )
            ),
            diagnostics
        )
    }

    private val cboxFiles = mapOf("en" to setOf("common", "auth"), "fr" to setOf("common", "auth"))
    private val initCode = CodeDefaults("src/i18n.ts", defaultNs = listOf("common"))

    @Test
    fun `a default namespace with no file is reported with the namespace the code names`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "public/locales"),
            healthy,
            NamespaceFacts(byLocale = cboxFiles, code = initCode)
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.DEFAULT_NS_NO_FILE, path = "translation", suggestion = "common", origin = "src/i18n.ts")),
            diagnostics
        )
    }

    @Test
    fun `without the code the only namespace of every locale is suggested`() {
        val files = mapOf("en" to setOf("app", "extra"), "fr" to setOf("app"))

        val diagnostic = ConfigDiagnostics.defaultNamespaceWithoutFile(Config(), NamespaceFacts(byLocale = files))

        assertEquals(ConfigDiagnostic(ConfigIssue.DEFAULT_NS_NO_FILE, path = "translation", suggestion = "app"), diagnostic)
    }

    @Test
    fun `several namespaces in every locale and no code leave only the wizard`() {
        val diagnostic = ConfigDiagnostics.defaultNamespaceWithoutFile(Config(), NamespaceFacts(byLocale = cboxFiles))

        assertEquals(ConfigDiagnostic(ConfigIssue.DEFAULT_NS_NO_FILE, path = "translation"), diagnostic)
    }

    @Test
    fun `a default namespace with a file, a locale-named file or unknown files report nothing`() {
        assertEquals(null, ConfigDiagnostics.defaultNamespaceWithoutFile(Config(defaultNs = "common"), NamespaceFacts(byLocale = cboxFiles)))
        assertEquals(null, ConfigDiagnostics.defaultNamespaceWithoutFile(Config(), NamespaceFacts(byLocale = cboxFiles, holdsDefaultByName = true)))
        assertEquals(null, ConfigDiagnostics.defaultNamespaceWithoutFile(Config(), NamespaceFacts()))
    }

    @Test
    fun `a blank default namespace read from the code says where it comes from instead of being empty`() {
        val config = Config(translationsRoot = "locales", defaultNs = "").withCodeDefaults(initCode)

        val diagnostics = ConfigDiagnostics.inspect(config, healthy, NamespaceFacts(byLocale = cboxFiles, code = initCode, readFromCode = true))

        assertEquals(listOf(ConfigDiagnostic(ConfigIssue.DEFAULT_NS_FROM_CODE, path = "common", origin = "src/i18n.ts")), diagnostics)
    }

    @Test
    fun `a root typed with dot-slash, backslashes or a trailing slash is probed as the plugin reads it`() {
        for (typed in listOf("./locales", "locales\\", "locales/", " locales ")) {
            val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = typed), probe("locales" to DirectoryState.OK))
            assertEquals(emptyList<ConfigDiagnostic>(), diagnostics, typed)
        }
    }

    @Test
    fun `a missing root is reported as the user typed it`() {
        val diagnostics = ConfigDiagnostics.inspect(Config(translationsRoot = "./src/locales"), probe())

        assertEquals(listOf(ConfigDiagnostic(ConfigIssue.ROOT_MISSING, module = null, path = "./src/locales")), diagnostics)
    }

    @Test
    fun `a root of dot-slash names none`() {
        assertEquals(listOf(ConfigDiagnostic(ConfigIssue.ROOT_NOT_CONFIGURED)), ConfigDiagnostics.inspect(Config(translationsRoot = "./"), healthy))
    }

    @Test
    fun `a module root typed with dot-slash is probed as the plugin reads it`() {
        val config = Config(translationsRoot = "", modules = listOf(ModuleConfig(name = "web", rootDirectory = "./apps/web")))

        assertEquals(emptyList<ConfigDiagnostic>(), ConfigDiagnostics.inspect(config, probe("apps/web" to DirectoryState.OK)))
    }

    @Test
    fun `two spellings of one locale are reported with both names`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales"),
            healthy,
            NamespaceFacts(locales = setOf("en", "zh_CN", "zh-CN", "zh"))
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.LOCALE_SPELLING_VARIANTS, path = "zh-CN, zh_CN")),
            diagnostics.filter { it.issue == ConfigIssue.LOCALE_SPELLING_VARIANTS }
        )
    }

    @Test
    fun `distinct locales are not reported`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales"),
            healthy,
            NamespaceFacts(locales = setOf("en", "en-GB", "zh-CN"))
        )

        assertTrue(diagnostics.none { it.issue == ConfigIssue.LOCALE_SPELLING_VARIANTS })
    }

    @Test
    fun `a locale that can be renamed to one spelling carries the spelling it would get`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales"),
            healthy,
            NamespaceFacts(locales = setOf("zh_CN", "zh-CN"), localeRenames = mapOf("zh-cn" to "zh-CN"))
        )

        assertEquals(
            listOf(ConfigDiagnostic(ConfigIssue.LOCALE_SPELLING_VARIANTS, path = "zh-CN, zh_CN", suggestion = "zh-CN")),
            diagnostics.filter { it.issue == ConfigIssue.LOCALE_SPELLING_VARIANTS }
        )
    }

    @Test
    fun `a locale whose files are merged says so`() {
        val diagnostics = ConfigDiagnostics.inspect(
            Config(translationsRoot = "locales"),
            healthy,
            NamespaceFacts(locales = setOf("zh_CN", "zh-CN"), localeRenames = mapOf("zh-cn" to "zh-CN"), localeMerges = setOf("zh-cn"))
        )

        assertTrue(diagnostics.single { it.issue == ConfigIssue.LOCALE_SPELLING_VARIANTS }.merge)
    }
}
