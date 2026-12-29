// One instance per listening session or file worker. Keep the samples out of
// the compiled module cache and use one allocation so views never detach.
export async function engine(bytes) {
  if (!bytes) {
    const response = await fetch(new URL('./intoniva.wasm', import.meta.url));
    if (!response.ok) throw Error('DSP unavailable');
    bytes = await response.arrayBuffer();
  }
  const {instance} = await WebAssembly.instantiate(bytes);
  instance.exports.__wasm_call_ctors?.();
  return instance.exports;
}

export function scratch(dsp, sizes) {
  const n = sizes.reduce((sum, [Type, count]) => sum + Type.BYTES_PER_ELEMENT * count + 15, 0);
  let pos = dsp.blood_alloc(n, 16) >>> 0;
  if (!pos) throw Error('Insufficient memory');
  return sizes.map(([Type, count]) => {
    const view = new Type(dsp.memory.buffer, pos, count);
    pos += Math.ceil(view.byteLength / 16) * 16;
    return view;
  });
}

export async function tuner(bytes) {
  const dsp = await engine(bytes);
  const [pcm] = scratch(dsp, [[Float32Array, 4096]]);
  return (samples, rate, lo, hi) => {
    pcm.set(samples);
    return dsp.intoniva_pitch(pcm.byteOffset, samples.length, rate, lo, hi) || null;
  };
}
