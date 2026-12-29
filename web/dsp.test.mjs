import test from 'node:test';
import assert from 'node:assert/strict';
import {pitch,readout,note,presets} from './dsp.mjs';
for(const rate of [44100,48000,96000])for(const f of [21.55,24.4997,30.8677,41.2034,82.4069,196,329.628,440,880,1077.6]){
 test(rate+' Hz sample rate, '+f+' Hz input',()=>{const signal=Float32Array.from({length:Math.max(8192,rate*0.17|0)},(_,i)=>{const x=2*Math.PI*f*i/rate;return .25*Math.sin(x)+.12*Math.sin(2*x)+.07*Math.sin(3*x);});
 const found=pitch(signal,rate); assert.ok(found&&Math.abs(1200*Math.log2(found/f))<8, String(found));});}
test('silence, DC and short frames rejected',()=>{for(const a of [new Float32Array(8192),new Float32Array(8192).fill(.25),new Float32Array(32)])assert.equal(pitch(a,48000),null);});
test('noise rejected',()=>{let seed=17;const a=Float32Array.from({length:8192},()=>((seed=(1664525*seed+1013904223)>>>0)/4294967296)-.5);assert.equal(pitch(a,48000),null);});
test('A4, alternate calibration, auto and manual targets',()=>{assert.equal(note(19),'G0');assert.equal(readout(444,444).cents,0);assert.equal(readout(24.5,440,presets['Bass · Drop G']).name,'G0');assert.equal(readout(440,440,[],68).cents,100);});
test('reuses scratch storage and reads the newest samples across rates', () => {
  const work = {};
  for (const rate of [44100,48000,96000,44100]) {
    const frame = Float32Array.from({length:32768}, (_,i) =>
      i < 16384 ? 0 : .3 * Math.sin(2 * Math.PI * 110 * i / rate));
    assert.ok(Math.abs(pitch(frame, rate, work)-110) < .1);
    const {samples} = work;
    assert.equal(pitch(frame, rate, work), pitch(frame, rate));
    assert.equal(samples, work.samples);
    assert.equal(pitch(frame.fill(0), rate, work), null);
  }
});
