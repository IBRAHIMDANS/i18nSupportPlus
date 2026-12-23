/** The Vite plugin: `plugins: [i18nSupportPlus()]`. Does nothing in a build. */
export default function i18nSupportPlus(): { name: string; apply: 'serve'; configureServer(server: any): void }
