import {MAX_SECONDS, RATE} from './song.mjs';

function timestamp(seconds) {
  const tenths = Math.round(seconds * 10);
  return Math.floor(tenths / 600) + ':' + String(Math.floor(tenths / 10) % 60).padStart(2, '0')
    + '.' + tenths % 10;
}

export function setupRecording(el, t) {
  const input = el('audioFile'), player = el('recording'), list = el('timeline');
  const choose = el('chooseFile'), clear = el('clearFile'), status = el('fileStatus');
  choose.textContent = t('Analyze a song', 'Analyzovat skladbu');
  el('fileHint').textContent = t('Local audio · up to 10 min and 32 MB', 'Zvuk ze zařízení · do 10 minut a 32 MB');
  const error = t('Could not analyze this audio. Try a short MP3 or WAV.',
    'Zvuk se nepodařilo analyzovat. Zkus krátký soubor MP3 nebo WAV.');
  const limit = t('Choose a mono or stereo file up to 10 minutes and 32 MB.',
    'Vyber mono nebo stereo soubor do 10 minut a 32 MB.');
  let current;

  function reset(message = '') {
    if (current) {
      current.worker?.terminate();
      clearTimeout(current.timer);
      player.onloadedmetadata = player.onerror = null;
      player.pause();
      player.removeAttribute('src');
      player.load();
      URL.revokeObjectURL(current.url);
      current = null;
    }
    player.hidden = clear.hidden = list.hidden = true;
    list.replaceChildren();
    status.textContent = message;
    choose.disabled = false;
  }
  function show(events) {
    if (!events) return reset(error);
    current.worker.terminate();
    clearTimeout(current.timer);
    current.worker = null;
    clear.textContent = t('Remove', 'Odebrat');
    status.textContent = events.length
      ? t('Estimated chords and bass notes. Select a time to seek.',
        'Odhad akordů a basových tónů. Klepnutím na čas posuneš přehrávání.')
      : t('No stable chords or bass notes found.', 'Stabilní akordy ani basové tóny se nepodařilo rozpoznat.');
    const rows = document.createDocumentFragment();
    for (const {seconds, chord, bass} of events) {
      const button = document.createElement('button');
      const time = document.createElement('span'), name = document.createElement('strong');
      const low = document.createElement('span');
      time.textContent = timestamp(seconds);
      name.textContent = chord || '—';
      low.textContent = bass ? t('Bass ', 'Basa ') + bass : '';
      button.append(time, name, low);
      button.onclick = () => { player.currentTime = seconds; };
      rows.append(button);
    }
    list.replaceChildren(rows);
    list.hidden = !events.length;
    player.hidden = false;
    choose.disabled = false;
  }

  choose.onclick = () => input.click();
  clear.onclick = () => { reset(); choose.focus(); };
  input.onchange = () => {
    const file = input.files[0];
    input.value = '';
    if (!file) return;
    reset();
    if (!file.size || file.size > 32_000_000) return reset(limit);
    if (!window.OfflineAudioContext || !window.Worker || !window.WebAssembly) {
      return reset(t('This browser does not support song analysis.', 'Prohlížeč nepodporuje analýzu skladeb.'));
    }
    const job = current = {url:URL.createObjectURL(file)};
    choose.disabled = true;
    clear.hidden = false;
    clear.textContent = t('Cancel', 'Zrušit');
    status.textContent = t('Analyzing on this device…', 'Analyzuji v zařízení…');
    const fail = () => { if (current === job) reset(error); };
    job.timer = setTimeout(fail, 90000);
    player.onerror = fail;
    player.onloadedmetadata = async () => {
      if (current !== job) return;
      player.onloadedmetadata = null;
      // Check the duration before asking the platform to decompress the file.
      if (!(player.duration > 0 && player.duration <= MAX_SECONDS)) return reset(limit);
      try {
        const bytes = await file.arrayBuffer();
        if (current !== job) return;
        const audio = await new OfflineAudioContext(1, 1, RATE).decodeAudioData(bytes);
        if (current !== job) return;
        if (audio.numberOfChannels > 2 || audio.length > MAX_SECONDS * RATE) return reset(limit);
        // Playback uses the file URL, so the worker can take ownership of the decoded samples.
        const channels = Array.from({length:audio.numberOfChannels}, (_, i) => audio.getChannelData(i));
        const worker = job.worker = new Worker(new URL('./song-worker.mjs', import.meta.url), {type:'module'});
        worker.onmessage = ({data}) => { if (current === job) show(data); };
        worker.onerror = worker.onmessageerror = fail;
        try {
          worker.postMessage(channels, channels.map(a => a.buffer));
        } catch (e) {
          // Some decoders expose buffers that can only be cloned.
          if (e.name !== 'DataCloneError') throw e;
          worker.postMessage(channels);
        }
      } catch { fail(); }
    };
    player.src = job.url;
  };
  window.addEventListener('pagehide', () => reset());
  document.addEventListener('visibilitychange', () => { if (document.hidden && current) player.pause(); });
  return () => { if (current) player.pause(); };
}
