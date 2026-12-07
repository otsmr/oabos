// Only the offline fallback is cached. Feed pages are never stored, because
// they contain user data that would otherwise survive a logout.
const CACHE_NAME = 'oabos-offline-v4';
const OFFLINE_URL = '/offline.html';
const OFFLINE_ASSETS = [OFFLINE_URL, '/img/icon-192.png'];

self.addEventListener('install', event => {
    event.waitUntil(
        caches.open(CACHE_NAME)
            .then(cache => cache.addAll(OFFLINE_ASSETS))
            .then(() => self.skipWaiting())
    );
});

self.addEventListener('activate', event => {
    event.waitUntil((async () => {
        const keys = await caches.keys();
        await Promise.all(keys.filter(key => key !== CACHE_NAME).map(key => caches.delete(key)));
        await self.registration.navigationPreload?.enable();
        await self.clients.claim();
    })());
});

self.addEventListener('fetch', event => {
    if (event.request.mode === 'navigate') {
        event.respondWith((async () => {
            try {
                return (await event.preloadResponse) || await fetch(event.request);
            } catch (e) {
                return caches.match(OFFLINE_URL);
            }
        })());
        return;
    }

    const url = new URL(event.request.url);
    if (url.origin === self.location.origin && OFFLINE_ASSETS.includes(url.pathname)) {
        event.respondWith(fetch(event.request).catch(() => caches.match(url.pathname)));
    }
});
