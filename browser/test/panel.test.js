import assert from 'node:assert/strict'
import { test } from 'node:test'
import { saveFields } from '../src/panel.js'

const field = (locale, expected, value) => ({ locale, expected, area: { value } })

test('saving again after a failure sends only what is left to write', async () => {
  const fields = [field('en', 'Save', 'Store'), field('fr', null, 'Stocker'), field('de', 'Speichern', 'Speichern')]
  const sent = []
  const write = async change => {
    sent.push(change)
    return change.locale === 'fr' && sent.length === 2 ? 'busy' : null
  }

  assert.equal(await saveFields(fields, write), 'fr: busy')
  assert.equal(await saveFields(fields, write), null)

  assert.deepEqual(sent, [
    { locale: 'en', value: 'Store', expected: 'Save' },
    { locale: 'fr', value: 'Stocker', expected: null },
    { locale: 'fr', value: 'Stocker', expected: null },
  ])
})

test('a text changed again after it was written replaces the one written', async () => {
  const fields = [field('en', 'Save', 'Store')]
  const sent = []
  const write = async change => { sent.push(change); return null }

  await saveFields(fields, write)
  fields[0].area.value = 'Keep'
  await saveFields(fields, write)

  assert.deepEqual(sent.at(-1), { locale: 'en', value: 'Keep', expected: 'Store' })
})
