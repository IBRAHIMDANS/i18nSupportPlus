import { withoutMarks } from './marks.js'

const TOLERANCE = 1

export const CUT = 'cut off'
export const OVERFLOWS = 'overflows its box'
export const RAW_KEY = 'key shown instead of a text'
export const FALLBACK = 'not translated'

const outside = (text, box, across) =>
  across
    ? text.right > box.right + TOLERANCE || text.left < box.left - TOLERANCE
    : text.bottom > box.bottom + TOLERANCE || text.top < box.top - TOLERANCE

const clips = overflow => overflow === 'hidden' || overflow === 'clip'
const scrolls = overflow => overflow === 'auto' || overflow === 'scroll'

/** Whether the text of `node` is cut by a box around it, sticks out of its own, or neither (null). */
function overflowOf(node) {
  const range = document.createRange()
  range.selectNodeContents(node)
  const text = range.getBoundingClientRect()
  if (!text.width || !text.height) return null
  // Once a box scrolls in a direction, what is out of it is still reached.
  const follow = { x: true, y: true }
  let own = true
  let found = null
  for (let box = node.parentElement; box && box !== document.body; box = box.parentElement) {
    const { display, overflowX, overflowY, position } = getComputedStyle(box)
    if (display === 'inline' || display === 'contents') continue
    const rect = box.getBoundingClientRect()
    // A text for screen readers only: hidden on purpose.
    if (rect.width <= 1 || rect.height <= 1) return null
    for (const [axis, overflow, across] of [['x', overflowX, true], ['y', overflowY, false]]) {
      if (!follow[axis]) continue
      if (scrolls(overflow)) follow[axis] = false
      else if (outside(text, rect, across)) {
        if (clips(overflow)) return CUT
        // Only sideways: a line higher than its box is how many buttons are drawn.
        if (own && across) found = OVERFLOWS
      }
    }
    own = false
    if (position === 'fixed') break
  }
  return found
}

/** What is wrong with the texts now shown, in `locale`: `[{ entry, kind }]`. */
function problemsNow(marks, locale) {
  const problems = []
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
  while (walker.nextNode()) {
    const node = walker.currentNode
    const [entry] = marks.read(node.nodeValue)
    if (!entry) continue
    const text = withoutMarks(node.nodeValue)
    if (text === entry.key || text === `${entry.namespace}:${entry.key}`) problems.push({ entry, kind: RAW_KEY })
    else if (entry.locale && entry.locale.split('-')[0] !== locale.split('-')[0]) problems.push({ entry, kind: FALLBACK })
    const kind = overflowOf(node)
    if (kind) problems.push({ entry, kind })
  }
  return problems
}

/** The page drawn again after a change of language: its texts, then their fonts. */
async function settled() {
  await new Promise(resolve => setTimeout(resolve, 150))
  await document.fonts?.ready
  await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
}

/** One key whatever its plural form: another language may show another one. */
const idOf = ({ entry, kind }) => JSON.stringify([entry.namespace, entry.key.replace(/_(zero|one|two|few|many|other)$/, ''), kind])

/** The languages the application has, the one it falls back to first. */
export function localesOf(i18n) {
  const supported = i18n.options.supportedLngs || Object.keys(i18n.store?.data ?? {})
  const locales = supported.filter(locale => locale !== 'cimode')
  const fallback = [i18n.options.fallbackLng?.default ?? i18n.options.fallbackLng].flat().find(locale => locales.includes(locale))
  return fallback ? [fallback, ...locales.filter(locale => locale !== fallback)] : locales
}

/**
 * Shows the page in each language and gives what is wrong in each: `[{ locale, entry, kind }]`. The first
 * locale is the one the others are compared to: a text already cut there is cut on purpose, or for a
 * reason no translation explains. The language displayed is put back.
 */
export async function checkLayout(i18n, marks, locales = localesOf(i18n)) {
  const shown = i18n.language
  const findings = []
  let expected
  try {
    for (const locale of locales) {
      await i18n.changeLanguage(locale)
      await settled()
      const problems = problemsNow(marks, locale)
      expected ??= new Set(problems.map(idOf))
      const seen = new Set()
      for (const problem of problems) {
        const id = idOf(problem)
        // A key shown raw in the reference is a problem in itself, told once, under it.
        if (seen.has(id) || (expected.has(id) && (locale !== locales[0] || problem.kind !== RAW_KEY))) continue
        seen.add(id)
        findings.push({ locale, ...problem })
      }
    }
  } finally {
    await i18n.changeLanguage(shown)
  }
  return findings
}
