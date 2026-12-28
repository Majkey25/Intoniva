import test from 'node:test';
import assert from 'node:assert/strict';
import {setupRecording} from './recording.mjs';
import {RATE} from './song.mjs';

test('local recording lifecycle discards late results, limits input and releases file URLs', async t => {
  const nodes = {}, handlers = {}, urls = new Set(), workers = [];
  function node() {
    return {
      children:[], hidden:false, textContent:'', pause(){ this.paused = true; },
      removeAttribute(){}, load(){}, focus(){}, append(...items){ this.children.push(...items); },
      replaceChildren(...items){ this.children = items; },
    };
  }
  const el = key => nodes[key] ??= node();
  const file = {size:3000,arrayBuffer:async () => new ArrayBuffer(3000)};
  const input = el('audioFile'), player = el('recording'), status = el('fileStatus');
  let channels, rejectTransfer = false, channelCount = 2;
  class Decoder {
    async decodeAudioData(){
      channels = Array.from({length:channelCount}, () => new Float32Array(RATE));
      channels[0][31] = .5;
      if (channels[1]) channels[1][31] = -.25;
      return {numberOfChannels:channelCount,length:RATE,getChannelData:i => channels[i]};
    }
  }
  class Worker {
    constructor(){ workers.push(this); }
    terminate(){ this.closed = true; }
    postMessage(data, transfer){
      if (rejectTransfer && transfer) throw new DOMException('Transfer unavailable', 'DataCloneError');
      this.received = structuredClone(data, {transfer});
    }
  }
  const events = {addEventListener:(key,handler) => { handlers[key] = handler; }};
  globalThis.window = {...events, OfflineAudioContext:Decoder, WebAssembly, Worker};
  globalThis.document = {...events, createDocumentFragment:node, createElement:node};
  globalThis.Worker = Worker;
  globalThis.OfflineAudioContext = Decoder;
  t.after(() => {
    handlers.pagehide();
    for (const key of ['window','document','Worker','OfflineAudioContext']) delete globalThis[key];
  });
  t.mock.method(URL,'createObjectURL',() => {
    const url = 'blob:local' + workers.length;
    urls.add(url);
    return url;
  });
  t.mock.method(URL,'revokeObjectURL',url => urls.delete(url));
  const pause = setupRecording(el, english => english);
  const timers = new Map();
  t.mock.method(globalThis, 'setTimeout', (callback, ms) => {
    timers.set(callback,ms);
    return callback;
  });
  t.mock.method(globalThis, 'clearTimeout', callback => timers.delete(callback));
  input.files = [{size:32_000_001}];
  input.onchange();
  assert.match(status.textContent,/32 MB/);
  assert.equal(urls.size, 0);
  input.files = [file];
  input.onchange();
  player.duration = 601;
  await player.onloadedmetadata();
  assert.equal(urls.size, 0);
  player.duration = 1;
  input.onchange();
  const [timeout, delay] = timers.entries().next().value;
  assert.equal(delay,90000);
  timeout();
  assert.equal(urls.size,0);
  assert.match(status.textContent,/Could not analyze/);
  input.onchange();
  player.onerror();
  assert.equal(urls.size,0);
  assert.equal(timers.size,0);
  input.onchange();
  const pending = player.onloadedmetadata();
  el('clearFile').onclick();
  await pending;
  assert.equal(workers.length, 0);

  input.onchange();
  await player.onloadedmetadata();
  assert.deepEqual(channels.map(c => c.byteLength), [0,0]);
  assert.deepEqual(workers[0].received.map(c => c[31]), [.5,-.25]);
  el('clearFile').onclick();
  assert.ok(workers[0].closed);
  rejectTransfer = true;
  channelCount = 1;
  input.onchange();
  await player.onloadedmetadata();
  assert.deepEqual(workers[1].received.map(c => c[31]), [.5]);
  rejectTransfer = false;
  workers[0].onmessage({data:null});
  assert.equal(workers[1].closed, undefined);
  workers[1].onmessage({data:[{chord:'C',bass:'C3',seconds:.75}]});
  assert.ok(workers[1].closed);
  assert.equal(player.hidden,false);
  el('timeline').children[0].children[0].onclick();
  assert.equal(player.currentTime,.75);
  player.paused = false;
  pause();
  assert.ok(player.paused);
  assert.equal(urls.size,1);
  handlers.pagehide();
  assert.equal(urls.size,0);
  assert.equal(el('timeline').children.length,0);
  input.onchange();
  await player.onloadedmetadata();
  workers[2].onerror();
  assert.ok(workers[2].closed);
  assert.equal(urls.size,0);
  assert.equal(timers.size,0);
  assert.equal(el('chooseFile').disabled,false);
});
