import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { dirname, join, resolve } from 'node:path'

const PREFIX = '/__i18n-support-plus/'
/** What the page may ask, as the IDE names it. */
const ACTIONS = new Set(['open', 'values', 'write', 'missing'])
const MAX_BODY = 100_000
const LOOPBACK = new Set(['127.0.0.1', '::1', '::ffff:127.0.0.1'])

/** The port and token the IDE wrote for the project holding `directory`: the closest folder that has one. */
export async function findLink(directory, links = join(homedir(), '.i18n-support-plus')) {
  for (let folder = resolve(directory); ; folder = dirname(folder)) {
    const name = createHash('sha256').update(folder.replaceAll('\\', '/')).digest('hex').slice(0, 32)
    try {
      const link = JSON.parse(await readFile(join(links, `${name}.json`), 'utf8'))
      if (Number.isInteger(link.port) && typeof link.token === 'string') return link
    } catch {
      // No file for this folder, or one half gone: the folder above may have its own.
    }
    if (folder === dirname(folder)) return null
  }
}

/**
 * Whether the request comes from a page this server sent, on this computer. Any site open in the
 * browser can send a request here, and a server started with `--host` is reached by the whole network.
 */
function isOwnPage(request) {
  if (!LOOPBACK.has(request.socket.remoteAddress)) return false
  if (!request.headers['content-type']?.startsWith('application/json')) return false
  try {
    const origin = new URL(request.headers.origin)
    return origin.host === request.headers.host && ['localhost', '127.0.0.1', '[::1]'].includes(origin.hostname)
  } catch {
    return false
  }
}

async function bodyOf(request) {
  let body = ''
  // Read to its end even when too long: a request left half-read breaks the connection the next one uses.
  for await (const chunk of request) if (body.length <= MAX_BODY) body += chunk
  if (body.length > MAX_BODY) return null
  try {
    const json = JSON.parse(body)
    return json && typeof json === 'object' ? json : null
  } catch {
    return null
  }
}

async function relay(action, asked, directory, links, timeout) {
  const link = await findLink(directory, links)
  if (!link) return { result: 'no ide' }
  const { namespace, key, locale, value, expected, keys } = asked
  try {
    // 127.0.0.1: the IDE does not listen on IPv6, which `localhost` may mean.
    const response = await fetch(`http://127.0.0.1:${link.port}/i18n-support-plus/${action}`, {
      method: 'POST',
      body: JSON.stringify({ token: link.token, namespace, key, locale, value, expected, keys, directory: resolve(directory) }),
      signal: AbortSignal.timeout(timeout),
    })
    return await response.json()
  } catch (error) {
    // Out of time, the IDE may still do what it was asked: not the same as no IDE.
    return { result: error.name === 'TimeoutError' ? 'no answer' : 'no ide' }
  }
}

/**
 * The middleware a development server needs, `(request, response, next)`: it reads the IDE's token,
 * which the page never sees. `directory` is the application's folder.
 */
export function i18nSupportPlusMiddleware({ directory = process.cwd(), links, timeout = 10_000 } = {}) {
  return async (request, response, next) => {
    const action = request.url?.startsWith(PREFIX) ? request.url.slice(PREFIX.length) : null
    if (!ACTIONS.has(action) || request.method !== 'POST') return next()
    const own = isOwnPage(request)
    const body = await bodyOf(request)
    const asked = own ? body : null
    const answer = asked ? await relay(action, asked, directory, links, timeout) : { result: 'refused' }
    response.statusCode = asked ? 200 : 403
    response.setHeader('Content-Type', 'application/json')
    response.setHeader('Cache-Control', 'no-store')
    response.end(JSON.stringify(answer))
  }
}
