import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import fs from 'node:fs/promises';
import {pitch,readout,note,presets} from './dsp.mjs';

const source=name=>fs.readFile(new URL(name,import.meta.url),'utf8');

test('settings, pitch, hiding, permission denial and a late grant after switching tools',async()=>{
 const nodes=new Map();
 function element() {
  return {textContent:'', value:'', options:[], children:[], style:{},
   setAttribute(k,v){this[k]=v}, add(o){if(!this.options.length)this.value=o.value;this.options.push(o)}, append(o){this.children.push(o)},
   replaceChildren(...a){this.options=a;this.children=[];this.value=''}};
 }
 function el(id){if(!nodes.has(id))nodes.set(id,element());return nodes.get(id);}
 el('chordPanel').hidden=el('tempoPanel').hidden=true;
 const events={},memo=new Map();let timer,stops=0,closes=0,denied=false;
 const track={stop(){stops++},addEventListener(){}};
 let audio;
 class AC{constructor(){audio=this;this.sampleRate=48000;this.state='running'}async resume(){}async close(){closes++;this.state='closed'}createMediaStreamSource(){return {connect(){},disconnect(){}}}createAnalyser(){return {disconnect(){},getFloatTimeDomainData(a){for(let i=0;i<a.length;i++)a[i]=.4*Math.sin(2*Math.PI*24.5*i/48000)}}}}
 const document={hidden:false,createElement:element,createElementNS:element,getElementById:el,addEventListener(k,v){events[k]=v}};
 const context={pitch,readout,note,presets,tuner:async()=>{throw Error('no wasm')},document,setTimeout,clearTimeout,performance,window:{AudioContext:AC,addEventListener(k,v){events[k]=v}},navigator:{language:'en',mediaDevices:{async getUserMedia(){if(denied)throw Object.assign(new Error(),{name:'NotAllowedError'});return {getTracks:()=>[track]}}}},
 localStorage:{getItem:k=>memo.get(k),setItem:(k,v)=>memo.set(k,v),removeItem:k=>memo.delete(k)},Option:class{constructor(label,value){Object.assign(this,{label,value})}},setInterval:f=>(timer=f,1),clearInterval:()=>{timer=null}};
 const strip = s => s.replace(/^import .*;$/gm,'').replaceAll('export function','function');
 context.setupRecording=()=>()=>{};
 vm.runInNewContext(strip(await source('./studio.mjs')) + '\n' + strip(await source('./app.mjs')),context);
 assert.equal(el('micLabel').textContent,'Start microphone');el('preset').value='Bass · Drop G';el('preset').onchange();assert.equal(el('target').options.length,6);
 assert.equal(memo.size,0);
 el('remember').checked=true;el('remember').onchange();
 el('target').value='0';el('ref').valueAsNumber=440;el('ref').onchange();assert.match([...memo.values()][0],/Drop G/);
 await el('mic').onclick();assert.equal(el('micLabel').textContent,'Stop microphone');timer();assert.equal(el('note').textContent,'G0');assert.equal(el('guide').textContent,'In tune');
 for(let i=0;i<3;i++)timer();
 assert.equal(el('count').textContent,'In tune · 1 / 5');
 el('reset').onclick();assert.equal(el('count').textContent,'In tune · 0 / 5');
 document.hidden=true;events.visibilitychange();assert.equal(stops,1);assert.equal(closes,1);assert.equal(timer,null);assert.equal(el('note').textContent,'G0');
 document.hidden=false;denied=true;await el('mic').onclick();assert.match(el('status').textContent,/denied/);assert.equal(el('micLabel').textContent,'Start microphone');
 memo.set('other-app','keep');el('remember').checked=false;el('remember').onchange();
 assert.deepEqual([...memo.keys()],['other-app']);
 let permit;
 context.navigator.mediaDevices.getUserMedia=()=>new Promise(resolve=>{permit=resolve});
 const pending=el('mic').onclick();
 el('chordTab').onclick();
 permit({getTracks:()=>[track]});
 await pending;
 assert.equal(stops,2);
 assert.equal(closes,3);
 assert.equal(timer,null);
 assert.equal(el('mic')['aria-pressed'],'false');

 el('tunerTab').onclick();
 const interrupted=el('mic').onclick();
 await Promise.resolve();
 audio.state='suspended';
 permit({getTracks:()=>[track]});
 await interrupted;
 assert.equal(stops,3);
 assert.equal(closes,4);
 assert.equal(timer,null);
 assert.match(el('status').textContent,/unavailable/);
});
test('cache files exist, are limited to this app, and serve offline',async()=>{
 const scope='https://example.test/Intoniva/web/',handlers={},data=new Map(),deleted=[];let requests=[];
 const c={async addAll(files){
   assert.ok(files.every(request=>request.cache==='reload'));
   const urls=files.map(request=>request.url);
   requests=urls;for(const url of urls)data.set(url,'cached '+url)},
   async add(request){assert.equal(request.cache,'reload');requests.push(request.url);data.set(request.url,'cached '+request.url)},
   async match(k){return data.get(k)}};
 const other='other-app:example',old='intoniva-web:'+scope+':v0',caches={open:async()=>c,keys:async()=>[other,old],delete:async k=>{deleted.push(k);return true}};
 vm.runInNewContext(await source('./sw.js'),{self:{registration:{scope},location:new URL(scope),skipWaiting:async()=>{},clients:{claim:async()=>{}},addEventListener:(k,f)=>{handlers[k]=f}},caches,URL,Request,fetch:()=>{throw Error('offline')}});
 let work;handlers.install({waitUntil:p=>{work=p}});await work;
 assert.ok(data.has(scope+'intoniva.wasm'));
 for(const url of requests){const path=url.slice(scope.length)||'index.html';await fs.access(new URL(path,import.meta.url));assert.ok(url.startsWith(scope));}
 handlers.activate({waitUntil:p=>{work=p}});await work;assert.deepEqual(deleted,[old]);let response;handlers.fetch({request:{method:'GET',url:scope+'index.html'},respondWith:p=>{response=p}});assert.equal(await response,'cached '+scope+'index.html');
 for(const url of ['https://unrelated.test/',scope+'not-cached','https://example.test/other-app/'])handlers.fetch({request:{method:'GET',url},respondWith:()=>assert.fail('unrelated request intercepted')});
});

test('a blocked Wasm download leaves the offline tuner installed and can recover later', async () => {
  const scope = 'https://example.test/app/', wasm = scope + 'intoniva.wasm';
  const handlers = {}, data = new Map();
  let blocked = true, installed = false;
  const cache = {
    async addAll(files) {
      if (files.some(request => request.url === wasm)) throw Error('cannot precache Wasm');
      for (const {url} of files) data.set(url, new Response(url));
    },
    async add(request) { assert.equal(request.url, wasm); throw Error('blocked'); },
    async match(url) { return data.get(url)?.clone(); },
    async put(url, response) { data.set(url, response); },
  };
  vm.runInNewContext(await source('./sw.js'), {
    self:{registration:{scope}, location:new URL(scope), skipWaiting:async () => { installed = true; },
      addEventListener:(key,handler) => { handlers[key] = handler; }},
    caches:{open:async () => cache}, URL, Request,
    fetch:async request => {
      if (blocked) throw Error('offline');
      assert.equal(request.url, wasm);
      return new Response('module');
    },
  });
  let work;
  handlers.install({waitUntil:p => { work = p; }});
  await work;
  assert.ok(installed);
  const load = url => {
    let response;
    handlers.fetch({request:new Request(url), respondWith:p => { response = p; }});
    return response;
  };
  for (const name of ['index.html','app.mjs','blood.mjs','dsp.mjs']) {
    assert.equal(await (await load(scope + name)).text(),scope + name);
  }
  await assert.rejects(load(wasm), /offline/);
  blocked = false;
  assert.equal(await (await load(wasm)).text(),'module');
  blocked = true;
  assert.equal(await (await load(wasm)).text(),'module');
});
