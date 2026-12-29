import {pitch, readout, note, presets, parseTuning} from './dsp.mjs';
import {setupStudio, playTone} from './studio.mjs';
import {tuner} from './blood.mjs';
import {setupRecording} from './recording.mjs';

const $ = id => document.getElementById(id);
const cz = (navigator.language || '').startsWith('cs');
const tr = (en, cs) => cz ? cs : en;
const Audio = window.AudioContext || window.webkitAudioContext;
const labels = ['Chromaticky','Kytara · standard','Kytara · Drop D','Baskytara · 4 struny',
  'Baskytara · 5 strun','Baskytara · Drop G','Ukulele · vysoké G','Kytara · DADGAD',
  'Kytara · Open D','Kytara · Open G','7 strun · standard','7 strun · Drop A',
  '8 strun · standard','9 strun · standard','Baskytara · BEAD','Baskytara · Drop D',
  'Baskytara · 6 strun','Ukulele · nízké G','Ukulele · baryton','Housle / mandolína','Viola','Violoncello'];
if (cz) {
  document.documentElement.lang = 'cs';
  document.title = 'Intoniva · Ladička';
  $('privacy').href = '../privacy/#web-cs';
  $('strings').setAttribute('aria-label', 'Struny');
  $('modes').setAttribute('aria-label', 'Nástroje');
  for (const [id, label] of Object.entries({
    tunerName:'Ladička', chordName:'Akordy', privacy:'Soukromí', presetTitle:'Ladění',
    targetTitle:'Cílová struna', reset:'Vynulovat', customTitle:'Vlastní ladění',
    notesLabel:'Tóny s oktávou v pořadí strun', customSave:'Použít', saveLabel:'Pamatovat si ladění a A4',
    local:'Zvuk zůstává v zařízení.', terms:'Podmínky', cookies:'Úložiště', support:'Pomoc',
    legal:'Právní informace', license:'Licence MIT', tempoTitle:'Metronom', clickLabel:'Přehrávat klikání',
    tap:'Vyťukat tempo', meterLabel:'Dob v taktu', chordTitle:'Kniha akordů',
    chordHint:'Standardní kytara · od hlubokého E po vysoké E', shapeLabel:'Hmat',
    chordKey:'× tlumit · ○ prázdná · ● přitlačit',
  })) $(id).textContent = label;
  for (const id of ['terms', 'cookies', 'legal', 'support']) $(id).href += '#cestina';
}

const settingsKey = 'intoniva.web.settings.v1', customKey = 'intoniva.custom.v1';
function load(key) {
  try { return JSON.parse(localStorage.getItem(key)); } catch { return null; }
}
const saved = load(settingsKey);
const custom = load(customKey);
if (Array.isArray(custom) && custom.length && custom.length <= 12 &&
    custom.every(n => Number.isInteger(n) && n >= 18 && n <= 83)) presets.Custom = custom;
const keys = Object.keys(presets);
keys.forEach((v, i) => $('preset').add(new Option(cz ? labels[i] || 'Vlastní' : v, v)));
const known = keys.includes(saved?.preset);
$('preset').value = known ? saved.preset : keys[1];
$('remember').checked = known || !!presets.Custom;
const valid = n => Number.isFinite(n) && n >= 410 && n <= 480;
let ref = valid(saved?.ref) ? saved.ref : 440;
$('ref').value = ref;
function save() {
  $('storageStatus').textContent = '';
  if (!$('remember').checked) return;
  try {
    localStorage.setItem(settingsKey, JSON.stringify({preset:$('preset').value, ref}));
    if (presets.Custom) localStorage.setItem(customKey, JSON.stringify(presets.Custom));
  } catch {
    $('storageStatus').textContent = tr('Could not save changes.','Změny se nepodařilo uložit.');
  }
}
$('remember').onchange = () => {
  save();
  if (!$('remember').checked) {
    try {
      localStorage.removeItem(settingsKey);
      localStorage.removeItem(customKey);
    } catch {
      $('storageStatus').textContent = tr('Clear saved settings in your browser.','Vymaž uložená nastavení v prohlížeči.');
    }
  }
};

const values = () => presets[$('preset').value];
const selected = () => $('target').value === '' ? -1 : Number($('target').value);
const reference = () => values()[Math.max(0, selected())] ?? 69;
const frequency = midi => ref * 2 ** ((midi - 69) / 12);
const done = new Set();
let session = null;
function progress() {
  $('progress').hidden = !values().length;
  $('strings').hidden = !values().length;
  $('count').textContent = tr('In tune','Naladěno') + ' · ' + done.size + ' / ' + values().length;
  $('reset').disabled = done.size === 0;
  Array.from($('strings').children).forEach((b, i) => {
    b.setAttribute('aria-pressed', String(i - 1 === selected()));
    b.className = done.has(i - 1) ? 'done' : '';
    if (i) b.setAttribute('aria-label', $('target').options[i].label +
      (done.has(i - 1) ? tr(', in tune', ', naladěno') : ''));
  });
}
function populate() {
  const notes = values();
  $('target').replaceChildren(new Option(tr('Automatic','Automaticky'), ''));
  $('target').disabled = !notes.length;
  $('strings').replaceChildren();
  [null, ...notes].forEach((m, i) => {
    const value = i ? String(i - 1) : '';
    if (i) $('target').add(new Option((notes.length - i + 1) + ' · ' + note(m), value));
    const b = document.createElement('button');
    b.textContent = i ? note(m) : 'Auto';
    b.onclick = () => { $('target').value = value; changeTarget(); };
    $('strings').append(b);
  });
  done.clear();
  changeTarget();
}
function resetHold() {
  if (session) {
    session.candidate = -1;
    session.hold = 0;
  }
}
function help() {
  if (!session) return tr('Choose a string to tune by ear, or use the mic.',
    'Vyber strunu a laď podle sluchu nebo zapni mikrofon.');
  if (session.mode === 'tone') return tr('Start at low volume. Match the pitch by ear.',
    'Začni potichu a porovnej výšku tónu podle sluchu.');
  if (!session.stream) return tr('Allow microphone access or cancel.', 'Povol přístup k mikrofonu nebo žádost zruš.');
  if (new Set(values()).size < values().length && selected() < 0)
    return tr('Select each unison string separately.', 'Stejně laděné struny vybírej jednotlivě.');
  return tr('Play one string and let it ring.', 'Rozezvuč jednu strunu a nech ji znít.');
}
function changeTarget() {
  if (session?.mode === 'tone') stop();
  if (session) session.history = [];
  resetHold();
  progress();
  $('status').textContent = help();
  idle();
  controls();
}
$('target').onchange = changeTarget;
$('reset').onclick = () => { done.clear(); resetHold(); progress(); };
$('preset').onchange = () => { populate(); save(); };
$('ref').onchange = () => {
  const next = $('ref').valueAsNumber;
  if (valid(next) && next !== ref) {
    ref = Math.round(next * 100) / 100;
    done.clear();
    changeTarget();
    save();
  }
  $('ref').value = ref;
};
$('customSave').onclick = () => {
  const notes = parseTuning($('customNotes').value);
  if (!notes) {
    $('customMessage').textContent = tr('Use 1–12 notes from F♯0 to B5, e.g. E2 A2 D3.',
      'Zadej 1–12 tónů od F♯0 do B5, např. E2 A2 D3.');
    return;
  }
  if (!presets.Custom) $('preset').add(new Option(tr('Custom','Vlastní'), 'Custom'));
  presets.Custom = notes;
  $('preset').value = 'Custom';
  $('preset').onchange();
  $('customMessage').textContent = tr('Custom tuning applied.', 'Vlastní ladění je aktivní.');
};

function meter(name, hz, cents, guide, good = false) {
  if ($('note').textContent !== name) $('note').textContent = name;
  $('hz').textContent = hz ? hz.toFixed(2) + ' Hz' : '— Hz';
  $('cents').textContent = cents == null ? '' : (cents > 0 ? '+' : '') + cents + ' ¢';
  if ($('guide').textContent !== guide) $('guide').textContent = guide;
  const state = cents == null ? '' : good ? 'active good' : 'active';
  if ($('scale').className !== state) $('scale').className = state;
  const angle = Math.max(-50, Math.min(50, cents || 0)) * .81;
  $('needle').style.transform = 'rotate(' + angle + 'deg)';
}
function idle() {
  if (session?.mode === 'mic') meter('—', null, null, tr('Listening…','Poslouchám…'));
  else meter(note(reference()), frequency(reference()), null,
    session ? tr('Playing reference','Přehrávám tón') : tr('Reference tone','Referenční tón'));
}
function controls() {
  const mic = session?.mode === 'mic', tone = session?.mode === 'tone';
  $('mic').setAttribute('aria-pressed', String(mic));
  $('listen').setAttribute('aria-pressed', String(tone));
  $('micLabel').textContent = mic ? (session.stream ? tr('Stop microphone','Vypnout mikrofon') :
    tr('Cancel','Zrušit')) : tr('Start microphone','Zapnout mikrofon');
  $('toneLabel').textContent = tone ? tr('Stop','Zastavit') : tr('Play ','Přehrát ') + note(reference());
  $('state').textContent = mic && session.stream ? tr('MIC LIVE','MIKROFON ZAP.') : tr('MIC OFF','MIKROFON VYP.');
  $('state').className = mic && session.stream ? 'live' : '';
  $('refLabel').textContent = 'A4 · ' + ref + ' Hz';
}
function stop(message) {
  const s = session;
  session = null;
  if (s) {
    clearInterval(s.timer);
    clearTimeout(s.timeout);
    s.stream?.getTracks().forEach(track => track.stop());
    s.source?.disconnect();
    s.analyser?.disconnect();
    s.ctx.close().catch(() => {});
  }
  idle();
  controls();
  $('status').textContent = message || help();
}
function update(s) {
  if (session !== s) return;
  s.analyser.getFloatTimeDomainData(s.buf);
  const hz = pitch(s.buf, s.ctx.sampleRate, s.work);
  if (!hz) {
    resetHold();
    if (++s.misses === 4) { s.history = []; idle(); }
    return;
  }
  s.misses = 0;
  s.history.push(hz);
  if (s.history.length > 3) s.history.shift();
  const order = [...s.history].sort((a,b) => a - b);
  const shown = order[Math.floor(order.length / 2)];
  const notes = values(), lock = selected();
  const p = readout(shown, ref, notes, notes[lock]);
  const c = Math.round(p.cents);
  const good = Math.abs(p.cents) <= 5;
  meter(p.name, shown, c, good ? tr('In tune','Naladěno') :
    c < 0 ? tr('Flat · tune up','Zvýšit tón') : tr('Sharp · tune down','Snížit tón'), good);
  const i = lock >= 0 ? lock : notes.indexOf(p.target);
  // A microphone cannot distinguish two unison strings. Require an explicit selection.
  if (!good || i < 0 || (lock < 0 && i !== notes.lastIndexOf(p.target)) ||
      Math.abs(1200 * Math.log2(hz / frequency(p.target))) > 5) {
    resetHold();
    return;
  }
  if (s.candidate !== i) { s.candidate = i; s.hold = 0; }
  if (++s.hold === 4 && !done.has(i)) { done.add(i); progress(); }
}
const unavailable = tr('Audio unavailable. Check your browser and retry.',
  'Zvuk není dostupný. Zkontroluj prohlížeč a zkus to znovu.');
async function start(mode) {
  const previous = session?.mode;
  stop();
  if (previous === mode || document.hidden || $('tunerPanel').hidden) return;
  if (mode === 'mic' && !navigator.mediaDevices?.getUserMedia) {
    stop(tr('Microphone unavailable. Open over HTTPS or tune by ear.',
      'Mikrofon není dostupný. Otevři stránku přes HTTPS nebo laď podle sluchu.'));
    return;
  }
  let s;
  try {
    s = {mode, ctx:new Audio(), history:[], misses:0, work:{}};
    session = s;
    controls();
    idle();
    $('status').textContent = help();
    s.timeout = setTimeout(() => { if (session === s) stop(unavailable); }, 30000);
    // Both calls must start during the tap. A stale permission grant must still release its tracks.
    const ready = s.ctx.resume().catch(() => { if (session === s) stop(unavailable); });
    if (mode === 'tone') {
      await ready;
      if (session !== s) return;
      const tone = playTone(s.ctx, frequency(reference()), 2.4, .12);
      tone.onended = () => { if (session === s) stop(); };
      return;
    }
    // Keep permission and audio startup inside the original tap. JS handles
    // the first frame if compilation is slow or Wasm isn't available.
    tuner().then(run => { if (session === s) s.work.tuner = run; }).catch(() => {});
    const stream = await navigator.mediaDevices.getUserMedia({
      audio:{echoCancellation:false, noiseSuppression:false, autoGainControl:false}, video:false
    });
    if (session !== s) { stream.getTracks().forEach(track => track.stop()); return; }
    s.stream = stream;
    const track = stream.getTracks()[0];
    track.addEventListener('ended', () => { if (session === s) stop(); }, {once:true});
    await ready;
    if (session !== s) return;
    if (track.readyState === 'ended' || document.hidden) { stop(); return; }
    if (s.ctx.state !== 'running') { stop(unavailable); return; }
    clearTimeout(s.timeout);
    s.source = s.ctx.createMediaStreamSource(stream);
    s.analyser = s.ctx.createAnalyser();
    s.analyser.fftSize = s.ctx.sampleRate > 120000 ? 32768 : s.ctx.sampleRate > 60000 ? 16384 : 8192;
    s.source.connect(s.analyser);
    s.buf = new Float32Array(s.analyser.fftSize);
    s.timer = setInterval(() => update(s), 100);
    controls();
    $('status').textContent = help();
    s.ctx.onstatechange = () => {
      if (session === s && s.ctx.state !== 'running') stop(unavailable);
    };
  } catch (e) {
    if (session === s || !s) stop(e.name === 'NotAllowedError' ?
      tr('Microphone denied. Allow it in site settings or tune by ear.',
        'Mikrofon byl zamítnut. Povol ho v nastavení webu nebo laď podle sluchu.') : unavailable);
  }
}
$('mic').onclick = () => start('mic');
$('listen').onclick = () => start('tone');
populate();
stop();
setupStudio($, tr, Audio, stop, setupRecording($, tr));
if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('./sw.js').then(() => navigator.serviceWorker.ready)
    .then(() => { $('offline').textContent = tr('Available offline','Dostupné offline'); })
    .catch(() => { $('offline').textContent = tr('Online mode','Online režim'); });
}
