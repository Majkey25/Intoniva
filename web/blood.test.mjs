import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {engine, scratch, tuner} from './blood.mjs';
import {pitch} from './dsp.mjs';
import {analyze, fillPlan, RATE} from './song.mjs';

const bytes = await readFile(new URL('./intoniva.wasm', import.meta.url));
const args = view => [view.byteOffset, view.length];
const tone = (...frequencies) => Float32Array.from({length:RATE}, (_, i) =>
  frequencies.reduce((v, f) => v + .12 * Math.sin(i * 2 * Math.PI * f / RATE), 0));

test('the offline module has no imports and matches tuner readings, including bass', async () => {
  assert.deepEqual(WebAssembly.Module.imports(await WebAssembly.compile(bytes)), []);
  const native = await tuner(bytes);
  const work = {tuner:native};
  for (const rate of [8000, 44100, 48000, 96000, 192000]) {
    for (const f of [21.55,24.5,30.87,41.2,110,220,440,880,1077.6]) {
      const input = Float32Array.from({length:32768}, (_, i) =>
        .3 * Math.sin(2 * Math.PI * i * f / rate) + .1 * Math.sin(4 * Math.PI * i * f / rate));
      const expected = pitch(input, rate);
      assert.ok(expected);
      assert.equal(pitch(input, rate, work), expected);
      assert.equal(work.tuner, native);
    }
  }
  assert.equal(pitch(new Float32Array(8192), 48000, work), null);
  const frame = tone(110);
  work.tuner = () => { throw Error('unavailable'); };
  assert.equal(pitch(frame, RATE, work), pitch(frame, RATE));
  assert.equal(work.tuner, null);
});

test('radix-four and cancellable butterflies match direct complex transforms', async () => {
  const dsp = await engine(bytes);
  for (const n of [4,8,16,32,64,2048,8192,32768]) {
    const [re, im, plan] = scratch(dsp, [[Float64Array,n], [Float64Array,n], [Float64Array,n*2]]);
    const table = plan.subarray(0, fillPlan(plan, n));
    const x = Float64Array.from({length:n}, (_, i) => Math.sin(i * .876));
    const y = Float64Array.from({length:n}, (_, i) => Math.cos(i * .123));
    re.set(x);
    im.set(y);
    assert.equal(dsp.intoniva_fft(...args(re), ...args(im), ...args(table)), 1);
    const bins = n > 64 ? [0,1,7,n/4,n-1] : x.keys();
    for (const k of bins) {
      let a = 0, b = 0;
      for (let i = 0; i < n; i++) {
        const angle = -2 * Math.PI * i * k / n;
        a += x[i] * Math.cos(angle) - y[i] * Math.sin(angle);
        b += x[i] * Math.sin(angle) + y[i] * Math.cos(angle);
      }
      assert.ok(Math.abs(a - re[k]) < n * 1e-11 && Math.abs(b - im[k]) < n * 1e-11);
    }
    const expectedRe = re.slice(), expectedIm = im.slice();
    re.set(x);
    im.set(y);
    let q = dsp.intoniva_prepare(...args(re), ...args(im));
    assert.ok(q === 1 || q === 2);
    for (let base = 0; q < n; base += 6 * q, q *= 4) {
      for (let k = 0; k < n/4; k += 256) {
        assert.equal(dsp.intoniva_stage(...args(re), ...args(im), ...args(table), q, base, k,
          Math.min(n/4, k + 256)), 1);
      }
    }
    assert.deepEqual(re, expectedRe);
    assert.deepEqual(im, expectedIm);
  }
});

test('fixed-window YIN preserves every lag on the direct and FFT paths', async () => {
  const dsp = await engine(bytes);
  for (const size of [0,2048,4096]) {
    const [input, out, re, im, plan] = scratch(dsp, [
      [Float64Array,2029],[Float64Array,329],[Float64Array,size],[Float64Array,size],[Float64Array,2 * size],
    ]);
    for (let i = 0; i < input.length; i++) input[i] = 10000 + Math.sin(i * .137) + Math.cos(i * .17);
    const table = plan.subarray(0, size ? fillPlan(plan, size) : 0);
    assert.equal(dsp.intoniva_difference(...args(input), ...args(out), ...args(re), ...args(im), ...args(table)), 1);
    for (let lag = 0; lag < out.length; lag++) {
      let expected = 0;
      for (let i = 0; i <= input.length - out.length; i++) expected += (input[i] - input[i + lag]) ** 2;
      assert.ok(Math.abs(expected - out[lag]) < 1e-8, 'lag ' + lag);
    }
  }
});

test('silent windows skip the FFT without losing right-only audio near either edge', async () => {
  const dsp = await engine(bytes);
  let calls = 0;
  const counted = {...dsp, intoniva_fft(...args) { calls++; return dsp.intoniva_fft(...args); }};
  const left = new Float32Array(8195), right = left.slice();
  assert.deepEqual(analyze(counted, left), []);
  assert.equal(calls, 0);
  right[1] = .5;
  right[right.length - 2] = -.5;
  assert.deepEqual(analyze(counted, left, right), []);
  // Three windows overlap the first impulse and two overlap the last.
  assert.equal(calls, 5);
});

test('local analysis keeps opposite phase stereo, bass-only and chord changes distinct', async () => {
  const dsp = await engine(bytes);
  const samples = new Float32Array(4 * RATE);
  samples.set(tone(65.406,130.81,164.81,196));
  samples.set(tone(110,130.81,164.81), RATE);
  samples.set(tone(41.2,61.73), 2 * RATE);
  samples.set(tone(30.87), 3 * RATE);
  const events = analyze(dsp, samples, samples.map(s => -s));
  assert.deepEqual(events.map(e => [e.chord, e.bass]), [['C','C2'],['Am','A2'],['E5','E1'],[null,'B0']]);
  events.forEach(({seconds}, i) => assert.ok(Math.abs(seconds - i) < .20));
  assert.deepEqual(analyze(dsp, tone(110,220,330,440,550,660)).map(e => e.chord), [null]);
  assert.deepEqual(analyze(dsp, tone()), []);
  let seed = 2612;
  assert.deepEqual(analyze(dsp, tone().map(() => ((seed = (1664525 * seed + 1013904223) >>> 0) / 2**32) - .5)), []);
  assert.throws(() => analyze(dsp, tone(), new Float32Array(1)), RangeError);
});

test('power chords with upper harmonics keep their fifth without inventing a third', async () => {
  const dsp = await engine(bytes);
  for (const [keys, chord, bass] of [
    [[40,47,52], 'E5', 'E2'], [[45,52,57], 'A5', 'A2'],
    [[40,47,52,56,59,64], 'E', 'E2'], [[40,47,52,55,59,64], 'Em', 'E2'],
    [[36,48,52,55], 'C', 'C2'], [[45,57,60,64], 'Am', 'A2'],
    [[45,64], 'A5', 'A2'], [[23], null, 'B0'],
  ]) {
    const audio = new Float32Array(RATE);
    for (let h = 1; h <= 8; h++) {
      for (const key of keys) {
        const step = 2 * Math.PI * 440 * 2 ** ((key - 69) / 12) * h / RATE;
        for (let i = 0; i < audio.length; i++) audio[i] += .1 / h * Math.sin(step * i);
      }
      if (![1,3,5,8].includes(h)) continue;
      const actual = analyze(dsp, audio).map(({chord,bass}) => [chord,bass]);
      assert.deepEqual(actual, [[chord,bass]], 'keys ' + keys + ', harmonics ' + h);
    }
  }
});

test('the file worker fetches only the local module and reports decoding or load failures', async t => {
  const messages = [], requests = [];
  globalThis.self = {postMessage: value => messages.push(value)};
  t.after(() => { delete globalThis.self; });
  const fetch = t.mock.method(globalThis, 'fetch', async url => {
    requests.push(url.href);
    return new Response(bytes);
  });
  await import('./song-worker.mjs');
  await self.onmessage({data:[tone(110,130.81,164.81)]});
  assert.deepEqual(requests, [new URL('./intoniva.wasm', import.meta.url).href]);
  assert.deepEqual(messages[0], [{chord:'Am',bass:'A2',seconds:0}]);
  await self.onmessage({data:[new Float32Array()]});
  fetch.mock.mockImplementation(async () => new Response(null,{status:404}));
  await self.onmessage({data:[tone(110)]});
  assert.deepEqual(messages.slice(1), [null, null]);
});
