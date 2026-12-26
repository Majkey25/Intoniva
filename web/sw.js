const PREFIX='intoniva-web:'+self.registration.scope+':', CACHE=PREFIX+'v4.0';
const paths=['./','./index.html','./style.css','./app.mjs','./studio.mjs','./dsp.mjs','./mark.svg','./icon-192.png','./icon-512.png','./manifest.webmanifest',
  './blood.mjs','./recording.mjs','./song.mjs','./song-worker.mjs','./intoniva.wasm','./blood-LICENSE.txt'];
const urls=paths.map(p=>new URL(p,self.registration.scope).href);
// A new worker must not freeze stale HTTP responses from an older app version.
self.addEventListener('install', event => event.waitUntil((async () => {
  const cache = await caches.open(CACHE);
  await cache.addAll(urls.map(url => new Request(url, {cache:'reload'})));
  await self.skipWaiting();
})()));
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(keys=>Promise.all(keys.filter(k=>k.startsWith(PREFIX)&&k!==CACHE).map(k=>caches.delete(k)))).then(()=>self.clients.claim())));
self.addEventListener('fetch',e=>{if(e.request.method!=='GET')return;const u=new URL(e.request.url);if(u.origin!==self.location.origin)return;
const key=urls.includes(u.href)?u.href:null;if(!key)return;e.respondWith(caches.open(CACHE).then(async c=>(await c.match(key))||fetch(e.request)));});
