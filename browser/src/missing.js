/** Kept per page load: past this, the page is not translated at all, which no list helps with. */
const MAX_KEYS = 500
// What the IDE takes; longer is no key, and a text cut in two is not worth proposing.
const MAX_NAME = 200
const MAX_KEY = 1_000
const MAX_VALUE = 5_000
/** In characters, three bytes each at most: a request stays under the 100 000 bytes the IDE reads. */
const MAX_REQUEST = 30_000

/**
 * The key i18next did not find, as it names it to `missingKeyHandler`, or null when it found one. Read from
 * what a post-processor is given: the `missingKey` event only comes with `saveMissing`, which would also
 * have the application's backend send the keys.
 */
export function missingKeyOf(i18n, keys, options, translator) {
  const resolved = options?.i18nResolved
  if (!resolved || translator.isValidLookup(resolved.res)) return null
  const { key, namespaces } = translator.extractFromKey([keys].flat().at(-1), options)
  const namespace = [namespaces].flat().at(-1)
  const locale = options.lng ?? translator.language
  // Not loaded yet, the key may well exist; the application draws again once it is.
  if (!locale || !i18n.hasLoadedNamespace(namespace, { lng: locale })) return null
  const plural = options.count !== undefined && typeof options.count !== 'string'
  const suffix = plural ? translator.pluralResolver.getSuffix(locale, options.count, options) : ''
  const value = options[`defaultValue${suffix}`] ?? options.defaultValue
    ?? (plural ? options[`defaultValue${translator.options.pluralSeparator}other`] : undefined)
  // `<Trans>` gives the key itself when it has no text.
  return { namespace, key: key + suffix, locale, value: typeof value === 'string' && value !== key ? value : undefined }
}

/**
 * Sends the keys missing, grouped, each once per page load. `send(keys)` tells whether they were taken; the
 * first time they are not — no IDE, one that does not know this request, its setting off — nothing more is
 * sent until the page is loaded again.
 */
export class MissingKeys {
  #send
  #delay
  #seen = new Set()
  #waiting = []
  #timer = null
  #stopped = false

  constructor(send, delay = 1_000) {
    this.#send = send
    this.#delay = delay
  }

  add({ namespace, key, locale, value }) {
    if (this.#stopped || this.#seen.size >= MAX_KEYS) return
    if (key === '' || key.length > MAX_KEY || namespace?.length > MAX_NAME) return
    const id = JSON.stringify([namespace, key])
    if (this.#seen.has(id)) return
    this.#seen.add(id)
    this.#waiting.push({ namespace, key, locale, value: value?.length > MAX_VALUE ? undefined : value })
    this.#timer ??= setTimeout(() => this.#flush(), this.#delay)
  }

  async #flush() {
    while (this.#waiting.length && !this.#stopped) {
      if (!await this.#send(this.#next())) this.#stopped = true
    }
    this.#waiting = []
    this.#timer = null
  }

  /** The first keys waiting that fit in one request, one at least. */
  #next() {
    let size = 0
    const end = this.#waiting.findIndex((entry, index) => (size += JSON.stringify(entry).length) > MAX_REQUEST && index > 0)
    return this.#waiting.splice(0, end < 0 ? this.#waiting.length : end)
  }
}
