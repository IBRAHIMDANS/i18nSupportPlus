import { keysAt } from './find.js'
import { checkLayout, localesOf } from './layout.js'
import { Marks, withoutMarks } from './marks.js'
import { MissingKeys, missingKeyOf } from './missing.js'
import { choose, edit, report, say } from './panel.js'

const PROCESSOR = 'i18nSupportPlusMarks'
const ENDPOINT = '/__i18n-support-plus/'

const ANSWERS = {
  'not found': entry => `${entry.namespace}:${entry.key} is in no translation file the IDE knows.`,
  refused: () => 'The IDE refused: reload the project in the IDE, then try again.',
  'no ide': () => 'No IDE answers for this project. Open it, and turn on Settings | Tools | i18n Support Plus | Let the running application open keys.',
  'no answer': () => 'The IDE did not answer in time. A text being saved may still have been written: click it again to see it.',
  busy: () => 'A dialog is open in the IDE, or it is still indexing: nothing was written. Try again.',
  changed: () => 'This text changed in the project since: nothing was written. Click it again to see it.',
  'no server': () => 'The development server does not relay to the IDE: add the i18nSupportPlus() plugin to the Vite configuration.',
}

/** What the IDE answers to `action`, always with a `result`. */
async function post(action, body) {
  try {
    const response = await fetch(ENDPOINT + action, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
    return await response.json()
  } catch {
    // Not JSON, or no answer: a server without the plugin sends its own page or a 404.
    return { result: 'no server' }
  }
}

const ask = (action, entry, locale, more) => post(action, { namespace: entry.namespace, key: entry.key, locale, ...more })

const problemOf = ({ result }, entry) => ANSWERS[result]?.(entry)

/**
 * Alt+click shows the translations of the text under the pointer, to correct them, or opens them in the
 * IDE where it allows no more; Alt+Shift+click checks the page in every language. A plain click does what
 * it always did.
 */
function listen(i18n, marks) {
  const open = async (entry, locale, x, y) => {
    const problem = problemOf(await ask('open', entry, locale), entry)
    if (problem) say(x, y, problem)
  }

  const save = async (entry, { locale, value, expected }) => {
    const problem = problemOf(await ask('write', entry, locale, { value, expected: expected ?? undefined }), entry)
    if (problem) return problem
    // Shown at once, whether or not the server reloads its translations.
    i18n.addResource(locale, entry.namespace, entry.key, value)
    i18n.emit('languageChanged', i18n.language)
    return null
  }

  const show = async (entry, locale, x, y) => {
    const answer = await ask('values', entry, locale)
    if (answer.result === 'not allowed') return open(entry, locale, x, y)
    const problem = problemOf(answer, entry)
    if (problem) return say(x, y, problem)
    edit(x, y, entry, answer.values, locale, change => save(entry, change), () => open(entry, locale, x, y))
  }

  const displayed = () => i18n.resolvedLanguage ?? i18n.language

  let checking = false
  const check = async (x, y) => {
    if (checking) return
    checking = true
    try {
      const locales = localesOf(i18n)
      const findings = await checkLayout(i18n, marks, locales)
      report(x, y, findings, locales, ({ entry, locale }) => show(entry, locale, x, y))
    } finally {
      checking = false
    }
  }

  // The application must see nothing of an Alt+click: a menu opens on the press, not on the click.
  for (const type of ['pointerdown', 'mousedown', 'pointerup', 'mouseup']) {
    document.addEventListener(type, event => {
      if (event.altKey && event.target instanceof Element && (event.shiftKey || keysAt(event.target, marks).keys.length)) event.stopImmediatePropagation()
    }, true)
  }
  document.addEventListener('click', event => {
    if (!event.altKey || !(event.target instanceof Element)) return
    const { clientX: x, clientY: y } = event
    const { keys, guess } = keysAt(event.target, marks)
    if (!keys.length && !event.shiftKey) return
    event.preventDefault()
    event.stopImmediatePropagation()
    if (event.shiftKey) check(x, y)
    else if (keys.length === 1 && !guess) show(keys[0], displayed(), x, y)
    else choose(x, y, keys, guess, entry => show(entry, displayed(), x, y))
  }, true)
  // What is copied from the page is pasted without the marks.
  document.addEventListener('copy', event => {
    const text = String(document.getSelection() ?? '')
    if (event.defaultPrevented || withoutMarks(text) === text) return
    event.clipboardData?.setData('text/plain', withoutMarks(text))
    event.preventDefault()
  })
}

/**
 * The i18next module: `if (import.meta.env.DEV) i18n.use(openKeysInIde())`, before `init`.
 * Never in production nor in tests: it changes the strings `t` returns.
 */
export function openKeysInIde() {
  const marks = new Marks()
  // Nobody asked for it on the page: whatever the answer is, nothing is said there.
  const missing = new MissingKeys(async keys => (await post('missing', { keys })).result === 'listed')
  return {
    type: '3rdParty',
    init(i18n) {
      if (typeof document === 'undefined') return
      i18n.use({
        type: 'postProcessor',
        name: PROCESSOR,
        process(value, keys, options, translator) {
          try {
            const key = missingKeyOf(i18n, keys, options, translator)
            if (key) missing.add(key)
          } catch {
            // It reads i18next's insides: a version made otherwise must still show its texts.
          }
          if (typeof value !== 'string' || value === '') return value
          const { exactUsedKey, usedKey, usedNS, usedLng } = options?.i18nResolved ?? {}
          const key = exactUsedKey ?? usedKey ?? [keys].flat().at(-1)
          const namespace = usedNS ?? [options?.ns ?? translator?.options?.defaultNS].flat()[0]
          return marks.mark(value, { namespace, key: String(key), locale: usedLng })
        },
      })
      const { postProcess } = i18n.options
      i18n.options.postProcess = [...(postProcess ? [postProcess].flat() : []), PROCESSOR]
      i18n.options.postProcessPassResolved = true
      listen(i18n, marks)
    },
  }
}
