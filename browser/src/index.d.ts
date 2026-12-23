/**
 * The i18next module that lets Alt+click open a text's translation in the IDE:
 * `if (import.meta.env.DEV) i18n.use(openKeysInIde())`, before `init`. Development only.
 */
export function openKeysInIde(): { type: '3rdParty'; init(i18n: any): void }
