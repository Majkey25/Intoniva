# Intoniva Web
Independent installable tuner for guitar, bass (including five-string Drop G), ukulele and chromatic use. Auto matches the nearest preset string; lock a target to see the distance to one particular string. Reference A4 supports 410–480 Hz. The microphone is never uploaded, played back or recorded; only tuning and calibration settings can be saved. Enable “Remember tuning and A4 here” to keep them in shared origin storage. Disable it to erase them. The microphone stops when the app is hidden. English and Czech UI.

Serve this directory over HTTPS, or locally with `python3 -m http.server 8080 --directory web` from the repository root. Open `http://localhost:8080`. Internet is needed for first load; wait for “Available offline.” On iPhone open the HTTPS URL in Safari, Share → Add to Home Screen, then allow microphone access from the installed app. A non-HTTPS LAN address cannot request microphone access. The existing Pages site serves this app at [Open the tuner](https://majkey25.github.io/Intoniva/app/). The Android and store builds are independent.

Physical phone microphones can filter G0 (24.5 Hz). If it will not lock, use a supported external audio input or check the octave harmonic against G1 in Chromatic mode. Signed cents may exceed the ±50-cent visual meter when a string is locked. The app includes extended-range presets, a custom tuning, reference tone playback, per-string progress, quick string locks, a visual metronome with optional clicks, tap tempo and 1–12 beats per bar, and fourteen common standard-guitar chord shapes.

## Analyze local audio

Open **Chords** and select **Analyze a song**. Choose a mono or stereo file that your browser can decode, up to 10 minutes and 32 MB. Select a timestamp to move the player there. Select **Cancel** to stop the analysis or **Remove** to clear the file and results. The browser does not upload the file or save it in offline storage.

The analyzer estimates major, minor and power chords and low notes at A4 = 440 Hz. Dense arrangements, overtones and short notes can give ambiguous results. It requires Web Audio, module workers and WebAssembly. The tuner can use JavaScript if WebAssembly is unavailable.

## Build and test

The app ships with `intoniva.wasm`. To rebuild it from the shared Android and web sources on Linux, put Blood 0.0.23 on `PATH` and install the pinned Android NDK. From the repository root, run

```sh
export BLOOD_CPU=generic
export BLOOD_CC="$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
export BLOOD_WASM_LD="${BLOOD_CC%/*}/wasm-ld"
(cd blood && blood check && blood lint && blood build intoniva --target wasm32-unknown --release --emit cdylib -o ../web/intoniva.wasm)
node --test web/*.test.mjs
```

The tests run the compiled algorithms on synthetic audio and verify the offline asset list. They use test doubles for browser events, audio decoding, worker messaging and service-worker storage. Check microphone quality, file playback and seeking on a real device.

## Publish updates

Run `node web/sync-pages.mjs` then `node web/sync-pages.mjs --check` from the repository root. Commit the `docs/app/` runtime changes alongside the source. When runtime assets change, increment the version in `web/sw.js` before syncing. The service worker only controls the `/Intoniva/app/` subpath and does not intercept the project homepage or legal/support pages.
