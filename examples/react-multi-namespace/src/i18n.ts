import i18n from 'i18next';
import HttpBackend from 'i18next-http-backend';
import LanguageDetector from 'i18next-browser-languagedetector';
import { initReactI18next } from 'react-i18next';
import { openKeysInIde } from '@ibrahimdans/i18n-support-plus-browser';

// Alt+click a text of the page to correct its translations or open them in the IDE.
if (import.meta.env.DEV) i18n.use(openKeysInIde());

i18n
  .use(HttpBackend)
  .use(LanguageDetector)
  .use(initReactI18next)
  .init({
    fallbackLng: 'en',
    supportedLngs: ['en', 'fr'],
    ns: ['auth', 'common', 'navigation', 'dashboard', 'deposit-box'],
    defaultNS: 'common',
    interpolation: {
      escapeValue: false, // React already escapes values
    },
    backend: {
      loadPath: '/locales/{{lng}}/{{ns}}.json',
    },
    detection: {
      order: ['localStorage', 'navigator'],
      caches: ['localStorage'],
    },
  });

export default i18n;
