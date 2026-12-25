# Setup and configuration

The setup wizard, and every setting of the plugin.

[← Back to the README](../README.md)

## Setup Wizard

On first launch, a wizard guides you through configuration in 3 steps:

1. **Framework detection** — auto-detects i18next, vue-i18n, next-intl, lingui, react-intl, ngx-translate, Transloco, svelte-i18n, i18n-js or Paraglide JS from your `package.json`, Laravel and Symfony (`symfony/translation`) from your `composer.json`, and Angular i18n from `@angular/localize` or an `angular.json` listing `i18n.locales`. It also reads, without running them, `next-i18next.config.js`, `lingui.config.*`, `transloco.config.*`, `i18next.config.*`, `nuxt.config.*` and the `backend.loadPath` of your i18next init: their literal values fill in the summary, each marked with the file it was read from, and a value built at runtime is left out
2. **Translation file discovery** — scans for `.json`, `.yaml`, `.yml`, `.po` and `.pot` files, and Java `.properties` bundles, in `locales/`, `locale/`, `i18n/`, `translations/`, `lang/` and `langs/` folders (PO/POT support requires the optional **Localization** plugin — see [Plugin Dependencies](../README.md#plugin-dependencies)), plus `messages/` when next-intl or Paraglide JS is detected
3. **Summary** — review and apply the configuration. In a monorepo, it proposes the modules it found, ticked by default; untick one to put it aside (see [Modules](#modules)):
   - one module per application holding catalogues (`apps/shop/public/locales`, `apps/admin/public/locales`), rooted at the application's folder — the one holding its `package.json` or `composer.json`, else the folder above `public/`, `src/`, `locales/`… —, named after it, with the framework its own manifest declares;
   - a module carrying the template `locales/{ns}/{lang}.json` when the catalogues keep one folder per namespace (`locales/common/en.json`), as read from a `loadPath` or seen in the files, so that `t('common:save')` finds its file;
   - in a Nuxt project, a module per [layer](https://nuxt.com/docs/guide/going-further/layers) holding catalogues — the local folders `extends` names, those under `layers/`, and the layers each of them extends in turn, every level down — carrying the layer's template (`layers/base/i18n/locales/{lang}.json`) and no root directory: Nuxt merges a layer's messages into the application's, so its keys resolve from the whole project. Layers from npm or `github:` are not read;
   - for a package others depend on (`packages/i18n`, named `@acme/i18n`) in a workspace (`pnpm-workspace.yaml`, or `workspaces` in `package.json`), its **Code directories** filled with the packages listing it in their dependencies (`apps/web, apps/admin`), editable before you apply

You can reopen it at any time from **Tools > i18n Support Plus > Run Setup Wizard…**.

![Setup Wizard step 1](img/Setup-wizard-step-1.png)
![Setup Wizard step 2](img/Setup-wizard-step-2.png)
![Setup Wizard step 3](img/Setup-wizard-step-3.png)

## Configuration

**Settings | Tools | i18n Support Plus**, with four pages below it: **Modules** (the applications of a monorepo), **Key Assistance Rules**, **Machine Translation** (see [Machine Translation](translation.md#machine-translation)) and **Reviews** (the name your reviews are signed with). The locale fields list the project's locales and still accept one typed by hand.

![Settings](img/settings.png)

### Share the configuration with your team

`.idea/i18nSettings.xml` is often kept out of version control, so each developer used to run the setup wizard again. Click **Export to i18n-check.json…** under *Setup and sharing*, near the bottom of the settings page: the project's settings are written to `i18n-check.json` at its root, for the team to commit. Once the file is there, the IDE reads the settings it names from it, and so does [`i18n-check`](checks.md#command-line-check) in CI.

- It takes the names of the settings below: `translationsRoot`, `excludedDirectories`, `excludedFileExtensions`, `jsConfiguration`, `defaultNs`, `fallbackNs`, `nsSeparator`, `keySeparator`, `pluralSeparator`, `firstComponentNs`, `flatKeys`, `gettext`, `gettextAliases`, `foldingPreferredLanguage` (the project reference locale), `ignoredLocales`, `regionalFallback`, `localeAliases`, `keptKeys`, `extractSorted`, `sortKeysAlphabetically`, `keyOrder` (`IGNORE_CASE`, `CHARACTER_CODE` or `NATURAL`), and `modules` (`name`, `rootDirectory`, `pathTemplate`, `fileTemplate`, `keyTemplate`, `preset`, `referenceLocale`, `callTemplate`, `writeDefaultValue`, `enabled`, `codeRoots`).
- A setting the file names wins over the IDE's, and is greyed out on the settings page: change it in the file, which **Edit i18n-check.json** opens. The key order travels with it: two developers with different orders would reorder the shared catalogues at every extraction. The others — folding, the gutter, the preview locale, inspections — stay on each machine.
- A module's *Active* box stays on each machine too: *Focus on This Module* sets an application aside for you only. A module the file sets aside (`"enabled": false`) stays aside for everyone.
- The file is read again as soon as it is saved. A name it does not know, or a file that does not parse, is reported in a notification, and the IDE keeps its own settings until it is fixed.
- While you edit it, the IDE completes the setting names and their values, and underlines a name it does not take or a value of the wrong type before you save. This needs the JSON plugin, bundled with every JetBrains IDE.
- The file is named after the command line check that first read it, and keeps that name although the IDE reads it too: renaming it would break the projects that already have one, for a name no clearer. A project without `i18n-check` in its CI uses it all the same, as the settings its team shares.

### Your translations

What a project sets first; the sections below it matter less and less often.

| Setting | Default | Description |
|---------|---------|-------------|
| Project reference locale | `en` | Locale the other locales are compared with and translated from, for a module that sets none; also what folding and hints show when no preview locale is set |
| Translations root directory | *(empty)* | Path from the project root to the translations directory. With modules, the files a module's path template designates are read wherever they are: this directory only bounds the other files |
| Default namespace | `translation` | Namespace(s) used for keys without a prefix, separated by `;`, `,` or whitespace. Left empty, the `defaultNS` of the project's `i18next.init({…})` — or `extract.defaultNS` of `i18next.config.ts` — is used, and the settings page says which file it was read from. `i18n-check` does not read those files: set the default namespace in `i18n-check.json` for the CLI |

### In the editor

| Setting | Default | Description |
|---------|---------|-------------|
| Show gutter icons | `true` | Display resolution badges in the editor gutter |
| Enable folding | `false` | Show translation values inline in place of the keys |
| Folding max length | `20` | Max characters shown in a folded translation |
| Preview locale | *(empty)* | Locale shown by inlay hints, first in the hover table and opened by Ctrl+click; the project reference locale when empty |

### Checks

| Setting | Default | Description |
|---------|---------|-------------|
| Warn in code when a key is missing from some locales | `false` | Warn when a key exists in some locales but not others |
| Locales not checked for missing keys | *(empty)* | Comma-separated locales (`de, pt-BR`) left out of the missing-key checks: a translation in progress or abandoned |
| Regional locales inherit from their language | `true` | A key `en-GB` lacks and `en` holds in the same module is not missing, as i18next, vue-i18n and next-intl read it from `en`: the table shows it as *Inherited*, *Stats* counts it as covered, and `i18n-check` follows. Orphan and empty keys of `en-GB` stay reported; without `en`, `en-GB` is checked in full |
| Keys used outside the code | *(empty)* | Comma-separated keys never reported as having no reference (`errors.*`, `*.label`): a key received from an API leaves no trace in the code |

### Key extraction

| Setting | Default | Description |
|---------|---------|-------------|
| Insert new keys in key order | `false` | Insert a new key at its place in the *Key order* instead of at the end |
| Re-sort JSON files after each new key | `false` | Sort the whole JSON translation file in the *Key order* after every key creation |
| Key order | Ignore case | Order used by the two settings above and by *Sort i18n Keys*: *Ignore case* (`apple`, `Banana`, `cherry`), *Character code, like the IDE* (`Banana`, `apple`, `cherry`), the order of the IDE's *Sort properties alphabetically*, or *Natural* (`item1`, `Item2`, `item10`), case ignored and numbers compared by value |

### Namespaces and separators

| Setting | Default | Description |
|---------|---------|-------------|
| Namespace separator | `:` | Separates namespace from key (e.g. `common:key`) |
| Key separator | `.` | Separates nested keys (e.g. `parent.child`) |
| Plural separator | `-` | Separates plural forms |
| Fallback namespaces | _(empty)_ | i18next `fallbackNS`: where a key under `useTranslation(…)` is also looked up, in order, when its own namespace lacks it. Read from the i18next configuration file when the plugin finds one |
| First component as namespace | `false` | Treat the first key component as the namespace (vue-i18n) |
| Treat keys as flat | `false` | Look a key up as a single property, without splitting (react-intl / FormatJS) |

### Where translations are searched

| Setting | Default | Description |
|---------|---------|-------------|
| Search in project files only | `true` | Skip libraries and external roots |
| i18next configuration files | *(empty)* | Files declaring i18next `resources` inline, comma-separated (`src/i18n.ts`). Left empty, the plugin finds them: the file that imports `i18next` and calls `.init({…})` or `createInstance({…})`, whatever its name, and `i18next.config.*` at the project root |
| Excluded directories | *(empty)* | Directory names skipped when scanning for translation files |
| Locale aliases | *(empty)* | Folder or file names that are no language code, mapped to their locale: `gb=en-GB, cn=zh-CN`. A `gb/` folder is then the `en-GB` locale, shown as `gb`, with its plural forms. Without an alias, a folder named with a country code (`gb`, `jp`, `ua`) is not read as a locale |
| Excluded file extensions | *(empty)* | Extensions on which annotations are suppressed (`php,vue`) |

### PHP / gettext

| Setting | Default | Description |
|---------|---------|-------------|
| PHP gettext and PO file support | `false` | Enable gettext/PO file support |
| gettext aliases | `gettext,_,__` | Function names recognized as gettext calls |

### Translation file formats

Per-format settings; the first one is the **indentation of the keys generated in YAML files** (2 spaces). JSON follows the IDE's code style.

### Setup and sharing

![Settings — the end of the page](img/settings-folding.png)

| Setting | Default | Description |
|---------|---------|-------------|
| Show setup wizard on new projects | `true` | Run the wizard the first time an unconfigured project opens |

**Export to i18n-check.json…** is there too: see [Share the configuration with your team](#share-the-configuration-with-your-team).

### Modules

*Settings | Tools | i18n Support Plus | Modules*. One entry per application of a monorepo: a **name**, a **root directory**, a **path template** designating its translation files (`locales/{lang}/{ns}.json`, `messages/{lang}.yml`), an optional **file template**, a **key template** saying how its code writes keys (`{ns}:{key}`, `{ns}.{key}`, `{key}`) and a framework **preset**. A diagnostics panel underneath says what each template resolves to.

A key's usages are looked for in its module's code, under its root directory; in the whole project when there is only one module. A shared translations package (`packages/i18n`, used by `apps/web` and `apps/admin`) has no code of its own: list the folders that use its keys in **Code directories**, `apps/web, apps/admin`, relative to the project (in `i18n-check.json`: `"codeRoots": ["apps/web", "apps/admin"]`). *Count Key Usages*, *Clean Up Keys with No Reference…*, the *no reference* inspection, navigation from a translation to its code and the agent tools then search there. `i18n-check --code` reads the code of the whole project.

A module can also write its own call at extraction, the **call template**: `translate({key})` turns `t('a.b', { name })` into `translate('a.b', { name })`. `{text}` writes the text extracted, quoted, where the call reads a default value: `t({key}, {text})` gives `t('greeting', 'Hello')`, for vue-i18n 9's `t(key, defaultMsg)` or a wrapper of your own. With i18next, *Write the default value in the call* does it without a template.

![Settings — modules](img/settings-modules.png)

### Key assistance rules

*Settings | Tools | i18n Support Plus | Key Assistance Rules*. Rules make other calls behave like `t`: a **trigger** (`translate`, `i18n.translate`, `__`) turns a function into a translation call, an **exclude** rule takes one out. Each rule can be limited to a language (`js`, `php`) and constrained on the file path, the file's imports or the key — exact, prefix or regular expression, optionally negated.

![Settings — key assistance rules](img/settings-rules.png)

**Migrating from i18n Ally.** *Import from i18n Ally…*, under the rules, reads the project's `.vscode/i18n-ally-custom-framework.yml` — or the file you pick when there is none — and shows what it would add before adding anything:

| i18n Ally | Here |
|-----------|------|
| `usageMatchRegex` that is a plain call on the key — `` [^\w\d]t\(['"`]({key})['"`] ``, `i18n\.t\(`, `\$t\(`, `__\(` | A trigger rule (`t`, `i18n.t`, `$t`, `__`), one per language |
| `languageIds` | The rule language: `js` for `javascript`, `typescript`, `javascriptreact`, `typescriptreact` and `vue`; `php` for `php`. Other languages are reported |
| `refactorTemplates` | A proposed *call template* (`$t('$1')` → `$t({key})`, the `{…}` of `{$t('$1')}` dropped), listed for you to set on a module: the import never changes a module |
| `monopoly`, `scopeRangeRegex` | Reported: no equivalent |

The import is partial by design: a rule names a function, whose calls the plugin resolves — which is what gives completion, navigation and rename — while i18n Ally matches free text. Any other regex (an alternation, a key not passed first, JSX attributes…) is listed as not imported, with the reason, as are rules that an existing one already declares. The rules are added to the list once confirmed, and saved with *Apply*.

### Running application

| Setting | Default | Description |
|---------|---------|-------------|
| Let the running application open keys | `false` | A script of your development server can ask this IDE to open the translation of a text, and list the keys the application misses. For this project, on this machine: it is not shared with your team |
| Let it change translations too | `false` | The script can also show the translations of a text in every locale and write your corrections to the project's files. Undo works in the IDE as usual. Needs the setting above |

For i18next, [the browser package](../browser/README.md) does it: Alt+click a text to correct its translations or open them here, Alt+Shift+click to find the texts a language cuts off, and the keys the page misses are listed in the I18n tool window. Install it with `npm install --save-dev @ibrahimdans/i18n-support-plus-browser`. For any other library, this is what a script needs to know.

While the setting is on, the IDE writes `~/.i18n-support-plus/<name>.json`, readable by you alone, where `<name>` is the first 32 hexadecimal characters of the SHA-256 of the project's absolute path. It holds the `port` of the IDE and a `token`, new each time the project opens. The script then sends:

```
POST http://127.0.0.1:<port>/i18n-support-plus/open
{"token": "…", "namespace": "common", "key": "menu.home", "locale": "fr", "directory": "/path/to/the/application"}
```

Only `token` and `key` are required; `directory` tells the applications of a monorepo apart. The key opens in the locale given, in the reference locale when that one lacks it. Write `127.0.0.1` rather than `localhost`: the IDE does not listen on IPv6, which `localhost` may mean. The answer is `{"result": "opened"}`, `"not found"`, `"refused"` or `"busy"` while the IDE indexes, and nothing else about the project.

The same setting lets the script report the keys the application did not find:

```
POST http://127.0.0.1:<port>/i18n-support-plus/missing
{"token": "…", "directory": "/path/to/the/application", "keys": [{"namespace": "common", "key": "menu.help", "locale": "fr", "value": "Help"}]}
```

They are listed in the *Missing in the Application* tab of the I18n tool window, each once, where **Create…** opens *Create Translation* with `value`, the default text of the call, for the reference locale. A key is not listed, or leaves the list, once a translation file holds it. Nothing is written without you, and the list is forgotten when the project closes. Only `key` is required in each entry. The list keeps the last 500 keys, and a request holds 100 000 bytes at most. The answer is `"listed"` or `"refused"`; a version of the plugin older than this request answers a 404 page.

With *Let it change translations too*, two more requests take the same fields:

- `POST …/values` answers `{"result": "values", "reference": "en", "values": [{"locale": "fr", "value": "Accueil"}]}`, the value being `null` in a locale that lacks the key.
- `POST …/write`, with the `locale` as `values` spells it, the new `value` and the `expected` one (left out when it was `null`), answers `"written"`, or `"changed"` when the file no longer holds `expected`: nothing is written then. A key the project does not have is never created. `"busy"` means that a dialog was open in the IDE or that it was indexing, and nothing was written; `…/values` answers it while the IDE indexes.

Without the setting, both answer `"not allowed"`.

Requests from a page that is not served from this computer are refused, as is any request without the token. Read the file from the development server, and never put the token in a page you publish.

### All projects

| Setting | Default | Description |
|---------|---------|-------------|
| Announce plugin updates | `true` | After an update, a notification linking to the changelog. The only setting of the page shared by every project |

### Interface language

The plugin follows the language of your IDE (**Settings | Appearance & Behavior | System Settings | Language and Region**): English, French, Simplified Chinese, Japanese, Korean, German, Spanish or Brazilian Portuguese, and English for any other. All but English and French are machine-made: [report a mistake](https://github.com/IBRAHIMDANS/i18nSupportPlus/issues).
