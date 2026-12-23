const ATTRIBUTES = ['placeholder', 'title', 'alt', 'aria-label', 'value']
const TEXT_NODE = 3

/** Beyond this many keys, a block is a part of the page and says nothing of the text clicked. */
const MAX_GUESSES = 5

const textOf = node => node.nodeValue ?? ''

const ownText = element =>
  [
    ...[...element.childNodes].filter(node => node.nodeType === TEXT_NODE).map(textOf),
    ...ATTRIBUTES.map(name => element.getAttribute(name) ?? ''),
  ].join('')

/**
 * The keys shown where `element` was clicked: those of its own text and attributes, or else those of
 * the closest element around it holding any. `guess` tells the second case: a `<Trans>` carries its
 * mark in its first text only, but the text clicked may also be a literal next to a translated one.
 */
export function keysAt(element, marks) {
  const own = marks.read(ownText(element))
  if (own.length) return { keys: own, guess: false, element }
  // An icon in a button: the button's text is what is meant. Never up to the page itself.
  for (let around = element; around && around !== element.ownerDocument.body; around = around.parentElement) {
    const keys = marks.read(around.textContent ?? '')
    if (keys.length > MAX_GUESSES) break
    if (keys.length) return { keys, guess: true, element: around }
  }
  return { keys: [], guess: false, element }
}
