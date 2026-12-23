import type { IncomingMessage, ServerResponse } from 'node:http'

/** The middleware a development server needs to relay to the IDE. `directory` is the application's folder. */
export function i18nSupportPlusMiddleware(options?: { directory?: string }): (
  request: IncomingMessage,
  response: ServerResponse,
  next: (error?: unknown) => void,
) => Promise<void>
