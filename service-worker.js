// Cache hors ligne de la Radio Coran. Le préfixe « radio-coran- » est propre à ce site :
// tous les sites almeldawy.github.io partagent la même origine, on n'efface donc que nos caches.
const CACHE_NAME = 'radio-coran-v5';
const urlsToCache = [
  './',
  './index.html',
  './manifest.json',
  './logo-radio-512.png',
  './logo-radio-192.png',
  './logo-radio-64.png',
  './fonts/fonts.css',
  './fonts/amiri-arabic-400-normal.woff2',
  './fonts/amiri-arabic-700-normal.woff2',
  './fonts/amiri-latin-400-normal.woff2',
  './fonts/amiri-latin-700-normal.woff2',
  './fonts/inter-latin-300-normal.woff2',
  './fonts/inter-latin-400-normal.woff2',
  './fonts/inter-latin-600-normal.woff2',
  './fonts/inter-latin-ext-300-normal.woff2',
  './fonts/inter-latin-ext-400-normal.woff2',
  './fonts/inter-latin-ext-600-normal.woff2',
  './fonts/fraunces-latin-600-normal.woff2',
  './fonts/fraunces-latin-400-italic.woff2',
  './fonts/fraunces-latin-ext-600-normal.woff2',
  './fonts/fraunces-latin-ext-400-italic.woff2'
];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE_NAME).then((cache) => cache.addAll(urlsToCache)));
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) =>
      Promise.all(keys.filter((k) => k.startsWith('radio-coran-') && k !== CACHE_NAME).map((k) => caches.delete(k)))
    ).then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  // On ne touche jamais au flux audio ni aux requêtes non-GET : le navigateur les gère directement.
  if (req.method !== 'GET' || req.destination === 'audio' || req.url.includes('radiojar.com')) return;
  // Seuls les fichiers du site sont servis par le cache (pas les images ou sites externes).
  if (new URL(req.url).origin !== self.location.origin) return;

  // Page : réseau d'abord (les mises à jour arrivent tout de suite), cache si hors connexion.
  if (req.mode === 'navigate') {
    event.respondWith(
      fetch(req).then((res) => {
        if (res.ok) {
          const copy = res.clone();
          caches.open(CACHE_NAME).then((c) => c.put('./index.html', copy));
        }
        return res;
      }).catch(() => caches.match('./index.html'))
    );
    return;
  }
  // Autres fichiers (polices, images) : cache d'abord.
  event.respondWith(caches.match(req).then((res) => res || fetch(req)));
});
