import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import i18next from 'i18next'
import { openKeysInIde } from '../src/index.js'
import { withoutMarks } from '../src/marks.js'
import { MissingKeys } from '../src/missing.js'

const soon = () => new Promise(resolve => setTimeout(resolve, 20))

let sent, answer
before(() => {
  globalThis.document = { addEventListener() {} }
  globalThis.fetch = async (url, { body }) => { sent.push({ url, ...JSON.parse(body) }); return { json: async () => answer } }
})
after(() => { delete globalThis.document; delete globalThis.fetch })

const init = (options, ...modules) => {
  sent = []
  answer = { result: 'listed' }
  const i18n = i18next.createInstance()
  for (const module of modules) i18n.use(module)
  return i18n.use(openKeysInIde()).init({
    lng: 'fr', fallbackLng: 'en', ns: ['common', 'menu'], defaultNS: 'common',
    ...(modules.length ? {} : { resources: { fr: { common: { save: 'Sauver' } }, en: { common: { late: 'Late' }, menu: { home: 'Home' } } } }),
    ...options,
  }).then(() => i18n)
}

test('the keys found nowhere are sent once, grouped, with the text of the call', async context => {
  context.mock.timers.enable({ apis: ['setTimeout'] })
  const { t } = await init()
  for (const key of ['save', 'late', 'menu:home']) t(key)
  assert.equal(withoutMarks(t('gone', 'Gone, {{name}}', { name: 'Ada' })), 'Gone, Ada')
  t('gone')
  t(['menu:first', 'menu:last'])
  t('files', { count: 1, defaultValue_one: '{{count}} file', defaultValue_other: '{{count}} files' })
  t('files', { count: 5, defaultValue_one: '{{count}} file', defaultValue_other: '{{count}} files' })
  t('raw', { defaultValue: 'raw' })
  t('blank', { defaultValue: '' })
  assert.deepEqual(sent, [])
  context.mock.timers.tick(1_000)
  assert.deepEqual(sent, [{ url: '/__i18n-support-plus/missing', keys: [
    { namespace: 'common', key: 'gone', locale: 'fr', value: 'Gone, {{name}}' },
    { namespace: 'menu', key: 'last', locale: 'fr' },
    { namespace: 'common', key: 'files_one', locale: 'fr', value: '{{count}} file' },
    { namespace: 'common', key: 'files_other', locale: 'fr', value: '{{count}} files' },
    { namespace: 'common', key: 'raw', locale: 'fr' },
    { namespace: 'common', key: 'blank', locale: 'fr', value: '' },
  ] }])
})

test('what the application does of its missing keys does not change', async () => {
  const created = []
  const backend = { type: 'backend', init() {}, read: (_, __, done) => done(null, {}), create: (...args) => created.push(args) }
  const { t, options } = await init({}, backend)
  t('gone')
  assert.ok(!options.saveMissing)
  assert.deepEqual(created, [])

  const handled = []
  const own = await init({ saveMissing: true, missingKeyHandler: (...args) => handled.push(args.slice(0, 4)) })
  own.t('gone', 'Gone')
  assert.deepEqual(handled, [[['en'], 'common', 'gone', 'Gone']])
})

test('a namespace not loaded yet misses nothing', async context => {
  let load
  const backend = { type: 'backend', init() {}, read: (_, namespace, done) => { if (namespace === 'late') load = done; else done(null, {}) } }
  const { t, loadNamespaces } = await init({ fallbackLng: false }, backend)
  // After `init`, which waits on a timer of its own.
  context.mock.timers.enable({ apis: ['setTimeout'] })
  loadNamespaces('late')
  t('late:title')
  context.mock.timers.tick(1_000)
  assert.deepEqual(sent, [])
  load(null, { title: 'Title' })
  t('late:title')
  t('late:gone')
  context.mock.timers.tick(1_000)
  assert.deepEqual(sent.map(({ keys }) => keys), [[{ namespace: 'late', key: 'gone', locale: 'fr' }]])
})

test('once refused, nothing more is sent', async () => {
  const batches = []
  const missing = new MissingKeys(async keys => { batches.push(keys.map(({ key }) => key)); return false }, 1)
  missing.add({ namespace: 'common', key: 'a' })
  await soon()
  missing.add({ namespace: 'common', key: 'b' })
  await soon()
  assert.deepEqual(batches, [['a']])
})

test('what is sent is bounded: the keys, their size and the size of a request', async () => {
  const batches = []
  const missing = new MissingKeys(async keys => { batches.push(keys); return true }, 1)
  missing.add({ namespace: 'common', key: 'k'.repeat(1_001) })
  missing.add({ namespace: 'common', key: 'long', value: 'v'.repeat(5_001) })
  for (let index = 0; index < 600; index++) missing.add({ namespace: 'common', key: `key${index}`, value: 'é'.repeat(1_000) })
  await soon()
  const keys = batches.flat()
  assert.equal(keys.length, 500)
  assert.deepEqual(keys[0], { namespace: 'common', key: 'long', locale: undefined, value: undefined })
  assert.equal(new Set(keys.map(({ key }) => key)).size, 500)
  for (const batch of batches) assert.ok(Buffer.byteLength(JSON.stringify({ keys: batch })) < 95_000)
})
