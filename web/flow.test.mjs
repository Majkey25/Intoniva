import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import fs from 'node:fs/promises';
import {pitch,readout,note,presets} from './dsp.mjs';
const source=name=>fs.readFile(new URL(name,import.meta.url),'utf8');

test('user gesture, settings, pitch, stop-on-hide, permission failure',async()=>{
 const nodes=new Map();
 function el(id){if(!nodes.has(id))nodes.set(id,{textContent:'',value:'',options:[],style:{},setAttribute(k,v){this[k]=v},add(o){this.options.push(o)},replaceChildren(...a){this.options=a;this.value=''}});return nodes.get(id);}
 const events={},memo=new Map();let timer,stops=0,closes=0,denied=false;
 const track={stop(){stops++},addEventListener(){}};
 class AC{constructor(){this.sampleRate=48000;this.state='running'}async resume(){}async close(){closes++;this.state='closed'}createMediaStreamSource(){return {connect(){},disconnect(){}}}createAnalyser(){return {disconnect(){},getFloatTimeDomainData(a){for(let i=0;i<a.length;i++)a[i]=.4*Math.sin(2*Math.PI*24.5*i/48000)}}}}
 const document={hidden:false,getElementById:el,addEventListener(k,v){events[k]=v}};
 const context={pitch,readout,note,presets,document,window:{AudioContext:AC,addEventListener(k,v){events[k]=v}},navigator:{language:'en',mediaDevices:{async getUserMedia(){if(denied)throw Object.assign(new Error(),{name:'NotAllowedError'});return {getTracks:()=>[track]}}}},
 localStorage:{getItem:k=>memo.get(k),setItem:(k,v)=>memo.set(k,v)},Option:class{constructor(label,value){Object.assign(this,{label,value})}},setInterval:f=>(timer=f,1),clearInterval:()=>{timer=null}};
 vm.runInNewContext((await source('./app.mjs')).replace(/^import[^;]+;\s*/,''),context);
 assert.equal(el('mic').textContent,'Start microphone');el('preset').value='Bass · Drop G';el('preset').onchange();assert.equal(el('target').options.length,6);
 el('target').value='19';el('ref').valueAsNumber=440;el('ref').onchange();assert.match([...memo.values()][0],/Drop G/);
 await el('mic').onclick();assert.equal(el('mic').textContent,'Stop microphone');timer();assert.equal(el('note').textContent,'G0');assert.equal(el('guide').textContent,'In tune');
 document.hidden=true;events.visibilitychange();assert.equal(stops,1);assert.equal(closes,1);assert.equal(timer,null);assert.equal(el('note').textContent,'—');
 document.hidden=false;denied=true;await el('mic').onclick();assert.match(el('status').textContent,/denied/);assert.equal(el('mic').textContent,'Start microphone');
});
test('cache files exist, are limited to this app, and serve offline',async()=>{
 const scope='https://example.test/Intoniva/web/',handlers={},data=new Map(),deleted=[];let requests=[];
 const c={async addAll(urls){requests=urls;for(const url of urls)data.set(url,'cached '+url)},async match(k){return data.get(k)}};
 const other='other-app:example',old='intoniva-web:'+scope+':v0',caches={open:async()=>c,keys:async()=>[other,old],delete:async k=>{deleted.push(k);return true}};
 vm.runInNewContext(await source('./sw.js'),{self:{registration:{scope},location:new URL(scope),skipWaiting:async()=>{},clients:{claim:async()=>{}},addEventListener:(k,f)=>{handlers[k]=f}},caches,URL,fetch:()=>{throw Error('offline')}});
 let work;handlers.install({waitUntil:p=>{work=p}});await work;
 for(const url of requests){const path=url.slice(scope.length)||'index.html';await fs.access(new URL(path,import.meta.url));assert.ok(url.startsWith(scope));}
 handlers.activate({waitUntil:p=>{work=p}});await work;assert.deepEqual(deleted,[old]);let response;handlers.fetch({request:{method:'GET',url:scope+'index.html'},respondWith:p=>{response=p}});assert.equal(await response,'cached '+scope+'index.html');
 for(const url of ['https://unrelated.test/',scope+'not-cached','https://example.test/other-app/'])handlers.fetch({request:{method:'GET',url},respondWith:()=>assert.fail('unrelated request intercepted')});
});
