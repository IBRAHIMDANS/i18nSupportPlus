import { i18nSupportPlusMiddleware } from './server.js'

/** The Vite plugin: `plugins: [i18nSupportPlus()]`. Does nothing in a build. */
export default function i18nSupportPlus() {
  return {
    name: 'i18n-support-plus',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use(i18nSupportPlusMiddleware({ directory: server.config.root }))
    },
  }
}
