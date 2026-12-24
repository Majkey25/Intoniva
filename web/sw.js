const PREFIX='intoniva-web:'+self.registration.scope+':', CACHE=PREFIX+'v2.1';
const paths=['./','./index.html','./style.css','./app.mjs','./studio.mjs','./brand.png','./dsp.mjs','./mark.svg','./icon-192.png','./icon-512.png','./manifest.webmanifest'];
const urls=paths.map(p=>new URL(p,self.registration.scope).href);
self.addEventListener('install',e=>e.waitUntil(caches.open(CACHE).then(c=>c.addAll(urls)).then(()=>self.skipWaiting())));
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(keys=>Promise.all(keys.filter(k=>k.startsWith(PREFIX)&&k!==CACHE).map(k=>caches.delete(k)))).then(()=>self.clients.claim())));
self.addEventListener('fetch',e=>{if(e.request.method!=='GET')return;const u=new URL(e.request.url);if(u.origin!==self.location.origin)return;
const key=urls.includes(u.href)?u.href:null;if(!key)return;e.respondWith(caches.open(CACHE).then(async c=>(await c.match(key))||fetch(e.request)));});