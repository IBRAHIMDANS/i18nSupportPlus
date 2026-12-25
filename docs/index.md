# I18n Support Plus

**Your app's translations, handled from the code that uses them**, in WebStorm, IntelliJ IDEA Ultimate and PhpStorm 2025.2 and later.

To the IDE, `t('checkout.pay_now')` is a plain string: nothing tells you what it says, whether French still lacks it, or where it is defined. With the plugin, it becomes a code symbol, like a function name.

[Install from the JetBrains Marketplace](https://plugins.jetbrains.com/plugin/30971-i18n-support-plus){ .md-button .md-button--primary } [Getting started](getting-started.md){ .md-button }

![Extracting a JSX text into a key, its value written in every locale](img/marketplace/extract-i18n-key.gif)

## What it does

- **Read**: hover a key to see its text and the languages that lack it. A gutter icon shows its status, and [completion](editor.md#code-completion) offers the keys that exist.
- **Navigate**: Ctrl+click opens the right line of the translation file, and Shift+F6 [renames the key](editor.md#rename-refactoring) in every language and every call.
- **Extract**: select a hard-coded text, press Alt+Enter, and it becomes [a key written in every language](editor.md#key-extraction). One Ctrl+Z undoes it all.
- **Keep in sync**: the [tool window](tool-window.md#tool-window) lists what is missing, empty or unused, and [machine translation](translation.md) or an AI agent fills the gaps, after a preview.

The [same checks](checks.md) run in a terminal, a pre-commit hook or your CI.

### Every key, and what is wrong with it

[![The tree of the tool window: each key with its text, and the language it is missing in](img/toolwindow-tree.png)](img/toolwindow-tree.png){ title="Open at full size" }

### What is left to translate

[![The stats of the tool window: the share translated per language and namespace, and what is left to do](img/toolwindow-stats.png)](img/toolwindow-stats.png){ title="Open at full size" }

## Works with

- **JavaScript and TypeScript**: i18next / react-i18next, vue-i18n (Nuxt), next-intl, Lingui, react-intl, ngx-translate, Transloco, Angular i18n, svelte-i18n, i18n-js, Paraglide JS, typesafe-i18n, Meteor universe:i18n
- **PHP**: Laravel / Blade, Symfony / Twig
- **Translation files**: JSON, JSON5, YAML, PO/POT, XLIFF, Laravel PHP arrays, Flutter ARB, Java `.properties`, TS/JS catalogues

[Every framework, language and format](frameworks.md), with what is supported for each. For your own `translate('key')` wrapper, add a [rule](configuration.md#key-assistance-rules).

## New in 1.25

- **[A clearer tool window](tool-window.md#tool-window)**: the text of each key in the tree, the reference language first in the table, and more on a right-click
- **[Finish This Branch's Translations…](tool-window.md)**: translate only the keys your branch adds or changes, before the pull request
- **[Proofread Translations…](translation.md#proofreading-translations)**: your LLM engine points out doubtful translations, each with a reason and a proposal
- **[`npx i18n-support-plus`](checks.md#command-line-check)**: check your translations without Java
- **[A comment on each pull request](checks.md#a-comment-on-the-pull-request)**: the translations it leaves behind
- **[From your running application to the IDE](configuration.md#running-application)**: Alt+click a text to open its translation (i18next)
- **[Six more interface languages](configuration.md#interface-language)**

Everything else is in the [changelog](../CHANGELOG.md).

## The guides

- [Getting started](getting-started.md): from the installation to your first keys, in ten minutes
- [Frameworks, languages and file formats](frameworks.md): what is read and written for each
- [In the editor](editor.md): key status, navigation, completion, extraction, hints, folding, renaming, quick fixes
- [Tool window and bulk actions](tool-window.md): tree and table, reviews, stats, keys synchronizer, export and import
- [Machine translation and AI agents](translation.md): engines, glossary, tone, MCP tools
- [Checks: inspections, CI and the command line](checks.md): inspections, Qodana, `i18n-check`, GitHub Action, Docker
- [Setup and configuration](configuration.md): setup wizard, modules, every setting, `i18n-check.json`
- [Coming from i18n Ally, Easy I18n or I18n Support?](COMPARISON.md): feature-by-feature comparison and migration

Found a bug or a missing framework? [Open an issue](https://github.com/IBRAHIMDANS/i18nSupportPlus/issues/new/choose). A security problem? Read the [security policy](https://github.com/IBRAHIMDANS/i18nSupportPlus/security/policy).
