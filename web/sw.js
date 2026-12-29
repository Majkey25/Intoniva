const PREFIX='intoniva-web:'+self.registration.scope+':', CACHE=PREFIX+'v4.2';
const paths=['./','./index.html','./style.css','./app.mjs','./studio.mjs','./dsp.mjs','./mark.svg','./icon-192.png','./icon-512.png','./manifest.webmanifest',
  './blood.mjs','./recording.mjs','./song.mjs','./song-worker.mjs','./blood-LICENSE.txt'];
const urls=paths.map(p=>new URL(p,self.registration.scope).href);
const wasm = new URL('./intoniva.wasm', self.registration.scope).href;
// A new worker must not freeze stale HTTP responses from an older app version.
self.addEventListener('install', event => event.waitUntil((async () => {
  const cache = await caches.open(CACHE);
  await cache.addAll(urls.map(url => new Request(url, {cache:'reload'})));
  // The JS tuner can work offline even if a network blocks WebAssembly.
  try { await cache.add(new Request(wasm, {cache:'reload'})); } catch {}
  await self.skipWaiting();
})()));
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(keys=>Promise.all(keys.filter(k=>k.startsWith(PREFIX)&&k!==CACHE).map(k=>caches.delete(k)))).then(()=>self.clients.claim())));
self.addEventListener('fetch', event => {
  const {request} = event;
  if (request.method !== 'GET' || (request.url !== wasm && !urls.includes(request.url))) return;
  event.respondWith((async () => {
    const cache = await caches.open(CACHE);
    const cached = await cache.match(request.url);
    if (cached) return cached;
    const response = await fetch(request);
    // Retry an optional module that was missing at install time.
    if (request.url === wasm && response.ok) {
      try { await cache.put(wasm, response.clone()); } catch {}
    }
    return response;
  })());
});
