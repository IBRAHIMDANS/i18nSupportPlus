package com.ibrahimdans.i18n.cli

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

/** The unused and unknown keys of `--code` ([CodeUsages]), per framework and project layout, through the command. */
class CodeUsagesTest {

    private val exampleProject = "../examples/react-multi-namespace"

    /**
     * The 1-based line where [fragment] is written, once, in [path] under [project]. The examples are
     * documentation and get edited (#698 added a comment line): reading the line off the file keeps
     * these tests about the line the report gives, not about the example's layout.
     */
    private fun lineOf(project: String, path: String, fragment: String): Int {
        val text = java.io.File(project, path).readText()
        val offset = text.indexOf(fragment)
        check(offset >= 0 && text.indexOf(fragment, offset + 1) < 0) { "'$fragment' is not written once in $path" }
        return text.substring(0, offset).count { it == '\n' } + 1
    }

    private class Run(val exit: Int, val out: String, val err: String)

    private fun check(vararg args: String): Run {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val exit = I18nCheck.run(args.toList(), PrintStream(out, true, Charsets.UTF_8), PrintStream(err, true, Charsets.UTF_8))
        return Run(exit, out.toString(Charsets.UTF_8).trimEnd(), err.toString(Charsets.UTF_8).trimEnd())
    }

    @Test
    fun `code - a key a template literal may build is not unused`() {
        val unused = JsonParser.parseString(check(exampleProject, "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray
        assertTrue(unused.none { it.asString.startsWith("deposit-box:status.") }, unused.toString())
    }

    /** What the plugin underlines there: each namespace of `useTranslations` prefixes its keys. */
    @Test
    fun `code - next-intl example, the keys read under their namespace`() {
        val project = "../examples/next-intl"
        val run = check(project, "--code")
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains(
                """
                Unknown keys: 3
                  app/[locale]/Cart.tsx:${lineOf(project, "app/[locale]/Cart.tsx", "'discount'")}  discount
                  app/[locale]/PrivacySettings.tsx:${lineOf(project, "app/[locale]/PrivacySettings.tsx", "'cookies.expiry'")}  cookies.expiry
                  app/[locale]/page.tsx:${lineOf(project, "app/[locale]/page.tsx", "'doesNotExist'")}  doesNotExist
                """.trimIndent(),
            ),
            run.out,
        )
    }

    /** The `.vue` templates and scripts are read, and a component's `<i18n>` block holds keys for its own calls. */
    @Test
    fun `code - vue-i18n example, templates read and component blocks known`() {
        val project = "../examples/vue-i18n"
        val run = check(project, "--code")
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains(
                """
                Unknown keys: 2
                  src/App.vue:${lineOf(project, "src/App.vue", "'home.doesNotExist'")}  home.doesNotExist
                  src/components/WelcomeBanner.vue:${lineOf(project, "src/components/WelcomeBanner.vue", "'farewell'")}  farewell
                """.trimIndent(),
            ),
            run.out,
        )
    }

    /**
     * What the plugin underlines in the Transloco example: the templates' pipes, directives and `read:`
     * blocks are read, and the keys of the `admin` scope file are spelled `admin.…`, as the code writes them.
     */
    @Test
    fun `code - transloco example, templates read and scope keys spelled with their scope`() {
        val run = check("../examples/angular-transloco/transloco", "--code")
        assertTrue(run.out.contains("missing  admin.onlyInEnglish"), run.out)
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains(
                """
                Unknown keys: 3
                  src/app/admin/admin-panel.component.html:6  doesNotExist
                  src/app/app.component.html:20  home.doesNotExist
                  src/app/app.component.html:22  title
                """.trimIndent(),
            ),
            run.out,
        )
    }

    /** What the plugin underlines in the react-intl example: descriptor ids, inline and catalogued, and `<FormattedMessage id>`; `defaultMessage` is no key. */
    @Test
    fun `code - react-intl example, descriptors and FormattedMessage read from the preset`() {
        val project = "../examples/react-intl"
        val run = check(project, "--code")
        assertTrue(run.out.contains("missing  home.only_in_english"), run.out)
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains(
                """
                Unknown keys: 3
                  src/App.tsx:${lineOf(project, "src/App.tsx", "\"home.does_not_exist\"")}  home.does_not_exist
                  src/Cart.tsx:${lineOf(project, "src/Cart.tsx", "\"cart.does_not_exist\"")}  cart.does_not_exist
                  src/Orders.tsx:${lineOf(project, "src/Orders.tsx", "\"orders.status.does_not_exist\"")}  orders.status.does_not_exist
                """.trimIndent(),
            ),
            run.out,
        )
    }

    /** What the plugin underlines in the Lingui example: `i18n._`, `msg` once Lingui is imported, and the source-text `<Trans>` under the msgid the macro builds. */
    @Test
    fun `code - lingui example, PO catalogues against msg, i18n _ and source-text Trans`() {
        val project = "../examples/lingui"
        val run = check(project, "--code")
        assertTrue(run.out.contains("missing  messages:about.beta"), run.out)
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains("Unknown keys: 1\n  src/App.tsx:${lineOf(project, "src/App.tsx", "\"checkout.coupon\"")}  checkout.coupon"),
            run.out,
        )
    }

    @Test
    fun `code - ngx-translate example, pipes, directives and service calls read`() {
        val run = check("../examples/angular-transloco/ngx-translate", "--code")
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(run.out.contains("Unknown keys: 1\n  src/app/app.component.html:18  home.doesNotExist"), run.out)
    }

    /** What the plugin underlines in the svelte-i18n example: `$_`, `$t`, `$format` and `$json` in scripts and markup, `$_` unwrapped in a `.ts`. */
    @Test
    fun `code - svelte-i18n example, components' scripts and markup read`() {
        val project = "../examples/svelte-i18n"
        val run = check(project, "--code")
        assertTrue(run.out.contains("missing  only_in_english"), run.out)
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertTrue(
            run.out.contains("Unknown keys: 1\n  src/App.svelte:${lineOf(project, "src/App.svelte", "\"does.not.exist\"")}  does.not.exist"),
            run.out,
        )
    }

    /**
     * What the plugin underlines in the Laravel example: helpers, the translator and Blade's directives,
     * a file's key under its file's namespace, a JSON phrase whole. The package override, `courier::messages:sent`,
     * is used by `__('courier::messages.sent')` and, overridden in `en` only, is not missing in `fr`; the key of a
     * package without an override, `courier::tracking.link`, is neither read nor reported.
     */
    @Test
    fun `code - laravel example, PHP calls and Blade views read`() {
        val project = "../examples/laravel"
        val run = check(project, "--code")
        assertTrue(run.out.contains("Unused keys: none"), run.out)
        assertFalse(run.out.contains("courier::"), run.out)
        assertTrue(
            run.out.contains(
                """
                Unknown keys: 3
                  app/Http/Controllers/HomeController.php:${lineOf(project, "app/Http/Controllers/HomeController.php", "'messages.does_not_exist'")}  messages.does_not_exist
                  resources/views/cart.blade.php:${lineOf(project, "resources/views/cart.blade.php", "'messages.cart.lines'")}  messages.cart.lines
                  resources/views/welcome.blade.php:${lineOf(project, "resources/views/welcome.blade.php", "'messages.not_in_any_file'")}  messages.not_in_any_file
                """.trimIndent(),
            ),
            run.out,
        )
    }

    /**
     * A package's key is read under the namespace of its override, an unknown one reported as written; its keys are
     * missing only in a locale overriding the package file without them, not in one overriding nothing of the package.
     */
    @Test
    fun `code - Laravel package override keys read, missing only where the package file is overridden`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("composer.json", """{"require": {"laravel/framework": "^13.0"}}""")
        write("lang/en/messages.php", "<?php\nreturn ['sent' => 'Sent'];\n")
        write("lang/fr/messages.php", "<?php\nreturn ['sent' => 'Envoyé'];\n")
        write("lang/de/messages.php", "<?php\nreturn ['sent' => 'Gesendet'];\n")
        write("lang/vendor/courier/en/messages.php", "<?php\nreturn ['sent' => 'On its way', 'late' => 'Late'];\n")
        write("lang/vendor/courier/fr/messages.php", "<?php\nreturn ['sent' => 'En route'];\n")
        write("app/page.php", "<?php\necho __('messages.sent') . __('courier::messages.sent') . __('courier::messages.late');\necho __('courier::messages.unknown') . __('mailer::messages.sent');\n")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(emptyList<String>(), report["unused"].asJsonArray.map { it.asString })
        assertEquals(listOf("courier::messages.unknown"), report["unknown"].asJsonArray.map { it.asJsonObject["key"].asString })
        val missing = report["locales"].asJsonArray.associate { locale ->
            locale.asJsonObject["locale"].asString to locale.asJsonObject["missing"].asJsonArray.map { it.asString }
        }
        // `fr` overrides the file without `late`; `de` overrides nothing of `courier` and keeps the package's own.
        assertEquals(mapOf("de" to emptyList(), "en" to emptyList(), "fr" to listOf("courier::messages:late")), missing)
    }

    /** `__('messages.auth')` returns the array of the group, `__('pages')` that of the file. */
    @Test
    fun `code - the keys of a Laravel group read whole are used`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("composer.json", """{"require": {"laravel/framework": "^13.0"}}""")
        write("lang/en/messages.php", "<?php\nreturn ['auth' => ['failed' => 'Failed'], 'author' => ['dead' => 'Dead']];\n")
        write("lang/en/pages.php", "<?php\nreturn ['title' => 'Title', 'menu' => ['home' => 'Home']];\n")
        write("app/page.php", "<?php\n\$a = [__('messages.auth'), trans('pages')];\n")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(listOf("messages:author.dead"), report["unused"].asJsonArray.map { it.asString })
    }

    /** A file read whole names no key: neither is it an unknown one, nor are its keys unused, a package's included. */
    @Test
    fun `code - a Laravel file read whole is known and uses its keys`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("composer.json", """{"require": {"laravel/framework": "^13.0"}}""")
        write("lang/en/pages.php", "<?php\nreturn ['title' => 'Title', 'menu' => ['home' => 'Home']];\n")
        write("lang/en/dead.php", "<?php\nreturn ['key' => 'Dead'];\n")
        write("lang/vendor/courier/en/mail.php", "<?php\nreturn ['sent' => 'Sent', 'deep' => ['one' => 'One']];\n")
        write("app/page.php", "<?php\n\$a = [__('pages'), trans('courier::mail'), __('nowhere'), __('mailer::mail')];\n")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(listOf("dead:key"), report["unused"].asJsonArray.map { it.asString })
        assertEquals(listOf("nowhere"), report["unknown"].asJsonArray.map { it.asJsonObject["key"].asString })
    }

    /** `returnObjects` reads the object under the key, known to the IDE; `false` reads a text. */
    @Test
    fun `code - i18next returnObjects uses the keys under its own`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("package.json", """{"dependencies": {"i18next": "^25.0.0"}}""")
        write(
            "locales/en/common.json",
            """{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}, "nav": {"up": "d"}, "tabs": {"one": {"a": "e"}}, "off": {"y": "f"}, "steps": {"z": "g"}}""",
        )
        write(
            "src/app.ts",
            """
            const KEY = 'common:steps';
            export const a = (t, id, returnObjects) => [
              t('common:menu', { returnObjects: true }), t('common:nav', { returnObjects }), t(KEY, { returnObjects: true }),
              t(`common:tabs.${'$'}{id}`, { returnObjects: true }), t('common:off', { returnObjects: false }),
            ];
            """.trimIndent(),
        )

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(listOf("common:menus.x", "common:off.y"), report["unused"].asJsonArray.map { it.asString })
    }

    @Test
    fun `code - php files are read in a Laravel project only`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("lang/en.json", """{"Hello": "Hello"}""")
        write("app/page.php", "<?php echo __('Hello');")
        fun unused() = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray.map { it.asString }

        assertEquals(listOf("Hello"), unused())
        write("composer.json", """{"require": {"laravel/framework": "^13.0"}}""")
        assertEquals(emptyList<String>(), unused())
    }

    @Test
    fun `code - a html file is read as a template in an Angular project only`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en.json", """{"a": "A"}""")
        write("src/page.html", "<p>{{ 'a' | translate }}</p>")
        fun unused() = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray.map { it.asString }

        assertEquals(listOf("a"), unused())
        write("package.json", """{"dependencies": {"@angular/core": "^20.0.0"}}""")
        assertEquals(emptyList<String>(), unused())
    }

    @Test
    fun `code - a module's preset chooses the calls read`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("app/locales/en.json", """{"a": "A", "b": "B"}""")
        // A `t` taken from no `useI18n()` is not vue-i18n's: under its preset, `a` is unused.
        write("app/src/App.vue", "<script setup>\nimport { t } from './other';\nt('a');\n</script>\n<template>{{ \$t('b') }}</template>")
        write("i18n-check.json", """{"modules": [{"name": "app", "rootDirectory": "app", "preset": "vue-i18n"}]}""")

        val unused = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray
        assertEquals(listOf("a"), unused.map { it.asString })
    }

    /** The `--code` JSON report of a monorepo with `apps/web` and `apps/admin`, and the [extra] modules, written by [files]. */
    private fun monorepo(project: Path, extra: String = "", files: (write: (String, String) -> Unit) -> Unit): com.google.gson.JsonObject {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write(
            "i18n-check.json",
            """{"modules": [{"name": "web", "rootDirectory": "apps/web"}, {"name": "admin", "rootDirectory": "apps/admin"}$extra]}""",
        )
        files(::write)
        return JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
    }

    private fun com.google.gson.JsonObject.unusedOf(module: String): List<String> =
        this["modules"].asJsonArray.map { it.asJsonObject }.single { it["module"].asString == module }["unused"].asJsonArray.map { it.asString }

    @Test
    fun `code - in a monorepo, a module's key used by another module's code only is unused`(@TempDir project: Path) {
        val report = monorepo(project) { write ->
            write("apps/web/locales/en.json", """{"title": "Web", "home": "Home"}""")
            write("apps/web/src/App.tsx", "t('home');\n")
            write("apps/admin/locales/en.json", """{"title": "Admin"}""")
            write("apps/admin/src/App.tsx", "t('title');\n")
        }
        assertEquals(listOf("title"), report.unusedOf("web"))
        assertEquals(emptyList<String>(), report.unusedOf("admin"))
        assertEquals(0, report["unknown"].asJsonArray.size())
    }

    @Test
    fun `code - in a monorepo, a call to a key of another module only is unknown, with its file and line`(@TempDir project: Path) {
        val report = monorepo(project) { write ->
            write("apps/web/locales/en.json", """{"billing": {"total": "Total"}}""")
            write("apps/web/src/App.tsx", "t('billing.total');\n")
            write("apps/admin/locales/en.json", """{"title": "Admin"}""")
            write("apps/admin/src/App.tsx", "t('title');\nt('billing.total');\n")
        }
        val unknown = report["unknown"].asJsonArray.single().asJsonObject
        assertEquals("billing.total", unknown["key"].asString)
        assertEquals("apps/admin/src/App.tsx", unknown["file"].asString)
        assertEquals(2, unknown["line"].asInt)
    }

    @Test
    fun `code - in a monorepo, a key built at runtime only reaches the keys of its own module`(@TempDir project: Path) {
        val report = monorepo(project) { write ->
            write("apps/web/locales/en.json", """{"status": {"open": "Open"}}""")
            write("apps/admin/locales/en.json", """{"status": {"open": "Open"}}""")
            write("apps/admin/src/App.tsx", "t(`status.\${state}`);\n")
        }
        assertEquals(listOf("status.open"), report.unusedOf("web"))
        assertEquals(emptyList<String>(), report.unusedOf("admin"))
    }

    @Test
    fun `code - a shared package's keys are used by the code of its codeRoots`(@TempDir project: Path) {
        val shared = """, {"name": "i18n", "rootDirectory": "packages/i18n", "codeRoots": "apps/web"}"""
        val report = monorepo(project, shared) { write ->
            write("apps/web/locales/en.json", """{"home": "Home"}""")
            write("apps/web/src/App.tsx", "t('home');\nt('save');\n")
            write("apps/admin/locales/en.json", """{"title": "Admin"}""")
            write("apps/admin/src/App.tsx", "t('title');\nt('cancel');\n")
            write("packages/i18n/locales/en.json", """{"save": "Save", "cancel": "Cancel"}""")
        }
        assertEquals(listOf("cancel"), report.unusedOf("i18n"))
        // `cancel` is no key of admin's: its code is not the shared package's.
        assertEquals(listOf("cancel"), report["unknown"].asJsonArray.map { it.asJsonObject["key"].asString })
    }

    @Test
    fun `code - a file outside every module is checked against every key`(@TempDir project: Path) {
        val report = monorepo(project) { write ->
            write("apps/web/locales/en.json", """{"home": "Home"}""")
            write("apps/admin/locales/en.json", """{"title": "Admin"}""")
            write("scripts/seed.ts", "t('home');\nt('title');\nt('gone');\n")
        }
        assertEquals(listOf("home"), report.unusedOf("web"))
        assertEquals(listOf("gone"), report["unknown"].asJsonArray.map { it.asJsonObject["key"].asString })
    }

    @Test
    fun `code - a key kept in a constant counts, imported or not, and an unknown one is reported at the call`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save"}, "page": {"home": "Home"}, "unused": "Unused"}""")
        write("src/keys.ts", "export const KEYS = { save: 'actions.save', gone: 'actions.gone' } as const;\n")
        write("src/App.tsx", "import { KEYS } from './keys';\nenum Titles { Home = 'page.home' }\nconst { t } = useTranslation('common');\nt(KEYS.save);\nt(Titles.Home);\nt(KEYS.gone);\n")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(listOf("common:unused"), report["unused"].asJsonArray.map { it.asString })
        val unknown = report["unknown"].asJsonArray.single().asJsonObject
        assertEquals("actions.gone", unknown["key"].asString)
        assertEquals(6, unknown["line"].asInt)
    }

    @Test
    fun `code - a constant imported by a tsconfig path alias counts, comments and trailing commas allowed`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save"}, "page": {"home": "Home"}}""")
        write("src/i18n/keys.ts", "export const KEYS = { save: 'actions.save' } as const;\n")
        write("src/i18n/titles.ts", "export enum Titles { Home = 'page.home' }\n")
        write("src/app/page.tsx", "import { KEYS } from '@/i18n/keys';\nimport { Titles } from '~titles';\nconst { t } = useTranslation('common');\nt(KEYS.save);\nt(Titles.Home);\n")
        write(
            "tsconfig.json",
            """
            {
              // create-next-app's alias
              "compilerOptions": {
                "baseUrl": ".", /* the project's root */
                "paths": { "@/*": ["./src/*"], "~titles": ["src/i18n/titles.ts"], },
              },
            }
            """.trimIndent(),
        )

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(emptyList<String>(), report["unused"].asJsonArray.map { it.asString })
        assertEquals(0, report["unknown"].asJsonArray.size())
    }

    @Test
    fun `code - a jsconfig alias is read, and without paths or with another alias the constant stays unread`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        write("src/keys.js", "export const KEYS = { save: 'actions.save' };\n")
        write("src/App.jsx", "import { KEYS } from '@/keys';\nconst { t } = useTranslation('common');\nt(KEYS.save);\n")
        fun unused() = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray.map { it.asString }

        write("jsconfig.json", """{"compilerOptions": {"paths": {"@/*": ["src/*"]}}}""")
        assertEquals(emptyList<String>(), unused())
        write("jsconfig.json", """{"compilerOptions": {"baseUrl": "."}}""")
        assertEquals(listOf("common:actions.save"), unused())
        write("jsconfig.json", """{"compilerOptions": {"paths": {"#/*": ["src/*"]}}}""")
        assertEquals(listOf("common:actions.save"), unused())
    }

    @Test
    fun `code - a path alias inherited through extends counts, read from the folder of the file declaring it`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        write("src/i18n/keys.ts", "export const KEYS = { save: 'actions.save' } as const;\n")
        write("src/App.tsx", "import { KEYS } from '@/i18n/keys';\nconst { t } = useTranslation('common');\nt(KEYS.save);\n")
        fun unused() = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray.map { it.asString }

        // Simple: the root tsconfig.json only extends the base, which holds the paths (`.json` left out of `extends`).
        write("config/tsconfig.base.json", """{"compilerOptions": {"baseUrl": "..", "paths": {"@/*": ["src/*"]}}}""")
        write("tsconfig.json", """{"extends": "./config/tsconfig.base", "compilerOptions": {"strict": true}}""")
        assertEquals(emptyList<String>(), unused())

        // Chained, and `paths` without `baseUrl` resolve from the folder of the file declaring them.
        write("config/tsconfig.paths.json", """{"compilerOptions": {"paths": {"@/*": ["../src/*"]}}}""")
        write("config/tsconfig.base.json", """{"extends": ["@tsconfig/node20/tsconfig.json", "./tsconfig.paths.json"]}""")
        assertEquals(emptyList<String>(), unused())

        // The nearest file wins: an override of `paths` that names another folder leaves the constant unread.
        write("tsconfig.json", """{"extends": "./config/tsconfig.base.json", "compilerOptions": {"paths": {"@/*": ["lib/*"]}}}""")
        assertEquals(listOf("common:actions.save"), unused())
    }

    @Test
    fun `code - a cycle of extends is read once, and an extends naming a package is left out`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save"}}""")
        write("src/keys.ts", "export const KEYS = { save: 'actions.save' } as const;\n")
        write("src/App.tsx", "import { KEYS } from '@/keys';\nconst { t } = useTranslation('common');\nt(KEYS.save);\n")
        write("tsconfig.json", """{"extends": "./tsconfig.base.json"}""")
        write("tsconfig.base.json", """{"extends": ["@tsconfig/strictest", "./tsconfig.json"], "compilerOptions": {"paths": {"@/*": ["./src/*"]}}}""")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(emptyList<String>(), report["unused"].asJsonArray.map { it.asString })
    }

    @Test
    fun `code - each package of a monorepo reads the path aliases of its own tsconfig`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("locales/en/common.json", """{"actions": {"save": "Save", "open": "Open"}}""")
        write("tsconfig.base.json", """{"compilerOptions": {"paths": {"#shared/*": ["./packages/shared/*"]}}}""")
        write("tsconfig.json", """{"extends": "./tsconfig.base.json"}""")
        write("packages/shared/keys.ts", "export const KEYS = { save: 'actions.save' } as const;\n")
        write("packages/web/tsconfig.json", """{"extends": "../../tsconfig.base.json", "compilerOptions": {"baseUrl": ".", "paths": {"~/*": ["src/*"]}}}""")
        write("packages/web/src/keys.ts", "export const OPEN = { open: 'actions.open' } as const;\n")
        write(
            "packages/web/src/App.tsx",
            "import { OPEN } from '~/keys';\nconst { t } = useTranslation('common');\nt(OPEN.open);\n",
        )
        write("apps/admin/Admin.tsx", "import { KEYS } from '#shared/keys';\nconst { t } = useTranslation('common');\nt(KEYS.save);\n")

        // `~/*` comes from the package's own file, `#shared/*` from the root's, read by `apps/admin` which has none.
        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(emptyList<String>(), report["unused"].asJsonArray.map { it.asString })
    }

    @Test
    fun `code - next-intl's has asks whether a key exists, it is never unknown`(@TempDir project: Path) {
        Files.writeString(project.resolve("en.json"), """{"Nav": {"home": "Home"}}""")
        Files.writeString(project.resolve("Nav.tsx"), "export function Nav() { const t = useTranslations('Nav'); return t.has('beta') ? t('beta') : t('home'); }")

        val unknown = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unknown"].asJsonArray
        assertEquals(listOf("beta"), unknown.map { it.asJsonObject["key"].asString })
        assertEquals(1, unknown.single().asJsonObject["line"].asInt)
    }

    @Test
    fun `code - next-intl's raw uses the keys under its own`(@TempDir project: Path) {
        Files.writeString(project.resolve("en.json"), """{"Nav": {"links": {"home": "Home"}, "other": {"dead": "Dead"}}}""")
        Files.writeString(project.resolve("Nav.tsx"), "export function Nav() { const t = useTranslations('Nav'); return t.raw('links'); }")

        val unused = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray
        assertEquals(listOf("Nav.other.dead"), unused.map { it.asString })
    }

    @Test
    fun `code - vue-i18n's tm and svelte-i18n's json use the keys under their own`(@TempDir project: Path) {
        Files.writeString(
            project.resolve("en.json"),
            """{"nav": {"home": "Home"}, "menu": {"open": "Open"}, "faq": {"one": "One"}, "other": {"dead": "Dead"}}""",
        )
        Files.writeString(
            project.resolve("App.vue"),
            "<script setup>\nimport { useI18n } from 'vue-i18n';\nconst { tm } = useI18n();\nconst menu = tm('menu');\n</script>\n" +
                "<template><a v-for=\"link in \$tm('nav')\">{{ link }}</a></template>",
        )
        Files.writeString(project.resolve("Faq.svelte"), "<script>\nimport { json } from 'svelte-i18n';\n</script>\n{#each \$json('faq') as item}{item}{/each}")

        val report = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject
        assertEquals(listOf("other.dead"), report["unused"].asJsonArray.map { it.asString })
        assertEquals(0, report["unknown"].asJsonArray.size())
    }

    @Test
    fun `code - keptKeys are not unused, a dead key beside them still is`(@TempDir project: Path) {
        fun write(path: String, text: String) = project.resolve(path).also { Files.createDirectories(it.parent) }.let { Files.writeString(it, text) }
        write("i18n-check.json", """{ "defaultNs": "common", "keptKeys": "settings:tabs.*, errors.offline" }""")
        write("locales/en/common.json", """{ "errors": { "offline": "Offline", "dead": "Dead" } }""")
        write("locales/en/settings.json", """{ "tabs": { "ia": "AI" }, "title": "Settings" }""")
        write("src/App.tsx", "export const x = 1;")

        val unused = JsonParser.parseString(check(project.toString(), "--code", "--format", "json").out).asJsonObject["unused"].asJsonArray.map { it.asString }
        assertEquals(listOf("errors.dead", "settings:title"), unused)
    }
}
