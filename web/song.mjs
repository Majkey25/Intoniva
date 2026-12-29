import {scratch} from './blood.mjs';
import {note} from './dsp.mjs';

export const RATE = 12000;
export const MAX_SECONDS = 600;
const SIZE = 4096, STEP = SIZE / 4;
// At the 8% peak threshold an ideal 1/h series can reach harmonic 12.
// Include a few more to allow for a fundamental between FFT bins.
const partials = Array.from({length: 17}, (_, h) => h && Math.round(12 * Math.log2(h)));
const classes = Array.from({length: 12}, (_, i) => note(i + 60).slice(0, -1));
const chords = [];
for (const [suffix, intervals] of [['', [0,4,7]], ['m', [0,3,7]], ['5', [0,7]]]) {
  for (let root = 0; root < 12; root++) {
    const mask = intervals.reduce((bits, n) => bits | 1 << ((root + n) % 12), 0);
    chords.push({root, mask, name: classes[root] + suffix});
  }
}

// Same radix-four stage order and coefficients as Android's FftPlan.
export function fillPlan(table, size) {
  let k = 0;
  for (let q = Math.log2(size) % 2 ? 2 : 1; q < size; q *= 4) {
    for (let i = 0; i < q; i++) {
      for (let m = 1; m <= 3; m++) {
        const angle = -2 * Math.PI * m * i / (4 * q);
        table[k++] = Math.cos(angle);
        table[k++] = Math.sin(angle);
      }
    }
  }
  return k;
}

function normalize(values) {
  const norm = Math.hypot(...values);
  if (norm) for (let i = 0; i < values.length; i++) values[i] /= norm;
}

function analyzer(dsp) {
  const f64 = Float64Array, f32 = Float32Array;
  const [re, im, plan, notes, harmonic, chroma, bass, bank, scores] = scratch(dsp, [
    [f64,SIZE], [f64,SIZE], [f64,2 * (SIZE - 1)], [f32,88], [f32,88],
    [f32,12], [f32,12], [Uint32Array,4 * chords.length], [f64,chords.length],
  ]);
  fillPlan(plan, SIZE);
  chords.forEach(({root, mask}, i) => bank.set([root, mask, 0, 0], i * 4));
  const hann = f64.from({length:SIZE}, (_, i) => .5 - .5 * Math.cos(2 * Math.PI * i / (SIZE - 1)));
  const bins = new f64(Math.ceil(4400 * SIZE / RATE) + 2);
  const peaks = new f64(88);

  function writeWindow(samples, target, offset, first, end) {
    // The previous FFT overwrote both arrays. Clear any padding we won't write.
    if (first) target.fill(0, 0, first);
    if (end < SIZE) target.fill(0, end);
    for (let i = first; i < end; i++) target[i] = (samples[offset + i] || 0) * hann[i];
  }

  return (left, right, center) => {
    const offset = center - SIZE / 2, end = Math.min(SIZE, left.length - offset);
    let first = Math.max(0, -offset);
    while (first < end && !left[offset + first] && !right?.[offset + first]) first++;
    if (first === end) return null;
    writeWindow(left, re, offset, first, end);
    if (right) writeWindow(right, im, offset, first, end);
    else im.fill(0);
    if (!dsp.intoniva_fft(re.byteOffset, SIZE, im.byteOffset, SIZE, plan.byteOffset, plan.length)) {
      throw Error('FFT failed');
    }
    let peak = 0, power = 0;
    for (let i = 1; i < bins.length; i++) {
      // Combine channel power. A stereo signal with opposite phases must not disappear.
      const mirror = SIZE - i;
      bins[i] = Math.sqrt((re[i]**2 + im[i]**2 + re[mirror]**2 + im[mirror]**2) / (right ? 4 : 2));
      peak = Math.max(peak, bins[i]);
      power += bins[i] ** 2;
    }
    if (peak < .01 || peak ** 2 * 32 < power) return null;
    notes.fill(0);
    peaks.fill(0);
    for (let i = 2; i < bins.length - 1; i++) {
      const a = bins[i-1], b = bins[i], c = bins[i+1];
      if (b < peak * .08 || b <= a || b < c) continue;
      const hz = (i + .5 * (a-c) / (a - 2*b + c)) * RATE / SIZE;
      const key = Math.round(69 + 12 * Math.log2(hz / 440)) - 21;
      if (key < 0 || key >= notes.length) continue;
      peaks[key] = Math.max(peaks[key], b);
      notes[key] += Math.log1p(b) / Math.sqrt(hz);
    }
    normalize(notes);
    let heard = 0, independent = 0, low = -1;
    for (let i = 0; i < 88; i++) {
      if (notes[i] < .12) continue;
      if (low < 0 && i + 21 <= 60) low = i + 21;
      // Compare linear peaks before log compression. A third harmonic can
      // look like a fifth, and a fifth harmonic like a major third. Keep a
      // separately played high note if it rises above the harmonic envelope.
      let expected = 0, previous = 0;
      for (let h = 2; h < partials.length && partials[h] <= i; h++) {
        const root = i - partials[h];
        if (!peaks[root]) continue;
        expected = Math.max(expected, peaks[root] / h);
        previous = Math.max(previous, peaks[root + partials[h - 1]]);
      }
      if (peaks[i] <= 1.5 * expected) continue;
      const bit = 1 << ((i + 21) % 12);
      heard |= bit;
      // A loud but continuous series of overtones is still a single note.
      // Require two independent pitches before counting a spread voicing.
      if (peaks[i] > 1.5 * previous) independent |= bit;
    }
    if (!heard) return null;
    if (!(independent & (independent - 1))) return low >= 0 ? {chord:null, bass:note(low)} : null;
    if (!dsp.intoniva_harmony(notes.byteOffset, 88, .2, harmonic.byteOffset, 88,
        chroma.byteOffset, 12, bass.byteOffset, 12)) throw Error('Harmony failed');
    normalize(chroma);
    normalize(bass);
    if (!dsp.intoniva_scores(chroma.byteOffset, 12, bass.byteOffset, 12, heard, bank.byteOffset,
        bank.length, scores.byteOffset, scores.length)) throw Error('Chord scoring failed');

    let chord = null, best = .25;
    for (let i = 0; i < scores.length; i++) {
      const {mask, name} = chords[i];
      // Inferred harmonics must not add missing notes. Prefer the complete
      // triad to its root/fifth subset when a third is present.
      if ((heard & mask) !== mask || (name.endsWith('5') && heard !== mask)) continue;
      if (scores[i] > best) { best = scores[i]; chord = name; }
    }
    return chord || low >= 0 ? {chord, bass:low >= 0 ? note(low) : null} : null;
  };
}

export function analyze(dsp, left, right) {
  if (!left.length || left.length > RATE * MAX_SECONDS || (right && right.length !== left.length)) {
    throw RangeError('Invalid audio length');
  }
  const classify = analyzer(dsp), events = [];
  let last = null, run = 0;
  for (let center = 0; center < left.length; center += STEP) {
    const next = classify(left, right, center);
    if (next?.chord !== last?.chord || next?.bass !== last?.bass) run = 0;
    last = next;
    // Three consecutive frames suppress brief false onsets at note changes.
    if (next && ++run === 3) events.push({...next, seconds:(center - 2 * STEP) / RATE});
  }
  return events;
}
