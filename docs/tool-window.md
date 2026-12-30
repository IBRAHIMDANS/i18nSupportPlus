# Tool window and bulk actions

The tool window that shows every key of every locale, and the actions that work on many keys at once.

[← Back to the README](../README.md)

## Bulk Actions

The actions that work on many keys at once, from **Tools > i18n Support Plus** or the tool window's toolbar. The actions on the key under the caret — edit, extract, move, sort — are in [In the editor](editor.md#actions-on-keys).

| Action | Where | What it does |
|--------|-------|--------------|
| Sync Keys… | **Tools > i18n Support Plus**, tool window toolbar | Add to every locale the keys it lacks, with an empty value, after a preview showing each key, its reference value and the file it goes to; uncheck the ones to leave out |
| Count Key Usages | tool window toolbar | Count the code usages of every key and fill the table's *Usage* column |
| Clean Up Keys with No Reference… | **Tools > i18n Support Plus** | Find the keys no code refers to, in the background; a notification then opens the preview, where the selected ones are deleted from every locale. A key used outside the code (API, config, database) cannot be detected: keep it in *Keys used outside the code* |
| Clean Up Reviews of Removed Values… | **Tools > i18n Support Plus** | Delete, after a preview where each can be unchecked, the reviews whose key no longer has a value in its locale |
| Export Translations to CSV… | **Tools > i18n Support Plus** | CSV, one row per key and one column per locale (or the missing keys only), a value a spreadsheet would run as a formula kept a text, or XLIFF 1.2 for a CAT tool, one file per target locale |
| Import Translations from CSV… | **Tools > i18n Support Plus** | Write values back from a CSV file (UTF-8, separated by commas, semicolons or tabs) or an XLIFF 1.2 or 2.0 file, after a preview of what changes where any value can be unchecked |
| Check Translation Bundle… | **Tools > i18n Support Plus**, toolbar | Check a folder or a zip exported by Crowdin, Lokalise or another platform before importing it: missing keys, variables and tags that differ from the source, incomplete plurals, damaged text (`RÃ©glages`), values left untranslated. It takes the platform as the translators' word, and lists what they changed there: new keys, keys renamed (a project key the export lacks whose reference text a new key holds), source texts edited. A key in a file named freely (`web.json`) is matched to the only namespace holding it. The report opens as a tab of the I18n tool window, named after the export, closed with its cross; *Open in Window* moves it into a window of its own, *Dock in I18n Tool Window* brings it back, and the next reports open where the last one went (*Open export reports in a window* in the settings). A single word that is the same as the source, such as `Email`, is listed apart, to review. A tab per kind of problem gives its count, and the selected problem is shown in full below the table, the variables that differ in red. Filter by locale, open a key with a double click, copy the rows shown as Markdown or save them as CSV for the translators. Checking writes nothing in the project; *Import … Valid Values…* then opens a preview where each group, and each line, is ticked or not: translations, edited source texts, renamed keys (renamed in the translation files and in the code, as Shift+F6 does), new keys with their reference text, and new languages, whose files are created as the reference locale's. A value the project changed after the export, read from git, starts unticked. A project key the export lacks is never deleted. JSON and YAML files |
| Add Language… | **Tools > i18n Support Plus** | Create the files of a new language next to the reference locale's, then translate them if an engine is configured. See [machine translation](translation.md#machine-translation) |
| Replace in Translation Values… | **Tools > i18n Support Plus** | Replace a text in the values of one locale or of all of them, after a preview of each value before and after where any can be unchecked; one undo restores them. Keys, variables (`{{name}}`), tags and ICU syntax are never changed |
| Generate i18next Types | **Tools > i18n Support Plus**, i18next modules only | Write `src/@types/i18next.d.ts` from the reference locale's keys, so that `tsc` rejects an unknown key, in CI too. Meant to be committed, regenerated on demand only |
| Generate Pseudo-Locale… | **Tools > i18n Support Plus** | Write `en-XA`, an accented copy of the reference locale 30% longer, next to it: switched to it, the running application shows the text never extracted and the text that overflows. Or `ar-XB`, its words running from right to left: with `dir="rtl"` set by your application, it shows a layout that does not follow Arabic or Hebrew. Neither is taken for a locale: they stay out of the table and the statistics |
| Show Translation Changes | **Tools > i18n Support Plus**, Commit tool window | The keys the working copy adds, removes or changes, per locale, and the locales lagging behind the reference. *Copy as Markdown* gives a summary per locale and the old and new values, ready to paste in a pull request |
| Check translations of changed keys | Commit options (the gear of the Commit tool window, or the commit dialog), off by default | Before the commit, when it changes a key of the reference locale that a locale does not follow in the same commit: says how many keys and which locales, with *Review* (the commit's translation changes) and *Commit Anyway*. Nothing is translated from there |
| Check for translation keys left unused | Commit options, off by default | Before the commit, when the code it removes was the last to use a key: names the keys, with *Review* (the preview of *Clean Up Keys with No Reference*, on these keys alone) and *Commit Anyway*. A key already unused before is not reported |
| Compare Translations with Branch… | **Tools > i18n Support Plus**, Commit tool window | The same against a branch (`origin/main` by default), committed changes included, from the commit your branch left it at: the translations of a pull request. Needs the Git plugin |
| Finish This Branch's Translations… | **Tools > i18n Support Plus** | Machine-translates the keys your branch adds or changes that the other locales did not follow, in one preview (one per module). Compares with `origin/main`, or the main branch your repository has. Needs the Git plugin and [machine translation](translation.md#machine-translation) |

## Tool Window

The **I18n** tool window (bottom panel) provides a centralized view of all translations in the project.

The toolbar picks the view — **Tree**, **Table** or **Stats** — and holds the actions — add a translation, add a namespace, refresh, Sync Keys, Count Key Usages, a **Translate** menu (fill missing translations, proofread, add a language, import, export), settings —, a **search field** filtering the tree and the table by key or value (with a result count), and, when several modules are configured, a **module selector**. In a wide window, the table's *Namespace* and *Status* filters sit next to the search field. A project in which nothing can be read shows where the plugin looked and links to the setup wizard and the settings. The window reloads itself when a translation file changes.

**Add translation** opens the same dialog as the quick fix: pick the namespace, then the group and the name of the key, which is checked as you type. One field per locale grows with its text (*Enter* creates the key, *Shift+Enter* breaks the line), under the path of the files they are written to. **Copy the en text to the empty languages** fills the blanks from the reference locale, *Note for translators* holds a description and a maximum length, and the `+` next to the namespace creates a new one on the spot.

![Create Translation](img/toolwindow-create-translation.png)
![Add Namespace](img/toolwindow-create-namespace.png)

### Tree View

Keys grouped by **namespace**, then by segment. Every key shows its text in the reference locale, then only what is wrong with it — `missing in fr`, `empty in de` — in words as well as with an icon and a colour, so it survives a colour-blind reader or a custom theme. A group says how many of its keys are fully translated (`7 of 9 keys complete`), or how many it has when all are. A plural group (`item_one`, `item_other`) counts as one key, as in **Stats**.

- **Enter** or double-click edits the key — the dialog can also delete it from every locale —, **F4** opens the translation file at the key, typing jumps to a key
- The key you select stays selected when you switch to the Table, and the other way round
- The search field opens the groups that hold a result; once cleared, the groups are as before, and the key you selected stays in sight
- Right-click: edit, open file, copy key, *Copy with Translations* (pastes into a spreadsheet), *Duplicate Key…* (its text in every language under a new name), *Show Usages*, rename, move or delete the key; a group can be renamed
- A permanent legend sits at the bottom, with the locale the texts are shown in
- The keys of the default namespace sit in a group named after it — `common (default)` — when the configuration names a single one

![Tool Window Tree — namespaces](img/toolwindow-tree-namespaces.png)
![Tool Window Tree](img/toolwindow-tree.png)

### Table View

Flat table: a **Namespace** column while the rows span several namespaces, the **Key**, one column per locale, the reference first, and **Usage**. Every cell says what it is — a *Missing* or *Empty* word with an icon, the value otherwise — before being tinted.

- Locale cells are **editable in place**; the value is written straight to the file, and the entry created when the locale lacks it. A line break shows as `↵`: delete the mark to join the lines
- Namespace filter in the dropdown; right-click the header to hide locale columns
- Status filter: keys missing or empty in a shown locale, with no reference found, or holding a value another key of the same namespace holds too. *Same as reference in a shown locale* finds the texts nobody translated: the value is still the reference locale's
- **Open file** keeps the keys the code file open in the editor uses, and follows the editor: with *Missing in a shown locale*, what is left to translate for the component you work on. Keys the file may build at runtime (`` t(`status.${kind}`) ``) are kept too
- **Count Key Usages** (toolbar) fills the Usage column, whose header says *(not counted)* until then; keys reached only through a dynamic key (`` t(`status.${kind}`) ``) are told from unused ones. In a JSON translation file, the editor also shows the count above each key, up to 1,000 keys per file; beyond that, use this column
- Keys used outside the code (received from an API, stored elsewhere) can be listed in the settings, *Keys used outside the code* (`errors.*`, `*.label`, `common:status.ok`): they show as *Kept* and are never offered for deletion
- Right-click: edit, open file, copy the key as the code writes it, rename it or move it to another namespace (every locale and call follows), delete it — a key still used is deleted only once you have seen where
- Right-click, with an engine configured: *Translate … Selected Values* translates the selected cells alone, after a preview; with the key column selected, the values these keys lack

![Tool Window Table](img/toolwindow-table.png)
![Tool Window namespace filter](img/toolwindow-table-namespace-filter.png)
![Tool Window keys with no reference](img/toolwindow-table-orphans.png)

### Missing in the Application

While [your running application](configuration.md#running-application) reports keys it did not find, this tab lists them with their namespace, the locale displayed and the default text of the call. **Create…**, *Enter* or a double-click opens *Create Translation* with that text filled in. A key leaves the list once it exists, and the tab closes with the last one.

### Reviews

A module with a `.i18n-reviews/` folder keeps a review per key and locale, versioned with the code so the whole team shares it. The table then shows each cell's review (an icon and a tooltip), the status filter adds *To review*, *Stale* and *Changes requested*, and right-clicking locale cells approves them, requests changes, marks them for review or opens their thread. In a JSON or YAML translation file, the gutter shows the same icon next to each reviewed value; click it to approve the value, request changes or open its thread. A change request can carry a suggested value, applied in one click with *Apply suggestion*, and each entry of a thread can be replied to and resolved. The reviewer name is set in *Settings | Tools | i18n Support Plus | Reviews*.

- **Stale**: the value is still the one decided on, but the key's text in the module's reference locale changed since. An approval made on "Save" no longer holds once the source says "Save and close". The cell counts as *to review*, and its tooltip shows the source as it reads now: approve the value if it still fits, or translate it again (*Retranslate Stale Translations…*). The reference locale itself is never stale
- A review decided before 1.13.0 records no source: it reads as before until its next decision
- Have the whole team on 1.13.0 or later: an older version rewriting a locale's review file drops the sources recorded in it. That never turns into a false approval, but the locale stops telling stale translations until their next decision

### Keys Synchronizer

Propagates missing keys across all locales in one click. When a key exists in `en.json` but not `fr.json`, the synchronizer creates the missing entry. A **batch placeholder dialog** lets you fill in values for all missing keys at once.

![Sync Missing Keys](img/sync-missing-keys.png)

### Stats

A sentence says what is left (`fr is 94% translated — 3 of 50 keys left to translate`), next to **Fill Missing Translations…**. Below, one row per **namespace** under a row for all of them, one column per **locale**, the reference first — a bar and a percentage, green when complete and orange otherwise — and **To do**, what the namespace still lacks.

Clicking a locale or *To do*, or **Enter** on a row, lists the untranslated keys — **missing** and **empty** told apart, each next to what it says in the reference locale. **Enter** or a click opens the translation dialog on the key; **F4** opens the reference file. *Copy as Markdown* puts the table in the clipboard, for a pull request or a message.

![Stats](img/toolwindow-stats.png)
![Stats popup](img/toolwindow-stats-popup.png)

### Multi-Module Support

A monorepo is described as **modules** on *Settings | Tools | i18n Support Plus | Modules* — root directory, path template, key template, framework preset, see [Modules](configuration.md#modules). [examples/monorepo-react](../examples/monorepo-react/README.md) is a four-application monorepo to try it on.

- With two or more modules, the toolbar's module selector switches the three views from one module to the next.
- A code file inside a module's root directory resolves its keys against that module's translation files only. The root directory is the application's folder (`apps/shop`), not its translations folder: a module rooted at `apps/shop/public/locales` owns no code file, and the application's keys are then resolved against every module's files.
- Once modules describe the project, the files of a project attached in the same window (another content root) are not read as its translations, and *Edit Translations* opened from a code file shows its module's files and locales only. Translations the project keeps outside every module, a shared package, are still read.
- Untick a module's **Active** box to put it aside: its translation files are no longer read, the code under its root directory is neither checked nor completed, and the module selector shows it greyed — what *Excluded directories* did by hand for the applications you are not working on.
- To switch application in one click, choose a greyed module in the selector, or right-click it: **Focus on This Module** keeps it active and puts the others aside, **Activate All Modules** brings them back. Both are in *Tools › i18n Support Plus* too, and a notification offers *Undo*.
