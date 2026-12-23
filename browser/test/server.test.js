import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { after, before, test } from 'node:test'
import { findLink, i18nSupportPlusMiddleware } from '../src/server.js'

const listen = handler => new Promise(resolve => {
  const server = createServer(handler).listen(0, '127.0.0.1', () => resolve(server))
})

let folder, links, app, ide, dev, received

before(async () => {
  folder = await mkdtemp(join(tmpdir(), 'i18n-browser-'))
  links = join(folder, 'links')
  app = join(folder, 'project', 'apps', 'web')
  await mkdir(links)
  await mkdir(app, { recursive: true })
  ide = await listen(async (request, response) => {
    let body = ''
    for await (const chunk of request) body += chunk
    received = { url: request.url, body: JSON.parse(body) }
    response.end('{"result":"opened"}')
  })
  const name = createHash('sha256').update(join(folder, 'project')).digest('hex').slice(0, 32)
  await writeFile(join(links, `${name}.json`), JSON.stringify({ port: ide.address().port, token: 'secret' }))
  const middleware = i18nSupportPlusMiddleware({ directory: app, links })
  dev = await listen((request, response) => middleware(request, response, () => response.end('the page')))
})

after(async () => {
  ide.close()
  dev.close()
  await rm(folder, { recursive: true })
})

const post = (headers = {}, body = '{"namespace":"common","key":"save","locale":"fr"}') => {
  received = null
  const own = `http://127.0.0.1:${dev.address().port}`
  return fetch(`${own}/__i18n-support-plus/open`, { method: 'POST', body, headers: { Origin: own, 'Content-Type': 'application/json', ...headers } })
}

test('the token of the closest folder above is added, and never sent back', async () => {
  const response = await post()
  assert.equal(await response.text(), '{"result":"opened"}')
  assert.deepEqual(received, {
    url: '/i18n-support-plus/open',
    body: { token: 'secret', namespace: 'common', key: 'save', locale: 'fr', directory: app },
  })
})

test('a page of another site, or one that hides what it sends, is refused', async () => {
  for (const headers of [{ Origin: 'https://example.com' }, { Origin: 'null' }, { 'Content-Type': 'text/plain' }]) {
    assert.equal((await post(headers)).status, 403)
    assert.equal(received, null)
  }
})

test('a body that is no request is refused', async () => {
  assert.equal((await post({}, 'nothing')).status, 403)
  assert.equal((await post({}, JSON.stringify({ key: 'x'.repeat(20_000) }))).status, 403)
})

test('any other request goes to the server', async () => {
  assert.equal(await (await fetch(`http://127.0.0.1:${dev.address().port}/`)).text(), 'the page')
})

test('no IDE, no link', async () => {
  assert.equal(await findLink(tmpdir(), join(folder, 'none')), null)
})
