import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { dirname, join, resolve } from 'node:path'

const PATH = '/__i18n-support-plus/open'
const MAX_BODY = 10_000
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
  for await (const chunk of request) {
    body += chunk
    if (body.length > MAX_BODY) return null
  }
  try {
    const json = JSON.parse(body)
    return json && typeof json === 'object' ? json : null
  } catch {
    return null
  }
}

async function relay(asked, directory, links) {
  const link = await findLink(directory, links)
  if (!link) return 'no ide'
  const { namespace, key, locale } = asked
  try {
    // 127.0.0.1: the IDE does not listen on IPv6, which `localhost` may mean.
    const response = await fetch(`http://127.0.0.1:${link.port}/i18n-support-plus/open`, {
      method: 'POST',
      body: JSON.stringify({ token: link.token, namespace, key, locale, directory: resolve(directory) }),
      signal: AbortSignal.timeout(10_000),
    })
    return (await response.json()).result
  } catch {
    return 'no ide'
  }
}

/**
 * The middleware a development server needs, `(request, response, next)`: it reads the IDE's token,
 * which the page never sees. `directory` is the application's folder.
 */
export function i18nSupportPlusMiddleware({ directory = process.cwd(), links } = {}) {
  return async (request, response, next) => {
    if (request.url !== PATH || request.method !== 'POST') return next()
    const asked = isOwnPage(request) ? await bodyOf(request) : null
    const result = asked ? await relay(asked, directory, links) : 'refused'
    response.statusCode = asked ? 200 : 403
    response.setHeader('Content-Type', 'application/json')
    response.setHeader('Cache-Control', 'no-store')
    response.end(JSON.stringify({ result }))
  }
}
