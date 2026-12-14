package com.ibrahimdans.i18n.plugin.ide.settings

import com.ibrahimdans.i18n.plugin.utils.ModuleSources
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * What the wizard proposes, and the evidence it shows for it.
 *
 * The summary used to state "Translations root: apps" in the same tone as a value the user had
 * typed, while `apps` was the longest common prefix of two unrelated catalogues — a guess wider
 * than either of them, presented as a reading. These tests pin down the two things that were
 * missing: whether a value is a guess, and where it came from.
 */
class WizardPlanTest {

    private val nested = listOf("locales/en/common.json", "locales/fr/common.json")

    // -- The root, and whether it had to widen

    @Test
    fun `a single catalogue yields one candidate and no widening`() {
        val plan = WizardPlan.of(nested, emptySet())

        Assertions.assertEquals("locales", plan.root.detected)
        Assertions.assertEquals(listOf("locales"), plan.root.candidates)
        Assertions.assertFalse(plan.root.widened, "one catalogue is a reading, not a compromise")
    }

    @Test
    fun `a monorepo reports the folders the common root had to swallow`() {
        val plan = WizardPlan.of(
            listOf("apps/web/locales/en/common.json", "apps/api/locales/en/common.json"),
            emptySet()
        )

        Assertions.assertEquals("apps", plan.root.detected)
        Assertions.assertEquals(listOf("apps/api/locales", "apps/web/locales"), plan.root.candidates)
        Assertions.assertTrue(plan.root.widened, "the value the summary shows must be flagged as a guess")
    }

    @Test
    fun `a root that could not be derived is not a widened one`() {
        val plan = WizardPlan.of(listOf("common.json"), emptySet())

        Assertions.assertEquals(null, plan.root.detected)
        Assertions.assertFalse(plan.root.widened, "nothing was widened: nothing was found")
    }

    // -- Where each deduced value was read

    @Test
    fun `the default namespace names the file it was counted from`() {
        val deduction = WizardPlan.of(nested, emptySet()).deductions
            .single { it.field == WizardPlan.Field.DEFAULT_NS }

        Assertions.assertEquals("common", deduction.value)
        Assertions.assertEquals("locales/en/common.json", deduction.origin)
    }

    @Test
    fun `GetText mode names the catalogue that switched it on`() {
        val deduction = WizardPlan.of(
            listOf("locales/en/common.json", "locales/fr/LC_MESSAGES/messages.po"),
            emptySet()
        ).deductions.single { it.field == WizardPlan.Field.GETTEXT }

        Assertions.assertEquals("locales/fr/LC_MESSAGES/messages.po", deduction.origin)
        Assertions.assertEquals("", deduction.value, "a switch carries no value of its own")
    }

    @Test
    fun `flat keys name the framework rather than a file`() {
        val deduction = WizardPlan.of(nested, setOf("react-intl")).deductions
            .single { it.field == WizardPlan.Field.FLAT_KEYS }

        Assertions.assertEquals("react-intl", deduction.origin, "nothing on disk implies flat keys")
    }

    @Test
    fun `the preferred format names a file of that format`() {
        val deduction = WizardPlan.of(
            listOf("locales/en/common.yaml", "locales/fr/common.yaml"),
            emptySet()
        ).deductions.single { it.field == WizardPlan.Field.PREFERRED_LOCALIZATION }

        Assertions.assertEquals("yaml", deduction.value)
        Assertions.assertEquals("locales/en/common.yaml", deduction.origin)
    }

    /** Nothing scanned means nothing to justify: the form must not offer empty rows. */
    @Test
    fun `an empty scan deduces nothing at all`() {
        Assertions.assertEquals(emptyList<WizardPlan.Deduction>(), WizardPlan.of(emptyList(), setOf("react-intl")).deductions)
    }

    // -- The modules offered instead of a root that is too wide

    @Test
    fun `each module is rooted at and named after its application, not its locales folder`() {
        val plan = WizardPlan.of(
            listOf("apps/web/locales/en/common.json", "apps/api/locales/en/common.json"),
            emptySet()
        )

        val modules = WizardPlan.modulesFor(plan.root, listOf(
            "apps/web/locales/en/common.json",
            "apps/api/locales/en/common.json"
        ), emptySet())

        Assertions.assertEquals(listOf("api", "web"), modules.map { it.name })
        Assertions.assertEquals(listOf("apps/api", "apps/web"), modules.map { it.rootDirectory })
    }

    @Test
    fun `each module carries the template its own files follow`() {
        val paths = listOf("apps/web/locales/en/common.json", "apps/api/locales/fr.json")
        val plan = WizardPlan.of(paths, emptySet())

        val templates = WizardPlan.modulesFor(plan.root, paths, emptySet()).associate { it.name to it.pathTemplate }

        Assertions.assertEquals("locales/{lang}/{ns}.json", templates["web"])
        Assertions.assertEquals("locales/{lang}.json", templates["api"], "a file named after a locale is not a namespace")
    }

    @Test
    fun `a GetText module keeps the folder GetText requires`() {
        val paths = listOf("apps/web/locales/fr/LC_MESSAGES/messages.po")
        val plan = WizardPlan.of(paths, emptySet())

        Assertions.assertEquals(
            "locales/{lang}/LC_MESSAGES/{ns}.po",
            WizardPlan.modulesFor(plan.root, paths, emptySet()).single().pathTemplate
        )
    }

    @Test
    fun `the single ticked framework becomes the module preset`() {
        val paths = listOf("apps/web/locales/en/common.json", "apps/api/locales/en/common.json")
        val plan = WizardPlan.of(paths, setOf("i18next"))

        Assertions.assertEquals(listOf("i18next", "i18next"), WizardPlan.modulesFor(plan.root, paths, setOf("i18next")).map { it.preset })
    }

    /** Two frameworks say nothing about which one a given module uses — better to leave it blank. */
    @Test
    fun `several ticked frameworks leave the preset empty`() {
        val paths = listOf("apps/web/locales/en/common.json", "apps/api/locales/en/common.json")
        val plan = WizardPlan.of(paths, setOf("i18next", "vue-i18n"))

        Assertions.assertEquals(
            listOf("", ""),
            WizardPlan.modulesFor(plan.root, paths, setOf("i18next", "vue-i18n")).map { it.preset }
        )
    }

    /** A module resolving to nothing would be one more value shown as configured while configuring nothing. */
    @Test
    fun `a module template resolves to a file that was actually scanned`() {
        val paths = listOf("apps/web/locales/en/common.json")
        val plan = WizardPlan.of(paths, emptySet())
        val module = WizardPlan.modulesFor(plan.root, paths, emptySet()).single()

        Assertions.assertEquals(
            "apps/web/locales/en/common.json",
            ModuleTemplateResolver.resolve(ModuleTemplateResolver.combine(module), "en", "common")
        )
    }

    // -- The code directories of a shared translations package

    private val sharedPackage = listOf("apps/web/locales/en/common.json", "packages/i18n/locales/en/shared.json")

    private val workspace = mapOf(
        "apps/web" to """{"name": "web", "dependencies": {"@acme/i18n": "workspace:*", "react": "19"}}""",
        "apps/admin" to """{"name": "admin", "devDependencies": {"@acme/i18n": "workspace:*"}}""",
        "apps/docs" to """{"name": "docs", "dependencies": {"react": "19"}}""",
        "packages/i18n" to """{"name": "@acme/i18n"}""",
    )

    /** The manifests are the workspace's own, as the wizard finds them above the catalogues. */
    private fun codeRootsByModule(workspace: Map<String, String>): Map<String, String> {
        val manifests = mapOf("apps/web" to "{}", "packages/i18n" to "{}") + workspace
        return WizardPlan.modulesFor(WizardPlan.of(sharedPackage, emptySet()).root, sharedPackage, emptySet(), manifests, workspace)
            .associate { it.rootDirectory to it.codeRoots }
    }

    @Test
    fun `a shared package gets the workspace packages depending on it as code roots`() {
        Assertions.assertEquals(
            mapOf("apps/web" to "", "packages/i18n" to "apps/admin, apps/web"),
            codeRootsByModule(workspace)
        )
    }

    @Test
    fun `a shared package with i18n code of its own keeps its own folder first`() {
        val ownCode = workspace + ("packages/i18n" to """{"name": "@acme/i18n", "dependencies": {"i18next": "26"}}""")

        Assertions.assertEquals("packages/i18n, apps/admin, apps/web", codeRootsByModule(ownCode)["packages/i18n"])
    }

    @Test
    fun `no dependent package proposes no code roots`() {
        val noDependent = workspace.filterKeys { it == "packages/i18n" || it == "apps/docs" }

        Assertions.assertEquals("", codeRootsByModule(noDependent)["packages/i18n"])
    }

    @Test
    fun `a project without a workspace proposes no code roots`() {
        Assertions.assertEquals(setOf(""), codeRootsByModule(emptyMap()).values.toSet())
    }

    @Test
    fun `a package name is read from the manifest, never guessed`() {
        Assertions.assertEquals("@acme/i18n", WizardPlan.packageNameOf("""{"name": "@acme/i18n"}"""))
        Assertions.assertNull(WizardPlan.packageNameOf("""{"version": "1.0.0"}"""))
        Assertions.assertNull(WizardPlan.packageNameOf("not json"))
    }

    // -- The application a module stands for

    private val monorepo = listOf(
        "apps/shop/public/locales/en/common.json",
        "apps/shop/public/locales/fr/common.json",
        "apps/admin/public/locales/en/common.json",
    )

    @Test
    fun `the folder of the application's manifest is the root, the template relative to it`() {
        val plan = WizardPlan.of(monorepo, emptySet())
        val manifests = mapOf("apps/shop" to "{}", "apps/admin" to "{}")

        val modules = WizardPlan.modulesFor(plan.root, monorepo, emptySet(), manifests)

        Assertions.assertEquals(listOf("apps/admin", "apps/shop"), modules.map { it.rootDirectory })
        Assertions.assertEquals(listOf("admin", "shop"), modules.map { it.name })
        Assertions.assertEquals(listOf("public/locales/{lang}/{ns}.json"), modules.map { it.pathTemplate }.distinct())
    }

    @Test
    fun `without a manifest, the asset and translations folders are left out of the root`() {
        val paths = listOf("apps/shop/public/locales/en/common.json", "packages/ui/src/i18n/en.json", "services/api/resources/lang/en.json")
        val plan = WizardPlan.of(paths, emptySet())

        val modules = WizardPlan.modulesFor(plan.root, paths, emptySet())

        Assertions.assertEquals(listOf("apps/shop", "packages/ui", "services/api"), modules.map { it.rootDirectory })
        Assertions.assertEquals(listOf("shop", "ui", "api"), modules.map { it.name })
    }

    @Test
    fun `the nearest manifest wins, the project root's is never one`() {
        val paths = listOf("apps/shop/web/locales/en.json", "apps/blog/locales/en.json")
        val plan = WizardPlan.of(paths, emptySet())
        val manifests = mapOf("apps/shop" to "{}", "apps/shop/web" to "{}")

        val roots = WizardPlan.modulesFor(plan.root, paths, emptySet(), manifests).map { it.rootDirectory }

        Assertions.assertEquals(listOf("apps/blog", "apps/shop/web"), roots)
    }

    @Test
    fun `a code file of the application belongs to its module`() {
        val plan = WizardPlan.of(monorepo, emptySet())
        val modules = WizardPlan.modulesFor(plan.root, monorepo, emptySet(), mapOf("apps/shop" to "{}", "apps/admin" to "{}"))

        val owner = ModuleSources.owner(modules, ModuleSources.FilePath("apps/shop/src/App.tsx", anchored = true))

        Assertions.assertEquals("shop", owner?.name)
        Assertions.assertEquals(
            "apps/shop/public/locales/fr/common.json",
            ModuleTemplateResolver.resolve(ModuleTemplateResolver.combine(owner!!), "fr", "common")
        )
    }

    @Test
    fun `each module takes the framework its own manifest declares`() {
        val paths = listOf("apps/shop/locales/en.json", "apps/blog/locales/en.json", "apps/docs/locales/en.json")
        val plan = WizardPlan.of(paths, setOf("i18next", "vue-i18n"))
        val manifests = mapOf(
            "apps/shop" to """{"dependencies": {"react-i18next": "17"}}""",
            "apps/blog" to """{"dependencies": {"vue-i18n": "11"}}""",
            "apps/docs" to """{"dependencies": {"react": "19"}}""",
        )

        val presets = WizardPlan.modulesFor(plan.root, paths, setOf("i18next", "vue-i18n"), manifests).associate { it.name to it.preset }

        Assertions.assertEquals(mapOf("blog" to "vue-i18n", "docs" to "", "shop" to "i18next"), presets)
    }

    @Test
    fun `two catalogues of one application keep their own roots`() {
        val paths = listOf("apps/shop/public/locales/en.json", "apps/shop/src/i18n/en.json")
        val plan = WizardPlan.of(paths, emptySet())

        val roots = WizardPlan.modulesFor(plan.root, paths, emptySet(), mapOf("apps/shop" to "{}")).map { it.rootDirectory }

        Assertions.assertEquals(listOf("apps/shop/public/locales", "apps/shop/src/i18n"), roots)
    }

    // -- What an i18next-cli configuration states

    private val cliConfig = I18nextCliConfig(
        file = "i18next.config.ts",
        output = "public/locales/{{language}}/{{namespace}}.json",
        defaultNs = "app",
        keySeparator = "_",
        nsSeparator = "|",
    )

    @Test
    fun `the configuration's output folder is the root, read from the configuration`() {
        val plan = WizardPlan.of(listOf("locales/en/common.json"), emptySet(), cliConfig)

        Assertions.assertEquals(WizardPlan.RootPlan("public/locales", listOf("public/locales"), "i18next.config.ts"), plan.root)
    }

    @Test
    fun `the configuration's default namespace replaces the one counted from the files`() {
        val defaultNs = WizardPlan.of(nested, emptySet(), cliConfig).deductions.filter { it.field == WizardPlan.Field.DEFAULT_NS }

        Assertions.assertEquals(listOf(WizardPlan.Deduction(WizardPlan.Field.DEFAULT_NS, "app", "i18next.config.ts")), defaultNs)
    }

    @Test
    fun `the configuration's separators are proposed with their origin`() {
        val plan = WizardPlan.of(nested, emptySet(), cliConfig)

        Assertions.assertEquals(WizardPlan.Separators("_", "|", "i18next.config.ts"), plan.separators)
    }

    @Test
    fun `what the configuration leaves out is still read from the files`() {
        val plan = WizardPlan.of(nested, emptySet(), I18nextCliConfig("i18next.config.ts"))

        Assertions.assertEquals("locales", plan.root.detected)
        Assertions.assertNull(plan.root.origin)
        Assertions.assertEquals("common", plan.deductions.single { it.field == WizardPlan.Field.DEFAULT_NS }.value)
        Assertions.assertNull(plan.separators)
    }

    @Test
    fun `a stated reference locale is proposed with its origin, the i18next one first`() {
        val lingui = I18nextCliConfig("lingui.config.ts", output = "src/locales/{locale}/messages", referenceLocale = "en")

        val plan = WizardPlan.of(nested, emptySet(), lingui, VueI18nConfig("src/i18n.ts", referenceLocale = "fr"))

        Assertions.assertEquals("src/locales", plan.root.detected)
        Assertions.assertEquals(
            WizardPlan.Deduction(WizardPlan.Field.REFERENCE_LOCALE, "en", "lingui.config.ts"),
            plan.deductions.single { it.field == WizardPlan.Field.REFERENCE_LOCALE },
        )
    }

    // -- What a Nuxt or vue-i18n configuration states

    private val nuxtConfig = VueI18nConfig(
        file = "nuxt.config.ts",
        translationsRoot = "i18n/locales",
        referenceLocale = "fr",
        localeFiles = listOf("en.yaml", "fr.yaml"),
    )

    @Test
    fun `the Nuxt root, reference locale and format are proposed, read from nuxt config`() {
        val plan = WizardPlan.of(listOf("i18n/locales/en.json", "i18n/locales/fr.json"), setOf("vue-i18n"), vueConfig = nuxtConfig)

        Assertions.assertEquals(WizardPlan.RootPlan("i18n/locales", listOf("i18n/locales"), "nuxt.config.ts"), plan.root)
        Assertions.assertEquals(
            WizardPlan.Deduction(WizardPlan.Field.REFERENCE_LOCALE, "fr", "nuxt.config.ts"),
            plan.deductions.single { it.field == WizardPlan.Field.REFERENCE_LOCALE },
        )
        Assertions.assertEquals(
            WizardPlan.Deduction(WizardPlan.Field.PREFERRED_LOCALIZATION, "yaml", "nuxt.config.ts"),
            plan.deductions.single { it.field == WizardPlan.Field.PREFERRED_LOCALIZATION },
            "the declared files win over the scanned ones",
        )
    }

    @Test
    fun `a Nuxt configuration stating nothing leaves the scan in charge`() {
        val plan = WizardPlan.of(nested, emptySet(), vueConfig = VueI18nConfig("nuxt.config.ts"))

        Assertions.assertEquals("locales", plan.root.detected)
        Assertions.assertNull(plan.root.origin)
        Assertions.assertTrue(plan.deductions.none { it.field == WizardPlan.Field.REFERENCE_LOCALE })
    }

    @Test
    fun `an i18next configuration's root comes before a vue-i18n one`() {
        val plan = WizardPlan.of(nested, emptySet(), cliConfig, nuxtConfig)

        Assertions.assertEquals("i18next.config.ts", plan.root.origin)
    }

    // -- The template the catalogues follow, when the reading by default would miss it

    @Test
    fun `a loadPath with a folder per namespace proposes a module carrying its template`() {
        val loadPath = I18nextCliConfig("src/i18n.ts", output = "public/locales/{{ns}}/{{lng}}.json", fromProjectRoot = true)

        val plan = WizardPlan.of(emptyList(), emptySet(), loadPath)

        val template = plan.template
        Assertions.assertNotNull(template)
        Assertions.assertEquals("public/locales/{ns}/{lang}.json", template!!.module.pathTemplate)
        Assertions.assertEquals("", template.module.rootDirectory, "a template, not an application")
        Assertions.assertEquals("src/i18n.ts", template.origin)
        Assertions.assertEquals(
            ModuleSources.Match("en", "common"),
            ModuleSources.match(listOf(template.module), "public/locales/common/en.json", anchored = true),
            "the proposed module must resolve the files it was proposed for",
        )
    }

    @Test
    fun `a folder per namespace on disk proposes the same module, deduced from the files`() {
        val files = listOf("locales/common/en.json", "locales/common/fr.json", "locales/auth/en.json", "locales/auth/fr.json")

        val plan = WizardPlan.of(files, emptySet())

        Assertions.assertEquals("locales", plan.root.detected)
        Assertions.assertFalse(plan.root.widened, "namespace folders are one catalogue, not one application each")
        Assertions.assertEquals("locales/{ns}/{lang}.json", plan.template?.module?.pathTemplate)
        Assertions.assertNull(plan.template?.origin, "deduced, not read from a file")
    }

    @Test
    fun `the usual layouts propose no template`() {
        Assertions.assertNull(WizardPlan.of(nested, emptySet()).template)
        Assertions.assertNull(WizardPlan.of(listOf("locales/en.json", "locales/fr.json"), emptySet()).template)
        Assertions.assertNull(WizardPlan.of(emptyList(), emptySet(), cliConfig).template, "{lang}/{ns}.json is the reading by default")
    }

    @Test
    fun `folders named after locales outside a translations folder stay applications`() {
        val plan = WizardPlan.of(listOf("packages/web/en.json", "packages/api/en.json"), emptySet())

        Assertions.assertNull(plan.template)
        Assertions.assertTrue(plan.root.widened)
    }

    // -- What the summary offers, and what i18n-check.json already holds

    private val poFiles = listOf("locales/en/common.json", "locales/fr/common.json", "locales/fr/admin.po")

    @Test
    fun `without the file the summary offers what it offered before`() {
        val plan = WizardPlan.of(poFiles, emptySet(), cliConfig)

        val form = WizardPlan.formOf(plan, Config(), held = emptySet(), autoPickedLocalization = null)

        Assertions.assertEquals(WizardPlan.Offer.TICKED, form.offers[WizardPlan.Field.DEFAULT_NS])
        Assertions.assertEquals(WizardPlan.Offer.TICKED, form.offers[WizardPlan.Field.GETTEXT])
        Assertions.assertEquals(WizardPlan.Prefill("_", held = false), form.keySeparator, "the configuration's separator over a default")
        Assertions.assertEquals(WizardPlan.Prefill("|", held = false), form.nsSeparator)
        Assertions.assertEquals(WizardPlan.Prefill("public/locales", held = false), form.root)
    }

    @Test
    fun `a setting chosen by hand is offered unticked`() {
        val plan = WizardPlan.of(poFiles, emptySet(), cliConfig)

        val form = WizardPlan.formOf(plan, Config(defaultNs = "main", keySeparator = "/"), emptySet(), null)

        Assertions.assertEquals(WizardPlan.Offer.UNTICKED, form.offers[WizardPlan.Field.DEFAULT_NS])
        Assertions.assertEquals(WizardPlan.Prefill("/", held = false), form.keySeparator, "a separator set by hand is never undone")
    }

    @Test
    fun `a default namespace the file holds is not offered, the other deductions are`() {
        val plan = WizardPlan.of(poFiles, emptySet(), cliConfig)

        val form = WizardPlan.formOf(plan, Config(defaultNs = "shared"), held = setOf("defaultNs"), autoPickedLocalization = null)

        Assertions.assertEquals(WizardPlan.Offer.HELD, form.offers[WizardPlan.Field.DEFAULT_NS], "Apply would keep the file's value")
        Assertions.assertEquals(WizardPlan.Offer.TICKED, form.offers[WizardPlan.Field.GETTEXT])
    }

    @Test
    fun `separators the file holds show its values`() {
        val plan = WizardPlan.of(poFiles, emptySet(), cliConfig)
        val current = Config(keySeparator = ".", nsSeparator = ":")

        val form = WizardPlan.formOf(plan, current, held = setOf("keySeparator", "nsSeparator"), autoPickedLocalization = null)

        Assertions.assertEquals(WizardPlan.Prefill(".", held = true), form.keySeparator, "the file's value, not the i18next one")
        Assertions.assertEquals(WizardPlan.Prefill(":", held = true), form.nsSeparator)
    }

    @Test
    fun `a translations root the file holds shows its value`() {
        val plan = WizardPlan.of(poFiles, emptySet())

        val form = WizardPlan.formOf(plan, Config(translationsRoot = "shared/i18n"), setOf("translationsRoot"), null)

        Assertions.assertEquals(WizardPlan.Prefill("shared/i18n", held = true), form.root)
    }

    @Test
    fun `every field is named as the settings name it`() {
        for (field in WizardPlan.Field.entries) {
            val name = WizardPlan.settingName(field)
            Assertions.assertTrue(
                name in Config.SCOPES,
                "$field writes $name, which Config.SCOPES does not know: the file could never be seen holding it"
            )
        }
    }

    // -- Nuxt layers

    private val nuxtApp = VueI18nConfig("nuxt.config.ts", translationsRoot = "i18n/locales")
    private val layered = listOf(
        "i18n/locales/en.json", "i18n/locales/fr.json",
        "layers/base/i18n/locales/en.json", "layers/base/i18n/locales/fr.json",
        "layers/shop/locales/en.yaml",
    )

    @Test
    fun `each Nuxt layer with catalogues is a module of its template alone, beside the application's root`() {
        val plan = WizardPlan.of(
            layered, setOf("vue-i18n"), vueConfig = nuxtApp,
            layers = listOf(
                WizardPlan.Layer("layers/base/i18n/locales", "layers/base/nuxt.config.ts"),
                WizardPlan.Layer("layers/shop/locales", "layers/shop"),
            ),
        )

        Assertions.assertEquals("i18n/locales", plan.root.detected)
        Assertions.assertFalse(plan.root.widened)
        Assertions.assertEquals(
            listOf(
                WizardPlan.TemplatePlan(ModuleConfig(name = "base", pathTemplate = "layers/base/i18n/locales/{lang}.json"), "layers/base/nuxt.config.ts"),
                WizardPlan.TemplatePlan(ModuleConfig(name = "shop", pathTemplate = "layers/shop/locales/{lang}.yaml"), "layers/shop"),
            ),
            plan.layers,
        )
        // No root directory: Nuxt merges a layer's messages into the application's.
        Assertions.assertTrue(plan.layers.all { it.module.rootDirectory.isEmpty() })
    }

    @Test
    fun `a layer without catalogues proposes nothing`() {
        val plan = WizardPlan.of(
            listOf("i18n/locales/en.json"), emptySet(), vueConfig = nuxtApp,
            layers = listOf(WizardPlan.Layer("layers/ui/i18n/locales", "layers/ui")),
        )

        Assertions.assertEquals(emptyList<WizardPlan.TemplatePlan>(), plan.layers)
    }

    @Test
    fun `without a stated root, the layers' catalogues do not widen the application's`() {
        val plan = WizardPlan.of(
            layered.filterNot { it.startsWith("layers/shop") }, emptySet(),
            layers = listOf(WizardPlan.Layer("layers/base/i18n/locales", "layers/base")),
        )

        Assertions.assertEquals("i18n/locales", plan.root.detected)
        Assertions.assertFalse(plan.root.widened)
        Assertions.assertEquals(1, plan.layers.size)
    }
}
