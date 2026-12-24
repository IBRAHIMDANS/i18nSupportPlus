const STYLE = `
  :host { all: initial }
  .panel { position: fixed; z-index: 2147483647; box-sizing: border-box; width: max-content; max-width: min(420px, 100vw - 16px); max-height: calc(100vh - 16px); overflow: auto; padding: 8px; border-radius: 8px; font: 13px/1.4 system-ui, sans-serif;
    color: #1f2328; background: #fff; border: 1px solid #c9ced6; box-shadow: 0 6px 24px rgb(0 0 0 / .2) }
  p { margin: 4px 8px }
  button { display: block; width: 100%; padding: 6px 8px; border: 0; border-radius: 4px; font: inherit; text-align: left;
    color: inherit; background: none; cursor: pointer; overflow-wrap: anywhere }
  button:hover, button:focus-visible { background: #e8eefc; outline: none }
  label { display: block; margin: 8px 8px 2px; font-weight: 600 }
  textarea { display: block; box-sizing: border-box; width: calc(100% - 16px); min-width: 300px; margin: 0 8px; padding: 6px; border: 1px solid #c9ced6;
    border-radius: 4px; font: inherit; color: inherit; background: none; resize: vertical }
  .actions { display: flex; gap: 8px; margin: 8px }
  .actions button { width: auto; border: 1px solid #c9ced6 }
  @media (prefers-color-scheme: dark) {
    .panel { color: #dfe1e5; background: #2b2d30; border-color: #4e5157 }
    button:hover, button:focus-visible { background: #2e436e }
    textarea, .actions button { border-color: #4e5157 }
  }`

let close = () => {}

/** A small panel at `x`, `y`, apart from the page's own styles. One at a time; Escape or a click elsewhere closes it. */
function show(x, y, children) {
  close()
  const host = document.createElement('div')
  const root = host.attachShadow({ mode: 'open' })
  const style = document.createElement('style')
  style.textContent = STYLE
  const panel = document.createElement('div')
  panel.className = 'panel'
  panel.append(...children)
  root.append(style, panel)
  document.body.append(host)
  const { width, height } = panel.getBoundingClientRect()
  panel.style.left = `${Math.max(8, Math.min(x, innerWidth - width - 8))}px`
  panel.style.top = `${Math.max(8, Math.min(y, innerHeight - height - 8))}px`

  const focused = document.activeElement
  const onKey = event => {
    if (event.key !== 'Escape') return
    event.stopPropagation()
    close()
  }
  const onPointer = event => { if (!event.composedPath().includes(host)) close() }
  document.addEventListener('keydown', onKey, true)
  document.addEventListener('pointerdown', onPointer, true)
  close = () => {
    close = () => {}
    document.removeEventListener('keydown', onKey, true)
    document.removeEventListener('pointerdown', onPointer, true)
    host.remove()
    focused?.focus?.()
  }
  return panel
}

function line(text) {
  const element = document.createElement('p')
  element.textContent = text
  return element
}

export const say = (x, y, text) => {
  show(x, y, [line(text)]).setAttribute('role', 'status')
}

function button(text, onClick) {
  const element = document.createElement('button')
  element.type = 'button'
  element.textContent = text
  element.addEventListener('click', onClick)
  return element
}

const nameOf = entry => `${entry.namespace}:${entry.key}`

function name(panel, label) {
  panel.setAttribute('role', 'dialog')
  panel.setAttribute('aria-label', label)
}

/** Lets the user pick one of `keys`; `guess` says none was read under the pointer itself. */
export function choose(x, y, keys, guess, onChosen) {
  const buttons = keys.map(entry => button(nameOf(entry), () => { close(); onChosen(entry) }))
  const panel = show(x, y, [line(guess ? 'Nearby, maybe this one:' : 'Which one?'), ...buttons])
  name(panel, 'Choose a translation')
  buttons[0]?.focus()
}

/**
 * Sends to `write`, one at a time, the fields whose text changed, up to the first problem, given back
 * with its locale. A field written expects its new text from then on: saving again sends what is left.
 */
export async function saveFields(fields, write) {
  for (const field of fields) {
    const { value } = field.area
    if (value === (field.expected ?? '')) continue
    const problem = await write({ locale: field.locale, value, expected: field.expected })
    if (problem) return `${field.locale}: ${problem}`
    field.expected = value
  }
  return null
}

/**
 * The translations of `entry` to correct: `values` is `[{ locale, value }]`, `first` the locale to show on
 * top. `onSave` gets each one changed, `{ locale, value, expected }`, and gives what to say, or nothing
 * when it is written.
 */
export function edit(x, y, entry, values, first, onSave, onOpen) {
  const fields = [...values].sort((a, b) => (b.locale === first) - (a.locale === first)).map(({ locale, value }, index) => {
    const label = document.createElement('label')
    label.textContent = locale
    label.htmlFor = `value-${index}`
    const area = document.createElement('textarea')
    area.id = label.htmlFor
    area.lang = locale
    area.dir = 'auto'
    area.rows = Math.min(6, Math.ceil((value ?? '').length / 45) || 1)
    area.value = value ?? ''
    if (value === null) area.placeholder = 'Missing'
    return { locale, expected: value, label, area }
  })
  const status = line('')
  status.setAttribute('role', 'status')
  const save = button('Save', async () => {
    save.disabled = true
    const problem = await saveFields(fields, onSave)
    if (!problem) return close()
    save.disabled = false
    status.textContent = problem
  })
  const actions = document.createElement('div')
  actions.className = 'actions'
  actions.append(save, button('Open in the IDE', () => { close(); onOpen() }))
  const panel = show(x, y, [line(nameOf(entry)), ...fields.flatMap(({ label, area }) => [label, area]), actions, status])
  name(panel, `Translations of ${nameOf(entry)}`)
  // What is typed is the panel's: the application may have shortcuts of its own.
  panel.addEventListener('keydown', event => {
    event.stopPropagation()
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) save.click()
  })
  fields[0]?.area.focus()
}

/** The problems of the layout check, each opening its translation; `findings` is `[{ locale, entry, kind }]`. */
export function report(x, y, findings, locales, onChosen) {
  const buttons = findings.map(finding =>
    button(`${finding.locale} · ${nameOf(finding.entry)} — ${finding.kind}`, () => { close(); onChosen(finding) }))
  const title = findings.length ? `${findings.length} to look at in ${locales.join(', ')}:` : `Nothing to report in ${locales.join(', ')}.`
  const panel = show(x, y, [line(title), ...buttons])
  name(panel, 'Layout check')
  buttons[0]?.focus()
}
