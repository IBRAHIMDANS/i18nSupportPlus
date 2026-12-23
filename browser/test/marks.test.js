import assert from 'node:assert/strict'
import { test } from 'node:test'
import { keysAt } from '../src/find.js'
import { Marks, withoutMarks } from '../src/marks.js'

const save = { namespace: 'common', key: 'save', locale: 'en' }
const count = { namespace: 'common', key: 'files_one', locale: 'en' }

test('a marked text gives its key back, and its text without the mark', () => {
  const marks = new Marks()
  const text = marks.mark('Save', save)
  assert.deepEqual(marks.read(text), [save])
  assert.equal(withoutMarks(text), 'Save')
})

test('a key passed as a variable of another gives both', () => {
  const marks = new Marks()
  assert.deepEqual(marks.read(marks.mark(`Press ${marks.mark('Save', save)}`, count)), [count, save])
})

test('many keys stay apart, and one key keeps its number', () => {
  const marks = new Marks()
  const entries = Array.from({ length: 500 }, (_, i) => ({ namespace: 'ns', key: `k${i}`, locale: 'en' }))
  const texts = entries.map(entry => marks.mark('x', entry))
  assert.deepEqual(texts.map(text => marks.read(text)[0].key), entries.map(entry => entry.key))
  assert.equal(marks.mark('x', { ...entries[7] }), texts[7])
})

test('the joiners of an emoji or of Persian are no mark', () => {
  const marks = new Marks()
  marks.mark('Save', save)
  for (const text of ['👨‍👩‍👧', 'می‌خواهم']) {
    assert.deepEqual(marks.read(text), [])
    assert.equal(withoutMarks(text), text)
  }
})

/** As much of an element as keysAt reads. */
function element(attributes, ...children) {
  const self = {
    ownerDocument: { body: null },
    parentElement: null,
    childNodes: children.map(child => (typeof child === 'string' ? { nodeType: 3, nodeValue: child } : child)),
    getAttribute: name => attributes[name] ?? null,
    get textContent() { return this.childNodes.map(node => node.nodeValue ?? node.textContent).join('') },
  }
  self.childNodes.forEach(node => { if (!node.nodeType) node.parentElement = self })
  return self
}

test('an attribute is read as a text', () => {
  const marks = new Marks()
  const { keys, guess } = keysAt(element({ placeholder: marks.mark('Save', save) }), marks)
  assert.deepEqual([keys, guess], [[save], false])
})

test('inside a <Trans>, the key of the block around is a guess', () => {
  const marks = new Marks()
  const bold = element({}, 'now')
  element({}, marks.mark('Save ', save), bold)
  const { keys, guess } = keysAt(bold, marks)
  assert.deepEqual([keys, guess], [[save], true])
})

test('a text without any mark around it gives nothing', () => {
  assert.deepEqual(keysAt(element({}, 'Hello'), new Marks()).keys, [])
})

test('a block holding many keys is no guess', () => {
  const marks = new Marks()
  const icon = element({})
  element({}, ...Array.from({ length: 6 }, (_, i) => marks.mark('x', { ...save, key: `k${i}` })), icon)
  assert.deepEqual(keysAt(icon, marks).keys, [])
})
