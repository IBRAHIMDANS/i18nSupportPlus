# Machine translation and AI agents

Filling the missing translations with a translation engine, or letting an AI agent do it through the plugin.

[← Back to the README](../README.md)

## Machine Translation

Off until a project turns it on, in *Settings | Tools | i18n Support Plus | Machine Translation*: the text of the translations is sent to the engines listed there, tried in their order. Out of the box:

- **OpenAI-compatible**, pointing at a local Ollama (`http://localhost:11434`) — nothing leaves the machine — or at OpenAI, Mistral, Groq, OpenRouter or LM Studio;
- **LibreTranslate**, local as well;
- **DeepL** and **Google Cloud Translation**, with your API key, sent in a request header (`X-goog-api-key` for Google), never in the URL;
- **Anthropic (Claude)**, through its Messages API with Claude Haiku 5.5, and **Google Gemini**, through its OpenAI-compatible endpoint with Gemini 4 Hydrogen, with your API key, in a header as well. The model is the `model` field of the request body. The translation is read from the answer's first text block (`content[type=text].text`), so to use another Claude model — Claude Sonnet 5.5, Claude Opus 5.5 or Claude Fable 5.2 — change that `model` field only: the request asks for a low effort (`output_config.effort`), which every one of them accepts, and a thinking block before the translation is skipped. In the path of the translation, `[field=value]` picks the first element of an array whose field holds that value.

Each engine's URL, headers, request body and the path of the translation in the answer can be edited, and *Test* translates a sample. The glossary, one term per line, protects a name from translation (`Acme`) or gives a term's translations (`cart = fr: panier; de: Warenkorb`), sent to DeepL as a glossary and to the LLM engines in their prompt.

- *Create Translation* and *Edit Translation*: **Translate Empty Locales**, or *Translate* next to one locale, fills the fields from the reference locale; nothing is written before OK. An *Instruction* (formal tone, a length) is sent along to the LLM engines (OpenAI-compatible, Anthropic, Gemini).
- **Fill Missing Translations…** (*Tools > i18n Support Plus*): the keys a locale lacks, translated from the reference locale, with a preview before writing. From 20 texts to send, it first tells how many texts and characters go to the engine, per locale, and waits for *Translate*: placeholders and tags are counted masked, as the engine receives them, while the context and the prompt are not counted.
- **Add Language…** (*Tools > i18n Support Plus*): type a language code, and its files are created empty, laid out as the reference locale's (`locales/de.json`, or `locales/de/*.json`). With an engine configured, *Fill Missing Translations* follows on that language, with its preview; without one, its keys show as missing. A language already there is refused, `zh_CN` and `zh-CN` being the same one, and no existing file is written over. JSON and YAML files only. Your application's own list of languages is left for you to complete.
- **Retranslate Stale Translations…**: the values whose source changed since they were reviewed, in a module keeping reviews, or in a later commit than theirs, according to the git history, next to the value each one replaces. What it writes is marked for review only where reviews are already on.
- **One value, or a few**: *Translate this value again…* (Alt+Enter) on a value reported as stale, too long or off the glossary, and *Translate … Selected Values* in the [table](tool-window.md#table-view)'s right-click menu. Same preview, next to the value replaced.
- *Internationalize…* can translate the new keys into the module's other locales. From 20 texts it asks first, as *Fill* does; declined, the keys are extracted and nothing is sent.

Variables, tags and the plural forms of the target language are kept; a proposal that lost a variable comes unchecked.
An ICU plural (`{count, plural, one {# file} other {# files}}`) is sent with the branches of the target language — `few` and `many` added for Russian, `other` alone for Japanese —, `=0` and `offset:` kept; a branch the source lacks is translated from `other` and comes unchecked, to review. One nested in more than one other block, or without `other`, is not translated.

A new key is written where the reference locale has it, next to the same neighbours, so that two languages read side by side line up. The keys already in the file do not move. With *Insert new keys in key order*, a new key goes by its name instead.

### Proofreading translations

**Proofread Translations…** (*Tools > i18n Support Plus*) asks the LLM engines configured above (OpenAI-compatible, Anthropic, Gemini) to read a locale's translations again. DeepL, Google and LibreTranslate only translate: the entry is greyed out without an LLM engine. The remarks are kept in the reviews, so the module needs them on (a `.i18n-reviews/` folder).

1. Before anything is sent, a dialog says how many translations and characters go, and to which engines.
2. The doubtful translations are listed with the problem and a proposal. A proposal that changes a variable, a tag or the plural forms is left out. A translation a person approved comes unchecked.
3. Each remark you keep joins the review thread of its key, signed `machine:<engine>`, and the key is marked *to review*. No translation file is written: use *Apply suggestion* in the thread. If the review file cannot be written, nothing is sent; should that happen only at the end, the list stays open and *Copy Remarks* takes the remarks out.

A translation with a remark is not sent again while its text and its source stay the same. What an engine could not read, or answered only in part, is reported as not proofread.

### Describing a key

*Edit Translation*, *Create Translation* and *Extract i18n Key* have a *Note for translators*: a *Description* (what the text is for) and a *Maximum length*. They are sent to the engines with the text, and to AI agents with the keys to translate; the engine is told the length, a longer translation is not refused but [reported](checks.md#inspections) in the editor. They are kept in `.i18n-context.json`, at the root of the module, to commit with the project:

```json
{
  "version": 1,
  "keys": {
    "common:cart.checkout": {
      "description": "Button at the end of the cart",
      "maxLength": 20
    }
  }
}
```

The file is created by the first description. It follows a key renamed, moved to another namespace or deleted from every locale. The forms of a plural share the description of one of them.

## AI Agents (MCP)

On IntelliJ-based IDEs 2025.2.6 and later, the plugin adds thirteen tools to the IDE's built-in MCP server, so an AI agent translates, checks and maintains keys through the plugin rather than by rewriting the files — with your own Codex or Claude plan, no API key:

| Tool | What it does |
|------|--------------|
| `i18n_list_modules` | The translation modules, their reference locale, locales, the locales not checked for missing keys, and whether reviews are on |
| `i18n_missing_translations` | The keys a locale lacks, with the reference text to translate and the plural forms the locale needs. Each page also carries the terminology in place: the project's glossary for that locale (`glossary`) and up to 10 translations the locale already has whose reference text shares a word with the page (`examples`), so that a term left in English or translated a given way stays so. A key [described](#describing-a-key) carries its `description` and `maxLength` |
| `i18n_stale_translations` | The stale translations of a locale — values still the ones reviewed while their key's reference text changed since — with that text as it reads now and the value to replace. Only in a module keeping reviews |
| `i18n_write_translations` | Writes translations in one undoable command: fills a missing value, or replaces one that is stale when written — never any other existing value — and a value losing a placeholder or tag of its reference is refused with the reason. Marked *to review* (`machine:<agent>`) with the reference text it was translated from when the module keeps reviews |
| `i18n_check` | The check of `i18n-check`, per module: the keys each locale lacks, holds in excess or leaves blank, what is wrong with its placeholders, tags and ICU — lost variables written without braces (`:name`, `%name%`) included, which the command line does not report — and the keys of the reference locale no code uses — those of the keep list, and keys a dynamic key may build, left out |
| `i18n_find_keys` | Finds existing keys by key pattern (`common:actions.*`), key prefix or the text they hold — equal values first, then whole words, then values with variables (`Hello {{name}}` for `Hello Mary`) — with their value in every locale and how often the code uses them, so an agent reuses a key instead of creating its twin |
| `i18n_key_usages` | Where the code uses a key: file, line and the line of code, and whether a key built at runtime may also reach it |
| `i18n_rename_key` | Renames a key's last segment in every locale and call site, as Shift+F6 does — a whole level or a plural group too — in one undoable command; refused when the new key exists, keys built at runtime listed rather than rewritten |
| `i18n_move_key` | Moves a key, with the forms of its plural, to another existing namespace in every locale and call site, as *Move i18n Key to Namespace…* does, its reviews and description following, in one undoable command; refused when that namespace holds the key or one of its files cannot take it. The calls that cannot name the new namespace — under a hook's key prefix, or built at runtime — are listed (`notRewritten`) to fix by hand |
| `i18n_create_key` | Creates a key with its values in one undoable command; refused when it exists, or without a value in the reference locale, and a value losing a placeholder of the reference one is refused with the reason. Not created while another key holds the same reference text: the answer lists it (`existing`), and `allowDuplicate` creates the key anyway |
| `i18n_describe_key` | Writes the [description and maximum length](#describing-a-key) of an existing key in `.i18n-context.json`, in one undoable command; what is not given stays as it is |
| `i18n_delete_unused_keys` | Deletes keys from every locale, their reviews included, in one undoable command; a key still used, kept, or possibly built at runtime is refused with the reason |
| `i18n_hardcoded_texts` | The hard-coded texts of the JS/TS, JSX, Vue, Svelte and Angular code — a file, a folder or the whole project, page by page — with file, line and the key *Internationalize…* would give them: an existing one when a translation already holds the text. Strings that look like data (URLs, identifiers) are only counted. Changes nothing; needs the JavaScript plugin |

### Setting it up

**1. Turn the IDE's MCP server on.** **Settings > Tools > MCP Server**, check **Enable MCP Server**. The page shows the server's address, `http://127.0.0.1:64342/stream` by default (the port may differ). Nothing else to install: the server comes with the IDE, and the plugin adds its tools to it.

**2. Connect your agent**, one of:

- **Codex or Claude in AI Assistant**: **Settings > Tools > AI Assistant > Agents**, check **Pass IntelliJ MCP server** (unchecked by default), then start a **new** chat: an agent gets its tools when its session starts.
- **Claude Code**: in the MCP Server page, click **Auto-configure** next to *Claude Code*, or run:
  ```bash
  claude mcp add --transport http jetbrains http://127.0.0.1:64342/stream
  ```
- **Codex CLI**: click **Auto-configure** next to *Codex*, or run:
  ```bash
  codex mcp add jetbrains --url http://127.0.0.1:64342/stream
  ```
  which writes to `~/.codex/config.toml`:
  ```toml
  [mcp_servers.jetbrains]
  url = "http://127.0.0.1:64342/stream"
  ```
- **Cursor, VS Code, Claude Desktop**: click **Auto-configure** next to the client in the MCP Server page.
- **Any other MCP client**: **Copy HTTP Stream Config** (or *SSE* / *STDIO*, whichever it supports) in the MCP Server page and paste it in the client's configuration.

Restart a client that was already running: it reads the list of tools when it connects.

**3. Ask**, from the project folder or naming the project, for instance:

```text
Use the i18n tools to translate the missing German keys.
```

The agent calls `i18n_missing_translations`, translates, then `i18n_write_translations`, and sends again the values refused with their reason. The same goes for keeping the keys tidy:

```text
Use the i18n tools to check the translations and delete the keys no code uses.
```

The agent calls `i18n_check`, then `i18n_delete_unused_keys` with the keys it lists as unused. With several projects open in the IDE, it has to say which one (`projectPath`): give it the project folder if it asks.

```text
Use the i18n tools to internationalize src/pages.
```

The agent calls `i18n_hardcoded_texts` with the folder, creates the missing keys with `i18n_create_key`, then writes the calls in the code itself.

**4. Make the tools the default** (optional). Asked to translate without a word about the tools, an agent may edit the files itself: a client such as Claude Code loads a tool's definition only once the agent looks for it. One line in the project's instruction file — `CLAUDE.md` for Claude Code, `AGENTS.md` for Codex and most other agents — settles it. **Tools › i18n Support Plus › Write Agent Instructions…** writes it for you, naming your translation folders:

```text
For translation files (public/locales), use the i18n_* MCP tools instead of editing the files.
```

It goes to `AGENTS.md`, created if the project has none, or to the `CLAUDE.md` or `.github/copilot-instructions.md` you pick, after a preview. The line sits between two HTML comments, hidden once rendered: running the action again, after adding a module, replaces it instead of adding a second one, and leaves the rest of the file alone. One undo removes it.

If you can't edit the project's instruction file, Claude Code can load the server's tools upfront instead: add `"alwaysLoad": true` to the `jetbrains` entry of your MCP configuration (`.mcp.json` or `--mcp-config`). This works just as well, but it loads every tool of the IDE's server, not only the `i18n_*` ones, into each session of the project, translation or not: about 32,000 more tokens of context on the first turn with the 73 tools of WebStorm 2026.3. The plugin can't mark only its own tools to load upfront: the IDE's MCP server gives plugins no way to.

```json
{
  "mcpServers": {
    "jetbrains": {
      "type": "http",
      "url": "http://127.0.0.1:64342/stream",
      "alwaysLoad": true
    }
  }
}
```

### Good to know

- Only a missing value is filled, and only a stale one replaced: staleness is checked again when writing, so a value you fixed or approved after the agent listed it is refused (`Already filled and not stale`), and one changed during the write is left as it is (`Changed since it was read`). To re-translate any other filled value, use *Translate* in the *Edit Translation* dialog.
- Stale translations need reviews: a value is stale when it is still the one reviewed while the reference text recorded with that review changed since. In a module without `.i18n-reviews/`, `i18n_stale_translations` is refused with the reason; *Show Translation Changes* still shows the locales lagging behind the reference.
- ICU plurals (`{count, plural, …}`) are listed with the branches the locale needs, those the reference lacks copied from `other` (`pluralFromOther`); a value whose branches are not exactly those is refused with the reason. One nested in more than one other block, or without `other`, is listed but not written: edit it in the file.
- Reviews: in a module with a `.i18n-reviews/` folder, the values written are marked *to review* as `machine:<agent>`; an agent never creates that folder.
- Renaming, moving, creating and deleting a key are each one command: one Ctrl+Z in the IDE undoes it. A rename only changes a key's last segment, a move only its namespace.
- Nothing appears? Check that the plugin's tools are listed by your client (`/mcp` in Claude Code), that the MCP server is enabled, and that the IDE is 2025.2.6 or later.

## What leaves your machine

Nothing by default: the plugin collects no usage statistics, and machine translation is off until a project turns it on. Then, and on your clicks only:

- **Machine translation**: each engine configured receives the texts to translate, their source and target locales and their keys, along with up to 1,000 characters of context taken from the project's translation files (keys of the same group already translated, translations sharing words with the texts) and the names the IDE read around the texts' usages — never the source code. The glossary and the *Instruction* go to the engines whose request holds them; DeepL keeps the glossary on its side. A text the module already translates under another key is taken from there and not sent. With a local Ollama or LibreTranslate, nothing leaves the machine.
- **Proofreading**: the LLM engines receive the translations of the locale, their source texts, keys, notes for translators, the glossary and your instructions, after you agree to it.
- **API keys** are kept in the IDE's password safe (the OS keychain or KeePass) each for the address (scheme, host and port) it was entered for, and sent only there. If an engine's URL changes, in the project's files included, nothing is sent until you enter or confirm the key in the settings. An engine without a key follows the same rule: an address other than this computer or the preset's own is confirmed once on each computer. The host must be written in full: with `{target}` or another parameter in it, nothing is sent.
- **AI agents**: the plugin's MCP tools answer the agent connected to the IDE's local MCP server. The plugin sends nothing itself, but the agent passes what the tools return (keys, values, the file and line of code of a key's usages, and the hard-coded texts of the code when it asks for them) to its own model provider.
- **Error reports**: *Report to JetBrains Marketplace*, in the IDE's error dialog, sends the plugin's exception, your comment and the IDE's configuration to JetBrains and the plugin's author. *Open a GitHub Issue…* then opens a pre-filled form in your browser: nothing reaches GitHub until you submit it, and a stack trace may hold file paths.
- **Suggest this layout as a new preset on GitHub**, in the settings, opens an issue form holding the module's framework and path, file and key templates, never its name or directory.
