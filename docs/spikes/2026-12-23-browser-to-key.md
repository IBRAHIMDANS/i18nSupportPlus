# Spike: from a text in the browser to its key in the IDE (TASK-BROWSER-TO-KEY-SPIKE)

2026-12-23

## Question

In development, can Alt+click on a text of the running application open its translation in the IDE? i18next only.
Four things decide it: finding the key, talking to the IDE, not letting any web page do so, and shipping the
browser side.

## What was built

On a copy of `examples/react-multi-namespace` (i18next 27, react-i18next 17), a 25-line i18next post-processor puts
the number of the key in front of every text, in characters the browser does not draw (U+200B, U+200C, U+2060,
U+200D). Chrome then opened the login form and the dashboard, in English and in French, and a script read the marks
of every text node and of the `placeholder`, `title`, `alt` and `aria-label` attributes. The same texts were looked
up by value in the locale files, for comparison.

The browser side only. What is said of the IDE below was read in the platform's sources (252, 262, 263), not run.

## Results

90 translated texts were shown, 4 of them attributes.

| | Marks | Search by text |
| --- | --- | --- |
| Right key, alone | **90** | 67 |
| Several candidates | 0 | 10 (*Sign in* is a title and a button, *Home* a menu and a breadcrumb) |
| Nothing found | 0 | 13 |
| Wrong key | 0 | 0 |

- **Variables and plurals**: marks give the form shown (`stats.files.count_one` for `stats.files.count`), since the
  post-processor is told the key resolved.
- **`<Trans>`**: the mark sits in the first text of the element, so 8 of the 90 texts are found by reading the
  enclosing block rather than the text clicked.
- **A missing key** is named too, as the code wrote it: the case where opening the IDE helps most.
- **A key passed as a variable of another** gives both; the menu has to list them.
- **Literal text next to a translated one** (the `/` after a breadcrumb) gets its neighbour's key when the block is
  read. Harmless, but it has to be shown as a guess.
- **Layout**: none of the 152 boxes changed size, in either language.

Marks are in the strings themselves. What they break, by construction and not measured: comparing a translated text
in the code (`t('x') === 'Save'`), `maxLength`, sorting, a text copied to the clipboard, a snapshot test. Hence never
in production nor in tests.

## Talking to the IDE

- `org.jetbrains.ide.HttpRequestHandler`, registered on `com.intellij.httpRequestHandler`, is public in the three
  versions read, so the Marketplace accepts it. It is served by the IDE's built-in server.
- The port is 63342, or the next free one when several IDEs run: the page has to try a few and ask each one which
  project it holds.
- By default the handler accepts a page whose `Origin` is local and refuses any other. A `GET` carrying neither
  `Origin` nor `Referer` has to be taken as coming from anywhere. So: `POST` only, a token, and an answer that says
  nothing but *opened* or *not found*. The token is written by the IDE in a file the project does not commit, and
  read by the development server, never by a page of another site.

## Shipping

An npm package imported under `import.meta.env.DEV` fits every bundler, where a Vite plugin fits one. A file to copy
into the project would need no publication, but would never be updated.

## Decision

**Continue, with marks.** Search by text misses one text out of four on a small example, and duplicates grow with
the project: it stays a fallback for a page without marks, never the main way.

In this order, each worth having before the next one: the IDE endpoint with its token, then the browser script and
its package. The package waits for the npm publication of `i18n-check` to work, which it shares.
