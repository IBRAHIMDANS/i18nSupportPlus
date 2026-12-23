const STYLE = `
  :host { all: initial }
  .panel { position: fixed; z-index: 2147483647; max-width: 420px; padding: 8px; border-radius: 8px; font: 13px/1.4 system-ui, sans-serif;
    color: #1f2328; background: #fff; border: 1px solid #c9ced6; box-shadow: 0 6px 24px rgb(0 0 0 / .2) }
  p { margin: 4px 8px }
  button { display: block; width: 100%; padding: 6px 8px; border: 0; border-radius: 4px; font: inherit; text-align: left;
    color: inherit; background: none; cursor: pointer; overflow-wrap: anywhere }
  button:hover, button:focus-visible { background: #e8eefc; outline: none }
  @media (prefers-color-scheme: dark) {
    .panel { color: #dfe1e5; background: #2b2d30; border-color: #4e5157 }
    button:hover, button:focus-visible { background: #2e436e }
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

/** Lets the user pick one of `keys`; `guess` says none was read under the pointer itself. */
export function choose(x, y, keys, guess, onChosen) {
  const buttons = keys.map(entry => {
    const button = document.createElement('button')
    button.textContent = `${entry.namespace}:${entry.key}`
    button.addEventListener('click', () => { close(); onChosen(entry) })
    return button
  })
  const panel = show(x, y, [line(guess ? 'Nearby, maybe this one:' : 'Open in the IDE:'), ...buttons])
  panel.setAttribute('role', 'dialog')
  panel.setAttribute('aria-label', 'Open a translation in the IDE')
  buttons[0]?.focus()
}
