import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import i18next from 'i18next'
import { openKeysInIde } from '../src/index.js'
import { withoutMarks } from '../src/marks.js'

const init = () => {
  const i18n = i18next.createInstance()
  return i18n.use(openKeysInIde()).init({
    lng: 'en', fallbackLng: 'en', ns: ['common', 'menu'], defaultNS: 'common',
    resources: { en: { common: { files_one: '{{count}} file', files_other: '{{count}} files' }, menu: { home: 'Home' } } },
  }).then(() => i18n)
}

let clicked
before(() => {
  globalThis.document = { addEventListener: (type, listener) => { if (type === 'click') clicked = listener } }
  globalThis.Element = class {}
})
after(() => { delete globalThis.document; delete globalThis.Element; delete globalThis.fetch })

/** The key Alt+click asks for on `text`. */
async function askedFor(text) {
  let asked
  globalThis.fetch = async (_, { body }) => { asked ??= JSON.parse(body); return { json: async () => ({ result: body.length ? 'not allowed' : '' }) } }
  const target = Object.assign(new Element(), {
    childNodes: [{ nodeType: 3, nodeValue: text }], getAttribute: () => null,
  })
  clicked({ altKey: true, target, clientX: 0, clientY: 0, preventDefault() {}, stopImmediatePropagation() {} })
  await new Promise(resolve => setImmediate(resolve))
  return asked
}

test('i18next texts are marked with the key resolved: plural form, namespace, missing key', async () => {
  const { t } = await init()
  assert.equal(withoutMarks(t('files', { count: 1 })), '1 file')
  assert.deepEqual(await askedFor(t('files', { count: 1 })), { namespace: 'common', key: 'files_one', locale: 'en' })
  assert.deepEqual(await askedFor(t('menu:home')), { namespace: 'menu', key: 'home', locale: 'en' })
  assert.deepEqual(await askedFor(t('menu:gone.away')), { namespace: 'menu', key: 'gone.away', locale: 'en' })
})

test('nothing is marked outside a browser', async () => {
  const { document } = globalThis
  delete globalThis.document
  assert.equal((await init()).t('menu:home'), 'Home')
  globalThis.document = document
})
