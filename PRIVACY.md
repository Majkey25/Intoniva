# Privacy

## Android

Intoniva works offline. The tuner analyses microphone samples in memory and
discards them. Importing a song uses a temporary copy in the private app
cache. Playback and reanalysis can keep that copy while the song is loaded.
Interrupted cleanup can leave copies until startup or cache cleanup. The
original file stays unchanged. Intoniva does not upload audio.

The app has no account system, ads, analytics, tracking, telemetry, remote
crash reporting or Internet permission. Preferences, favorites, custom
tunings and trainer scores stay in Android application storage on the device.
Optional Auto-scroll uses a gesture-only Accessibility service after an
explicit disclosure and does not read screen content.

## Web

The [web tuner](https://majkey25.github.io/Intoniva/app/) requests microphone
access only for live tuning. It uses short buffers in memory. Hiding the
page or switching tools stops capture. No microphone audio or pitch results
are saved or uploaded. The offline cache contains public app files.

Stored tuning preferences consist of a preset, A4 frequency and optional
custom note numbers. New users opt in. Existing preferences are preserved.
Disable the option to erase these keys. Other pages on the same origin can
access this storage. GitHub Pages logs visitor IP addresses for security.

Read the full [English and Czech policies](https://majkey25.github.io/Intoniva/privacy/).
Recheck this statement and the Google Play Data Safety form before every
release that changes permissions or dependencies.
