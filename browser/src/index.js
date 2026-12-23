import { keysAt } from './find.js'
import { Marks, withoutMarks } from './marks.js'
import { choose, say } from './panel.js'

const PROCESSOR = 'i18nSupportPlusMarks'
const ENDPOINT = '/__i18n-support-plus/open'

const ANSWERS = {
  'not found': entry => `${entry.namespace}:${entry.key} is in no translation file the IDE knows.`,
  refused: () => 'The IDE refused: reload the project in the IDE, then try again.',
  'no ide': () => 'No IDE answers for this project. Open it, and turn on Settings | Tools | i18n Support Plus | Let the running application open keys.',
  'no server': () => 'The development server does not relay to the IDE: add the i18nSupportPlus() plugin to the Vite configuration.',
}

async function open(entry, locale) {
  try {
    const response = await fetch(ENDPOINT, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ namespace: entry.namespace, key: entry.key, locale }),
    })
    const { result } = await response.json()
    return result
  } catch {
    // Not JSON, or no answer: a server without the plugin sends its own page or a 404.
    return 'no server'
  }
}

/** Alt+click opens the key of the text under the pointer; a plain click does what it always did. */
function listen(i18n, marks) {
  const openEntry = async (entry, x, y) => {
    const answer = ANSWERS[await open(entry, i18n.resolvedLanguage ?? i18n.language)]
    if (answer) say(x, y, answer(entry))
  }
  // The application must see nothing of an Alt+click: a menu opens on the press, not on the click.
  for (const type of ['pointerdown', 'mousedown', 'pointerup', 'mouseup']) {
    document.addEventListener(type, event => {
      if (event.altKey && event.target instanceof Element && keysAt(event.target, marks).keys.length) event.stopImmediatePropagation()
    }, true)
  }
  document.addEventListener('click', event => {
    if (!event.altKey || !(event.target instanceof Element)) return
    const { keys, guess } = keysAt(event.target, marks)
    if (!keys.length) return
    event.preventDefault()
    event.stopImmediatePropagation()
    if (keys.length === 1 && !guess) openEntry(keys[0], event.clientX, event.clientY)
    else choose(event.clientX, event.clientY, keys, guess, entry => openEntry(entry, event.clientX, event.clientY))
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
  return {
    type: '3rdParty',
    init(i18n) {
      if (typeof document === 'undefined') return
      i18n.use({
        type: 'postProcessor',
        name: PROCESSOR,
        process(value, keys, options, translator) {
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
