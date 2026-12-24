// The page itself, in Chrome, with a stand-in for the IDE: what a layout does is only true in a browser.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { existsSync } from 'node:fs'
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import puppeteer from 'puppeteer-core'
import { i18nSupportPlusMiddleware } from '../src/server.js'

const chrome = process.env.CHROME_PATH ?? ['/usr/bin/google-chrome', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].find(existsSync)
// Never skipped in CI, where nobody would see it.
const options = { skip: !chrome && !process.env.CI && 'no Chrome: set CHROME_PATH' }
const root = join(dirname(fileURLToPath(import.meta.url)), '..')

const PAGE = `<!doctype html><meta charset="utf-8"><style>
  div { font: 16px monospace; width: 100px; white-space: nowrap; margin: 4px }
  .hidden { overflow: hidden } .ellipsis { overflow: hidden; text-overflow: ellipsis } .scroll { overflow: auto }
</style><body><button id="save"></button><p id="trans"></p>
<div class="hidden" id="cut"></div><div id="over"></div><div class="scroll" id="scroll"></div>
<div class="ellipsis" id="teaser"></div><div id="gone"></div><div id="late"></div>
<script type="importmap">{"imports":{"i18next":"/node_modules/i18next/dist/esm/i18next.js"}}</script>
<script type="module">
  import i18n from 'i18next'
  import { openKeysInIde } from '/src/index.js'
  const long = 'A very long translation'
  const render = () => {
    for (const id of ['save', 'cut', 'over', 'scroll', 'teaser', 'gone', 'late']) document.getElementById(id).textContent = i18n.t(id)
  }
  i18n.on('languageChanged', render)
  await i18n.use(openKeysInIde()).init({
    lng: 'de', fallbackLng: 'en', supportedLngs: ['de', 'en'], defaultNS: 'common', ns: ['common'],
    resources: {
      en: { common: { save: 'Save', cut: 'Short', over: 'Short', scroll: 'Short', teaser: long, late: 'Late' } },
      de: { common: { save: 'Speichern', cut: long, over: long, scroll: long, teaser: long } },
    },
  })
  render()
  document.getElementById('save').onclick = () => { window.saved = true }
  window.render = render
  window.ready = true
</script>`

let folder, ide, dev, browser, page, allowed, values

const listen = handler => new Promise(resolve => {
  const server = createServer(handler).listen(0, '127.0.0.1', () => resolve(server))
})

before(async () => {
  if (options.skip) return
  folder = await mkdtemp(join(tmpdir(), 'i18n-page-'))
  ide = await listen(async (request, response) => {
    let body = ''
    for await (const chunk of request) body += chunk
    const { locale, value, expected, keys } = JSON.parse(body)
    const action = request.url.split('/').at(-1)
    // An IDE older than this request answers a page of its own.
    if (action === 'missing') {
      missing.push(keys)
      return knowsMissing ? response.end('{"result":"listed"}') : response.writeHead(404).end('<html>404 Not Found</html>')
    }
    const answer = action === 'open' ? { result: 'opened' }
      : !allowed ? { result: 'not allowed' }
        : action === 'values' ? { result: 'values', reference: 'en', values: Object.entries(values).map(([locale, value]) => ({ locale, value })) }
          : (values[locale] ?? undefined) !== expected ? { result: 'changed' }
            : { result: 'written' }
    if (answer.result === 'written') values[locale] = value
    asked.push(action)
    response.end(JSON.stringify(answer))
  })
  const name = createHash('sha256').update(folder).digest('hex').slice(0, 32)
  await writeFile(join(folder, `${name}.json`), JSON.stringify({ port: ide.address().port, token: 't' }))
  const middleware = i18nSupportPlusMiddleware({ directory: folder, links: folder })
  dev = await listen((request, response) => middleware(request, response, async () => {
    if (request.url === '/') return response.setHeader('Content-Type', 'text/html').end(PAGE)
    const file = await readFile(join(root, request.url)).catch(() => null)
    if (!file) return response.writeHead(404).end()
    response.setHeader('Content-Type', 'text/javascript').end(file)
  }))
  browser = await puppeteer.launch({ executablePath: chrome, args: ['--no-sandbox'] })
})

after(async () => {
  await browser?.close()
  ide?.close()
  dev?.close()
  if (folder) await rm(folder, { recursive: true })
})

let asked, missing, knowsMissing, said

async function load({ editing, lists = true }) {
  allowed = editing
  knowsMissing = lists
  asked = []
  missing = []
  values = { de: 'Speichern', en: 'Save', fr: null }
  await page?.close()
  page = await browser.newPage()
  said = []
  page.on('console', message => said.push(message.text()))
  page.on('pageerror', error => said.push(String(error)))
  await page.goto(`http://127.0.0.1:${dev.address().port}/`)
  await page.waitForFunction('window.ready')
}

async function click(selector, ...keys) {
  for (const key of keys) await page.keyboard.down(key)
  await page.click(selector)
  for (const key of keys) await page.keyboard.up(key)
}

const PANEL = `[...document.body.children].map(host => host.shadowRoot?.querySelector('.panel')).find(Boolean)`
const panelText = async () => (await page.waitForFunction(`(${PANEL})?.innerText`)).jsonValue()
const plain = text => text.replace(/\u2060[^\u2060]*\u2060/g, '')

test('while the IDE only opens keys, Alt+click opens and shows nothing', options, async () => {
  await load({ editing: false })
  await click('#save', 'Alt')
  await page.waitForNetworkIdle({ idleTime: 100 })
  assert.deepEqual(asked, ['values', 'open'])
  assert.equal(await page.evaluate(`!!(${PANEL})`), false)
  assert.equal(await page.evaluate('window.saved'), undefined)
  await click('#save')
  assert.equal(await page.evaluate('window.saved'), true, 'a plain click is the application\'s')
})

test('a correction is written, then shown on the page', options, async () => {
  await load({ editing: true })
  await click('#save', 'Alt')
  assert.match(await panelText(), /common:save\s+de\s+en\s+fr/)
  // The language displayed comes first, and has the focus.
  await page.keyboard.down('Control')
  await page.keyboard.press('a')
  await page.keyboard.up('Control')
  await page.keyboard.type('Sichern')
  await page.keyboard.down('Control')
  await page.keyboard.press('Enter')
  await page.keyboard.up('Control')
  await page.waitForFunction(`!(${PANEL})`)
  assert.deepEqual(values, { de: 'Sichern', en: 'Save', fr: null })
  assert.equal(plain(await page.$eval('#save', element => element.textContent)), 'Sichern')
})

test('a value changed in the project meanwhile is not overwritten, and the panel stays', options, async () => {
  await load({ editing: true })
  await click('#save', 'Alt')
  await panelText()
  values.de = 'Ablegen'
  await page.keyboard.type('x')
  await page.keyboard.down('Control')
  await page.keyboard.press('Enter')
  await page.keyboard.up('Control')
  await page.waitForFunction(`(${PANEL})?.innerText.includes('nothing was written')`)
  assert.equal(values.de, 'Ablegen')
  await page.keyboard.press('Escape')
  assert.equal(await page.evaluate(`!!(${PANEL})`), false)
})

test('the layout check tells what only a translation breaks, and puts the language back', options, async () => {
  await load({ editing: true })
  await click('#trans', 'Alt', 'Shift').catch(() => page.evaluate(() => {
    document.body.dispatchEvent(new MouseEvent('click', { altKey: true, shiftKey: true, bubbles: true }))
  }))
  const lines = (await panelText()).split('\n').map(line => line.trim()).filter(Boolean)
  assert.deepEqual(lines, [
    '4 to look at in en, de:',
    'en · common:gone — key shown instead of a text',
    'de · common:cut — cut off',
    'de · common:over — overflows its box',
    'de · common:late — not translated',
  ])
  assert.equal(plain(await page.$eval('#save', element => element.textContent)), 'Speichern')
})

test('the keys the page misses are sent once, to an older IDE too, and nothing is said on the page', options, async () => {
  for (const lists of [true, false]) {
    await load({ editing: true, lists })
    await page.waitForNetworkIdle({ idleTime: 1_500 })
    assert.deepEqual(missing, [[{ namespace: 'common', key: 'gone', locale: 'de' }]])
    await page.evaluate('render()')
    await new Promise(resolve => setTimeout(resolve, 1_500))
    assert.equal(missing.length, 1)
    assert.deepEqual(said, [])
    assert.equal(await page.evaluate(`!!(${PANEL})`), false)
  }
})
