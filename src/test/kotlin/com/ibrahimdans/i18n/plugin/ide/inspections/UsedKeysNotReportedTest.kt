package com.ibrahimdans.i18n.plugin.ide.inspections

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.ibrahimdans.i18n.plugin.ide.IdeKeyUsageIndex
import com.ibrahimdans.i18n.plugin.ide.inspection.UnusedTranslationKeyInspection
import com.ibrahimdans.i18n.plugin.ide.runVue
import com.ibrahimdans.i18n.plugin.ide.usages.CodeUsageIndexService
import com.ibrahimdans.i18n.plugin.utils.PluginBundle
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.psi.PsiDocumentManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Calls using a key without writing it whole: *Unused translation key*, one *Delete* away, must leave their keys alone. */
class UsedKeysNotReportedTest : PlatformBaseTest() {

    /** The names of the keys of [translations] reported unused when [code] is the project's only source. */
    private fun unused(translations: String, code: String, file: String = "src/App.tsx", locale: String = "locales/en/translation.json"): List<String> {
        addFileToProject(file, code)
        myFixture.enableInspections(UnusedTranslationKeyInspection::class.java)
        myFixture.configureFromExistingVirtualFile(addFileToProject(locale, translations).virtualFile)
        return myFixture.doHighlighting()
            .filter { it.description == "No reference to this key found in code" }
            .map { it.text.trim('"') }
    }

    /** `step_one` reads as a plural form, and is a key of its own: only `step` was looked for in the code. */
    @Test
    fun `a key named like a plural form and written whole is used`() {
        assertEquals(listOf("step_two"), unused("""{"step_one": "a", "step_two": "b"}""", "export const m = () => i18n.t('step_one');"))
    }

    // ── A key built at runtime ────────────────────────────────────────────────

    @Test
    fun `a concatenation reaches the keys starting with its literal head`() {
        assertEquals(listOf("away"), unused("""{"errors": {"notFound": "a", "other": "b"}, "away": "c"}""", "export const m = (code: string) => i18n.t('errors.' + code);"))
    }

    @Test
    fun `a concatenation reaches keys sharing the start of their name`() {
        assertEquals(listOf("state_ok"), unused("""{"status_ok": "a", "state_ok": "b"}""", "export const m = (code: string) => i18n.t('status_' + code);"))
    }

    @Test
    fun `a template reaches keys sharing the start of their name`() {
        assertEquals(listOf("state_ok"), unused("""{"status_ok": "a", "state_ok": "b"}""", "export const m = (code: string) => i18n.t(`status_\${code}`);"))
    }

    @Test
    fun `a template passed to no translation call reaches no key sharing its start`() {
        assertEquals(listOf("status_ok"), unused("""{"status_ok": "a"}""", "export const m = (code: string) => console.log(`status_\${code}`);"))
    }

    @Test
    fun `a concatenation ending with a literal reaches the keys with both ends`() {
        assertEquals(listOf("icon"), unused("""{"menu": {"home": {"label": "a", "icon": "b"}}}""", "export const m = (id: string) => i18n.t('menu.' + id + '.label');"))
    }

    @Test
    fun `a concatenation with an unknown start reaches the keys sharing its end`() {
        assertEquals(
            listOf("icon", "subtitle"),
            unused("""{"home": {"title": "a", "icon": "b"}, "subtitle": "c"}""", "export const m = (prefix: string) => i18n.t(prefix + '.title');"),
        )
    }

    @Test
    fun `an unknown start followed by a piece of a name reaches nothing`() {
        assertEquals(listOf("items"), unused("""{"items": "a"}""", "export const m = (name: string) => i18n.t(name + 's');"))
    }

    @Test
    fun `a concatenation of literals names its key`() {
        assertEquals(listOf("away"), unused("""{"menu": {"home": "a", "away": "b"}}""", "export const m = () => i18n.t('menu.' + 'home');"))
    }

    @Test
    fun `a concatenation reaches the namespace and key prefix of its hook`() {
        assertEquals(listOf("lost"), unused("""{"deal": {"stages": {"won": "a"}}, "stages": {"lost": "b"}}""", "import { useTranslation } from 'react-i18next';\nexport const A = ({ s }) => { const { t } = useTranslation('crm', { keyPrefix: 'deal' }); return t('stages.' + s); };", locale = "locales/en/crm.json"))
    }

    @Test
    fun `a concatenation in a ternary or an array of keys counts`() {
        assertEquals(listOf("c"), unused("""{"a": {"x": "a"}, "b": {"y": "b"}, "c": "c"}""", "export const m = (k: string, on: boolean) => [i18n.t(on ? 'a.' + k : 'z'), i18n.t(['b.' + k, 'z'])];"))
    }

    @Test
    fun `a concatenation starting with a ternary reaches the keys of both branches`() {
        assertEquals(listOf("c"), unused("""{"x": {"a": "a"}, "y": {"b": "b"}, "c": "c"}""", "export const m = (a: string, k: string) => i18n.t((a === 'k' ? 'x.' : 'y.') + k);"))
    }

    @Test
    fun `a concatenation passed to ngx-translate or Transloco counts`() {
        assertEquals(listOf("c"), unused("""{"a": {"x": "a"}, "b": {"y": "b"}, "c": "c"}""", "export class A { m(k: string) { return [this.translate.instant('a.' + k), this.translocoService.translate('b.' + k)]; } }", file = "src/app.ts"))
    }

    @Test
    fun `a computed id passed to formatMessage counts`() {
        assertEquals(
            listOf("d"),
            unused(
                """{"a": {"x": "a"}, "b": {"y": "b"}, "c": {"z": "c"}, "d": "d"}""",
                "export const m = (intl: any, k: string, on: boolean) => [intl.formatMessage({ id: 'a.' + k }), " +
                    "intl.formatMessage({ id: `b.\${k}` }), intl.formatMessage({ id: on ? 'c.' + k : 'a.x' })];",
            ),
        )
    }

    @Test
    fun `a computed default message names no key`() {
        assertEquals(listOf("b"), unused("""{"a": "a", "Hi": {"b": "b"}}""", "export const m = (intl: any, k: string) => intl.formatMessage({ id: 'a', defaultMessage: 'Hi.' + k });"))
    }

    @Test
    fun `a computed id passed to a svelte-i18n store counts`() {
        assertEquals(listOf("b"), unused("""{"a": {"x": "a"}, "b": "b"}""", "import { format } from 'svelte-i18n';\nexport const m = (k) => \$format({ id: 'a.' + k });", file = "src/a.ts"))
    }

    @Test
    fun `a computed key of Trans or FormattedMessage counts`() {
        assertEquals(
            listOf("d"),
            unused(
                """{"a": {"x": "a"}, "b": {"y": "b"}, "c": {"z": "c"}, "d": "d"}""",
                "export const A = ({ k }) => <div><Trans i18nKey={'a.' + k} /><Trans i18nKey={`b.\${k}`} /><FormattedMessage id={'c.' + k} /></div>;",
            ),
        )
    }

    @Test
    fun `a computed key of Trans is read in the namespace of the tag`() {
        assertEquals(
            listOf("d"),
            unused("""{"a": {"x": "a"}, "b": {"y": "b"}, "d": "d"}""", "export const A = ({ k }) => <div><Trans ns=\"crm\" i18nKey={'a.' + k} /><Trans ns=\"crm\" i18nKey={`b.\${k}`} /></div>;", locale = "locales/en/crm.json"),
        )
    }

    @Test
    fun `a computed keypath or v-t of a Vue template counts`() = runVue {
        assertEquals(
            listOf("e"),
            unused(
                """{"a": {"x": "a"}, "b": {"y": "b"}, "c": {"z": "c"}, "d": {"w": "d"}, "e": "e"}""",
                "<template>\n  <div>\n    <i18n-t :keypath=\"'a.' + k\"></i18n-t>\n    <I18nT v-bind:keypath=\"`b.\${k}`\"></I18nT>\n" +
                    "    <p v-t=\"'c.' + k\"></p>\n    <p v-t=\"{ path: 'd.' + k }\"></p>\n  </div>\n</template>\n",
                file = "src/App.vue",
            ),
        )
    }

    @Test
    fun `a computed string of another Vue attribute names no key`() = runVue {
        assertEquals(
            listOf("x"),
            unused("""{"a": {"x": "a"}}""", "<template>\n  <p :title=\"'a.' + k\" v-t=\"{ path: p, args: { l: 'a.' + k } }\"></p>\n</template>\n", file = "src/App.vue"),
        )
    }

    @Test
    fun `a computed value of another attribute names no key`() {
        assertEquals(listOf("x"), unused("""{"a": {"x": "a"}}""", "export const A = ({ k }) => <p title={'a.' + k} />;"))
    }

    @Test
    fun `a concatenation passed to a method of next-intl's t counts`() {
        assertEquals(listOf("y"), unused("""{"page": {"a": {"x": "a"}}, "a": {"y": "b"}}""", "import { useTranslations } from 'next-intl';\nexport const A = ({ k }) => { const t = useTranslations('page'); return t.rich('a.' + k, {}); };", locale = "messages/en.json"))
    }

    @Test
    fun `a concatenation passed to no translation call reaches nothing`() {
        assertEquals(listOf("notFound"), unused("""{"errors": {"notFound": "a"}}""", "export const m = (code: string) => console.log('errors.' + code, 'err' + code);"))
    }

    /** `'a.' + key | translate`: the pipe takes the whole sum. */
    @Test
    fun `a concatenation piped to translate in an Angular template counts`() {
        addFileToProject("node_modules/@angular/core/package.json", """{"name": "@angular/core", "version": "17.0.0"}""")
        addFileToProject("package.json", """{"dependencies": {"@angular/core": "17.0.0"}}""")
        addFileToProject(
            "src/app/app.component.ts",
            "import { Component } from '@angular/core';\n" +
                "@Component({ selector: 'app-root', templateUrl: './app.component.html' })\nexport class AppComponent { k = 'x'; }",
        )
        val template = "<p>{{ 'a.' + k | translate }}</p><p>{{ ('b.' + k) | transloco }}</p>"
        assertEquals(
            listOf("c"),
            unused("""{"a": {"x": "a"}, "b": {"y": "b"}, "c": "c"}""", template, file = "src/app/app.component.html"),
        )
    }

    private fun laravel(translations: String, code: String): List<String> {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        return unused(translations, "<?php $code", file = "src/a.php")
    }

    @Test
    fun `a PHP concatenation reaches the keys starting with its literal head`() {
        assertEquals(listOf("away"), laravel("""{"errors": {"notFound": "a"}, "away": "c"}""", "echo __('errors.' . \$code);"))
    }

    @Test
    fun `a PHP concatenation starting with a ternary reaches the keys of both branches`() {
        assertEquals(listOf("away"), laravel("""{"x": {"a": "a"}, "y": {"b": "b"}, "away": "c"}""", "echo __((\$on ? 'x.' : 'y.') . \$k);"))
    }

    @Test
    fun `a PHP concatenation with an unknown start reaches the keys sharing its end`() {
        assertEquals(
            listOf("icon", "items"),
            laravel("""{"home": {"title": "a", "icon": "b"}, "items": "c"}""", "echo __(\$prefix . '.title') . __(\$name . 's');"),
        )
    }

    @Test
    fun `a PHP key in double quotes is used, computed or not`() {
        assertEquals(
            listOf("away"),
            laravel("""{"errors": {"notFound": "a"}, "menu": {"home": "b"}, "away": "c"}""", "echo __(\"errors.\$code\") . __(\"menu.home\");"),
        )
    }

    @Test
    fun `a PHP call naming a group uses the keys under it`() {
        assertEquals(listOf("away"), laravel("""{"errors": {"notFound": "a"}, "away": "c"}""", "\$all = __('errors');"))
    }

    // ── A call reading an object ──────────────────────────────────────────────

    @Test
    fun `returnObjects uses every key under its own`() {
        assertEquals(listOf("x"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "export const m = () => i18n.t('menu', { returnObjects: true });"))
    }

    @Test
    fun `without returnObjects a call uses its own key only`() {
        assertEquals(listOf("home", "help", "x"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "export const m = () => i18n.t('menu', { count: 1 });"))
    }

    @Test
    fun `returnObjects known at runtime uses every key under its own`() {
        assertEquals(
            listOf("x"),
            unused(
                """{"menu": {"home": "a"}, "nav": {"help": "b"}, "menus": {"x": "c"}}""",
                "export const m = (all: boolean, returnObjects: boolean) => [i18n.t('menu', { returnObjects: all }), i18n.t('nav', { returnObjects })];",
            ),
        )
    }

    @Test
    fun `returnObjects uses every key under the one a constant holds`() {
        addFileToProject("src/keys.ts", "export const KEYS = { nav: 'nav' } as const;")
        assertEquals(
            listOf("x"),
            unused(
                """{"menu": {"home": "a"}, "nav": {"help": "b"}, "menus": {"x": "c"}}""",
                "import { KEYS } from './keys';\nconst KEY = 'menu';\nconst OTHER = 'menus';\n" +
                    "export const m = () => [i18n.t(KEY, { returnObjects: true }), i18n.t(KEYS.nav, { returnObjects: true }), i18n.t(OTHER)];",
            ),
        )
    }

    @Test
    fun `returnObjects uses every key under both values of a constant`() {
        assertEquals(
            listOf("x"),
            unused(
                """{"menu": {"home": "a"}, "nav": {"help": "b"}, "menus": {"x": "c"}}""",
                "export const m = (all: boolean) => { const key = all ? 'menu' : 'nav'; return i18n.t(key, { returnObjects: true }); };",
            ),
        )
    }

    @Test
    fun `returnObjects false uses its own key only`() {
        assertEquals(listOf("home"), unused("""{"menu": {"home": "a"}}""", "export const m = () => i18n.t('menu', { returnObjects: false });"))
    }

    @Test
    fun `the other strings of a call reading an object are not read`() {
        assertEquals(listOf("home", "help"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "export const m = () => i18n.t('menus', { returnObjects: true, defaultValue: 'menu' });"))
    }

    @Test
    fun `t raw uses every key under its own in its hook's namespace`() {
        assertEquals(listOf("help"), unused("""{"page": {"menu": {"home": "a"}}, "menu": {"help": "b"}}""", "import { useTranslations } from 'next-intl';\nexport const A = () => { const t = useTranslations('page'); return t.raw('menu'); };", locale = "messages/en.json"))
    }

    @Test
    fun `tm uses every key under its own`() {
        assertEquals(listOf("x"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "import { useI18n } from 'vue-i18n';\nexport const a = () => { const { tm } = useI18n(); return tm('menu'); };", file = "src/a.ts"))
    }

    @Test
    fun `svelte-i18n's json uses every key under its own`() {
        assertEquals(listOf("x"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "export const a = () => \$json('menu');", file = "src/a.ts"))
    }

    /** As the call counts for `common:menu` itself: nothing says which namespace it reads. */
    @Test
    fun `an object read declaring no namespace reaches every namespace`() {
        assertEquals(listOf("x"), unused("""{"menu": {"home": "a", "sub": {"help": "b"}}, "menus": {"x": "c"}}""", "export const m = () => i18n.t('menu', { returnObjects: true });", locale = "locales/en/common.json"))
    }

    // ── The links between translations ────────────────────────────────────────

    /** How often `save` is used after `button` became [button], a first question running [during] while it read the links. */
    private fun usagesOfSave(button: String, during: (write: (String) -> Unit) -> Unit): Int? {
        val translations = addFileToProject("locales/en/translation.json", """{"save": "Save", "button": "Click"}""")
        val index = IdeKeyUsageIndex(project)
        val service = CodeUsageIndexService.getInstance(project)
        assertEquals(0, index.usageCounts(listOf("save"))["save"])
        val write: (String) -> Unit = { value ->
            WriteCommandAction.runWriteCommandAction(project) {
                val document = myFixture.getDocument(translations)
                document.setText("""{"save": "Save", "button": "$value"}""")
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
        }
        write(button)
        service.onLinkedRead = { during(write) }
        try {
            index.usageCounts(listOf("save"))
        } catch (_: IndexNotReadyException) {
            // Interrupted, as by the IDE's own indexing.
        } finally {
            service.onLinkedRead = null
        }
        return index.usageCounts(listOf("save"))["save"]
    }

    @Test
    fun `links whose reading is interrupted are read by the next question`() {
        assertEquals(1, usagesOfSave("Click @:save") { throw IndexNotReadyException.create() })
    }

    @Test
    fun `a link written while they are read is read by the next question`() {
        assertEquals(1, usagesOfSave("Press") { write -> write("Click @:save") })
    }

    // ── What the call itself shows ────────────────────────────────────────────

    private fun unresolved(code: String, file: String = "App.tsx"): List<String> {
        addFileToProject("locales/en/translation.json", """{"status_ok": "OK", "menu": {"home": "Home"}}""")
        myFixture.configureByText(file, code)
        return myFixture.doHighlighting()
            .filter { it.description?.contains(PluginBundle.getMessage("annotator.unresolved.key")) == true }
            .map { it.text.trim('\'') }
    }

    @Test
    fun `the literals of a concatenation are no keys to resolve`() {
        val code = "export const m = (c: string, on: boolean) => " +
            "[i18n.t('status_' + c), i18n.t(c + '.title'), i18n.t('status_' + (on ? 'on' : 'off'))];"
        assertEquals(emptyList<String>(), unresolved(code))
    }

    @Test
    fun `a key beside a concatenation is still checked`() {
        val code = "export const m = (c: string, on: boolean) => [i18n.t(on ? 'status_' + c : 'nope'), 'x' + i18n.t('nada')];"
        assertEquals(listOf("nope", "nada"), unresolved(code))
    }

    @Test
    fun `the literals of a PHP concatenation are no keys to resolve`() {
        addFileToProject("composer.json", """{"require": {"laravel/framework": "^11.0"}}""")
        assertEquals(listOf("nada"), unresolved("<?php echo __('status_' . \$c) . __('nada');", "a.php"))
    }

    @Test
    fun `the start of a concatenation still completes`() {
        addFileToProject("locales/en/translation.json", """{"menu": {"home": "Home", "help": "Help"}}""")
        myFixture.configureByText("App.tsx", "export const m = (c: string) => i18n.t('menu.<caret>' + c);")
        assertEquals(listOf("menu.help", "menu.home"), myFixture.completeBasic()?.map { it.lookupString }?.sorted())
    }
}
