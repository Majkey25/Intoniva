import {tappedBpm} from './dsp.mjs';

export function playTone(ctx, frequency, duration, level) {
  const osc = ctx.createOscillator(), gain = ctx.createGain(), now = ctx.currentTime;
  osc.frequency.value = frequency;
  gain.gain.setValueAtTime(0, now);
  gain.gain.linearRampToValueAtTime(level, now + .006);
  gain.gain.setValueAtTime(level, now + duration * .7);
  gain.gain.linearRampToValueAtTime(0, now + duration);
  osc.connect(gain);
  gain.connect(ctx.destination);
  osc.start(now);
  osc.stop(now + duration);
  return osc;
}

export function setupStudio(el, t, Audio, stopTuner, pauseRecording) {
  let playing = false, timer, epoch, ctx, lastTick, taps = [];
  const bpm = () => Number(el('bpm').value);
  const meter = () => Number(el('meter').value);
  function paint(i) {
    const beats = el('beats');
    if (beats.children.length !== meter()) {
      beats.replaceChildren();
      for (let j = 0; j < meter(); j++) beats.append(document.createElement('span'));
    }
    for (let j = 0; j < meter(); j++) beats.children[j].className = i === j ? 'on' : '';
  }
  function tick() {
    const interval = 60000 / bpm();
    const current = Math.floor((performance.now() - epoch) / interval);
    const beat = current % meter();
    if (current !== lastTick) {
      lastTick = current;
      paint(beat);
      if (ctx?.state === 'running') playTone(ctx, beat === 0 ? 1100 : 780, .035, .12);
    }
    // Anchor deadlines to the first beat and skip missed beats after a stall.
    timer = setTimeout(tick, Math.max(1, Math.ceil(epoch + (current + 1) * interval - performance.now())));
  }
  function reset() {
    clearTimeout(timer);
    epoch = performance.now();
    lastTick = -1;
    el('tempoValue').textContent = bpm();
    el('tempoRun').textContent = playing ? t('Stop metronome','Zastavit metronom') : t('Start metronome','Spustit metronom');
    el('tempoRun').setAttribute('aria-pressed', String(playing));
    if (playing) tick();
    else paint(-1);
  }
  function silence() {
    ctx?.close().catch(() => {});
    ctx = null;
  }
  function sound() {
    silence();
    el('tempoStatus').textContent = '';
    if (!playing || !el('click').checked) return;
    function failed() {
      silence();
      el('click').checked = false;
      el('tempoStatus').textContent = t('Sound unavailable. Follow the lights.', 'Zvuk není dostupný. Sleduj ukazatel.');
    }
    try {
      const current = new Audio();
      ctx = current;
      current.resume().catch(() => { if (ctx === current) failed(); });
    } catch { failed(); }
  }
  function stop() {
    playing = false;
    silence();
    reset();
  }
  el('click').onchange = sound;
  el('tempoRun').onclick = () => {
    if (playing) return stop();
    playing = true;
    sound();
    reset();
  };
  function setBpm(n) {
    el('bpm').value = Math.max(20, Math.min(400, Math.round(n)));
    reset();
  }
  el('bpm').oninput = reset;
  el('meter').onchange = reset;
  el('slower').onclick = () => setBpm(bpm() - 1);
  el('faster').onclick = () => setBpm(bpm() + 1);
  el('half').onclick = () => setBpm(bpm() / 2);
  el('twice').onclick = () => setBpm(bpm() * 2);
  el('tap').onclick = () => {
    const now = performance.now();
    if (now - (taps.at(-1) ?? now) > 3300) taps = [];
    taps = [...taps.slice(-5), now];
    const next = tappedBpm(taps);
    if (next) setBpm(next);
  };
  const views = ['tuner', 'tempo', 'chord'];
  for (const view of views) {
    el(view + 'Tab').onclick = () => {
      if (!el(view + 'Panel').hidden) return;
      if (view !== 'tuner') stopTuner();
      if (view !== 'tempo') stop();
      if (view !== 'chord') pauseRecording();
      for (const name of views) {
        el(name + 'Panel').hidden = name !== view;
        el(name + 'Tab').setAttribute('aria-pressed', String(name === view));
      }
    };
  }
  function hide() { stopTuner(); stop(); }
  document.addEventListener('visibilitychange', () => { if (document.hidden) hide(); });
  window.addEventListener('pagehide', hide);
  reset();

  const shapes={C:'x32010',D:'xx0232',Dm:'xx0231',D7:'xx0212',E:'022100',Em:'022000',E7:'020100',G:'320003',A:'x02220',Am:'x02210',A7:'x02020',Cmaj7:'x32000',Asus2:'x02200',Dsus4:'xx0233'};
  for(const k of Object.keys(shapes))el('chordSelect').add(new Option(k,k));
  function shape(){const key=el('chordSelect').value,seq=shapes[key];const ns='http://www.w3.org/2000/svg';let svg=document.createElementNS(ns,'svg');svg.setAttribute('viewBox','0 0 240 212');svg.setAttribute('role','img');svg.setAttribute('aria-label',key+' · '+seq.split('').join(' '));
   const line=(x,y,X,Y,w)=>{const l=document.createElementNS(ns,'line');for(const [a,v] of Object.entries({x1:x,y1:y,x2:X,y2:Y,stroke:'#776e5a','stroke-width':w}))l.setAttribute(a,v);svg.append(l)};
   for(let i=0;i<=4;i++)line(35,37+i*39,205,37+i*39,i?1.5:5);
   [...seq].forEach((v,i)=>{const x=35+i*34;line(x,37,x,193,2);const n=document.createElementNS(ns,v==='x'||v==='0'?'text':'circle');if(n.tagName==='text'){n.setAttribute('x',x);n.setAttribute('y',25);n.setAttribute('text-anchor','middle');n.textContent=v==='x'?'×':'○'}else{n.setAttribute('cx',x);n.setAttribute('cy',37+(Number(v)-.5)*39);n.setAttribute('r',10)}n.setAttribute('fill','#335040');svg.append(n)});el('chordDraw').replaceChildren(svg)}
  el('chordSelect').onchange=shape;shape();
}
