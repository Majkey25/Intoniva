// Keep the newest part of a live frame. The session owns its scratch buffers.
export function pitch(frame, rate, work = {}) {
  if (!Number.isFinite(rate) || rate < 8000 || !frame?.length) return null;
  const step = Math.max(1, Math.floor(rate / 11025)), fs = rate / step;
  // Include adjacent lags for interpolation, even at F♯0 with A4 set to 410 Hz.
  const hi = Math.ceil(fs / 21) + 1, lo = Math.max(2, Math.floor(fs / 1100));
  const win = Math.min(hi * 2, Math.floor(frame.length / step) - hi - 1);
  if (win < hi) return null;
  if (work.samples?.length !== win + hi + 1) work.samples = new Float32Array(win + hi + 1);
  const a = work.samples, start = frame.length - step * a.length;
  let sum = 0, sq = 0;
  for (let i = 0; i < a.length; i++) {
    let value = 0;
    for (let j = 0; j < step; j++) value += frame[start + i * step + j];
    value /= step;
    a[i] = value;
    sum += value;
    sq += value * value;
  }
  if (sq / a.length - (sum / a.length) ** 2 < 0.000006) return null;
  if (work.tuner) {
    try { return work.tuner(a, fs, lo, hi); }
    catch { work.tuner = null; }
  }
  // Use normalized differences to find the first trough. Interpolate the raw
  // differences to avoid bias from the lag-dependent normalization at high notes.
  let total = 0, left = 0, middle = 0, previous = 1;
  for (let lag = 1; lag <= hi; lag++) {
    let error = 0;
    for (let i = 0; i < win; i++) {
      const delta = a[i] - a[i + lag];
      error += delta * delta;
    }
    total += error;
    const normalized = total ? error * lag / total : 1;
    if (lag > lo && previous < .15 && normalized >= previous) {
      const den = left - 2 * middle + error;
      const offset = den ? Math.max(-.5, Math.min(.5, (left - error) / (2 * den))) : 0;
      const hz = fs / (lag - 1 + offset);
      return hz >= 21 && hz <= 1100 ? hz : null;
    }
    previous = normalized;
    left = middle;
    middle = error;
  }
  return null;
}
export const presets={
 'Chromatic':[],'Guitar · standard':[40,45,50,55,59,64],'Guitar · Drop D':[38,45,50,55,59,64],
 'Bass · four strings':[28,33,38,43],'Bass · five strings':[23,28,33,38,43],
 'Bass · Drop G':[19,26,31,36,41],'Ukulele · high G':[67,60,64,69]};
Object.assign(presets,{'Guitar · DADGAD':[38,45,50,55,57,62],'Guitar · Open D':[38,45,50,54,57,62],'Guitar · Open G':[38,43,50,55,59,62],'7-string · standard':[35,40,45,50,55,59,64],'7-string · Drop A':[33,40,45,50,55,59,64],'8-string · standard':[30,35,40,45,50,55,59,64],'9-string · standard':[25,30,35,40,45,50,55,59,64],'Bass · BEAD':[23,28,33,38],'Bass · Drop D':[26,33,38,43],'Bass · six strings':[23,28,33,38,43,48],'Ukulele · low G':[55,60,64,69],'Ukulele · baritone':[50,55,59,64],'Violin / mandolin':[55,62,69,76],'Viola':[48,55,62,69],'Cello':[36,43,50,57]});
export function parseTuning(raw){const tokens=raw.trim().replaceAll('♯','#').replaceAll('♭','b').split(/[\s,]+/);if(tokens.length<1||tokens.length>12)return null;const ns=[];for(const token of tokens){const m=/^([A-G])([#b]?)([0-8])$/i.exec(token);if(!m)return null;const n=12*(1+Number(m[3]))+({C:0,D:2,E:4,F:5,G:7,A:9,B:11})[m[1].toUpperCase()]+(m[2]==='#'?1:m[2].toLowerCase()==='b'?-1:0);if(n<18||n>83)return null;ns.push(n)}return ns;}
export function tappedBpm(times){if(times.length<2)return null;const gaps=times.slice(1).map((n,i)=>n-times[i]).sort((a,b)=>a-b);const gap=gaps[Math.floor(gaps.length/2)];return Math.max(20,Math.min(400,Math.round(60000/gap)));}
export function note(m){return ['C','C♯','D','D♯','E','F','F♯','G','G♯','A','A♯','B'][((m%12)+12)%12]+(Math.floor(m/12)-1);}
export function readout(hz,ref,strings=[],locked=null){const m=69+12*Math.log2(hz/ref);
 const target=locked??(strings.length?strings.reduce((p,v)=>Math.abs(v-m)<Math.abs(p-m)?v:p):Math.round(m));
 return {target,name:note(target),cents:100*(m-target)};}
