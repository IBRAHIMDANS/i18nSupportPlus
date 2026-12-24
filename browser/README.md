# Correct translations from your running application

In development, on your own application:

- **Alt+click a text** (Option on a Mac) to see its translations in every language, correct them and save: the files of
  your project are changed, and the page at once. Or open them in your JetBrains IDE.
- **Alt+Shift+click anywhere** to show the page in each language in turn and list the texts cut off, sticking out of
  their box, not translated, or shown as a raw key. Each one opens its translations.
- **Keys your pages miss are listed in the IDE**, in the *Missing in the Application* tab of the I18n tool window, where
  you create them with the default text of the call already filled in.

It works with **i18next** (react-i18next included) and the
[I18n Support Plus](https://plugins.jetbrains.com/plugin/com.ibrahimdans.i18n) plugin.

## Set it up

It needs version 1.25.0 or later of the plugin.

1. In the IDE, turn on **Settings | Tools | i18n Support Plus | Let the running application open keys**, and
   **Let it change translations too** to correct them from the page. With the first alone, Alt+click opens the
   translation in the IDE, and missing keys are listed there.
2. `npm install --save-dev @ibrahimdans/i18n-support-plus-browser`
3. In `vite.config.ts`:

   ```ts
   import i18nSupportPlus from '@ibrahimdans/i18n-support-plus-browser/vite'

   export default defineConfig({ plugins: [i18nSupportPlus()] })
   ```

4. Where i18next starts, before `init`:

   ```ts
   import { openKeysInIde } from '@ibrahimdans/i18n-support-plus-browser'

   if (import.meta.env.DEV) i18n.use(openKeysInIde())
   ```

Without Vite, give `i18nSupportPlusMiddleware({ directory })`, from `@ibrahimdans/i18n-support-plus-browser/server`, to
your development server: Express, webpack-dev-server and any other taking `(request, response, next)`.

## Good to know

- When the text clicked carries no key itself — a word inside `<Trans>`, an icon in a button — a menu offers the keys
  found right around it. The same menu opens when a key is a variable of another.
- Each text starts with a few characters the browser does not draw, which hold the number of its key. They change what
  `t` returns: a comparison such as `t('x') === 'Save'` fails, and `maxLength` counts them. This is why the module
  belongs under `import.meta.env.DEV`, never in production nor in tests. They are removed from what you copy.
- A correction is one command in the IDE: undo it there. A text changed in the project since the page read it is not
  overwritten.
- Missing keys are read from what i18next resolves: `saveMissing`, `missingKeyHandler` and your backend are left alone.
  Each key is sent once per page load, 500 at most. When the IDE does not take them (closed, its setting off, an older
  plugin), nothing is said on the page and nothing more is sent: reload the page to try again.
- The layout check compares with the fallback language: a text already cut there is taken as cut on purpose. It checks
  the page as displayed, at its present width, not the menus and dialogs that are closed.
- Nothing leaves your computer. Your development server reads the IDE's token from your home folder and never sends it
  to the page. It only answers its own page, opened on this computer.
