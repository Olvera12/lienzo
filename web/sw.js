/*
 * Service Worker de LienzoApp PWA (v1.2.0-pwa-1).
 * Estrategia offline-first segura para GitHub Pages y Safari iPadOS:
 * - Precachea todos los módulos estáticos al instalar.
 * - Responde desde red cuando hay conexión (para recibir actualizaciones al instante)
 *   y cae automáticamente a caché cuando el iPad está sin internet.
 */
const CACHE_NAME = 'lienzo-pwa-v1.2.0-3';

const PRECACHE_ASSETS = [
  './',
  './index.html',
  './styles.css',
  './manifest.webmanifest',
  './icons/icon.svg',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/apple-touch-icon.png',
  './js/i18n.js',
  './js/icons.js',
  './js/codec-lnz1.js',
  './js/zip-lite.js',
  './js/storage.js',
  './js/geometry.js',
  './js/export.js',
  './js/sao-menu.js',
  './js/canvas-view.js',
  './js/library-view.js',
  './js/onboarding.js',
  './js/app.js'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME)
      .then((cache) => cache.addAll(PRECACHE_ASSETS))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys.filter((k) => k !== CACHE_NAME).map((k) => caches.delete(k))
      ))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;

  // Network-first con respaldo a caché para que GitHub Pages actualice limpio sin romper offline.
  event.respondWith(
    fetch(req)
      .then((networkRes) => {
        if (networkRes && networkRes.ok && networkRes.type === 'basic') {
          const clone = networkRes.clone();
          caches.open(CACHE_NAME).then((cache) => cache.put(req, clone));
        }
        return networkRes;
      })
      .catch(() => caches.match(req).then((cached) => cached || caches.match('./index.html')))
  );
});
