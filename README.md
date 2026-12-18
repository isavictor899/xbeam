# X Beam

Fast phone ⇄ laptop file sharing over Wi-Fi or the phone's own hotspot. No cable, no internet, no data bundle, no size limit.

The Android app runs a small server. The laptop needs **no install**: it opens the phone's address in any browser. The phone shows the same cinematic UI inside the app.

## Features

**Speed**
- Zero-copy sending (`FileChannel.transferTo`, which is sendfile on Android), with 4 MB socket buffers
- Uploads are split into 8 MB chunks and sent over 1–8 parallel streams. Each chunk has a CRC-32 check and is written straight into place on the phone.
- Resumable both ways. A dropped upload picks up where it stopped, even after an app restart. Downloads support HTTP ranges, so the browser can resume them.
- Wi-Fi high-performance and low-latency locks plus a CPU wake lock are held only while bytes are moving
- A private **X Beam hotspot** (LocalOnlyHotspot) with a Wi-Fi QR code gives a direct phone ⇄ laptop link with no router hop
- A link speed test, plus a warning when you're on 2.4 GHz

**Features**
- Stream movies from the phone in the laptop browser without copying them, with seeking. Progress is synced, so they show up in **Continue Watching**.
- Up Next, Top Charts (most played), Featured Collections, Photos, Search
- Drag and drop files *and folders* anywhere on the page. Folder structure is kept.
- Auto-sort on the phone: `Movies/X Beam`, `Pictures/X Beam`, `Music/X Beam`, `Download/X Beam`
- Phone → laptop outbox: pick files or folders in the app, or **Share → X Beam to laptop** from any app
- Two-way clipboard sync
- Pairing by PIN (rotates after each pairing), trusted-device list with revoke
- Live speed graph, ETA, progress rings, transfer dock, history and lifetime stats
- Quick Settings tile, foreground notification with live progress, haptic buzz on receive

**Look**: dark-first, Apple TV-style glass in Enora Labs colours (obsidian `#0b0d0a` with lime `#c8ff00`), Inter. The page glow is tinted from the current artwork.

## Project layout

```
lib/                                         Flutter UI for the phone (native rendering)
android/app/src/main/java/app/beam/core/     Pure-Java engine (no Android imports): HTTP server, API, uploads, events, stats
android/app/src/main/java/app/beam/android/  Android layer: service, MediaStore/SAF, hotspot, QR, Flutter bridge, share sheet, tile
android/app/src/main/assets/web/             Laptop web UI (vanilla ES modules, no build step), served by the phone
devtest/                                     Desktop harness, API tests, benchmarks
```

The phone UI (Flutter) and the laptop UI (browser) talk to the same local HTTP API, so every
feature works the same on both sides.

## Build the app

1. Install Flutter (stable) and Android Studio.
2. In the repo folder, run `flutter create --org app.beam --project-name xbeam --platforms=android .` once. This only adds Flutter's generated files and never overwrites the project's own.
3. Run `flutter run` with the phone plugged in, or `flutter build apk --release`.

Every push to `main` also builds the APK on GitHub Actions and publishes it at
https://github.com/isavictor899/xbeam/releases/latest/download/xbeam.apk

## Use it

1. Open X Beam on the phone and go to **Connect**.
2. Put the laptop on the same Wi-Fi, or tap **Start X Beam hotspot** and join it.
3. In the laptop's browser, open the address shown (for example `http://192.168.43.1:8080`) and enter the PIN.

## Run the UI without a phone

```bash
mkdir -p devtest/out /tmp/beamroot/media
javac --release 11 -d devtest/out android/app/src/main/java/app/beam/core/*.java devtest/src/DevMain.java
java -cp devtest/out DevMain /tmp/beamroot android/app/src/main/assets/web dev-owner
# laptop view: http://127.0.0.1:8080 (PIN printed in the console)
# phone view:  http://127.0.0.1:8080/?devhost=1&owner=dev-owner
node devtest/apitest.mjs   # end-to-end API checks (server must be running)
```

## Notes

- The laptop page is plain `http://`. Browsers only allow the File System Access API on secure origins, so phone → laptop downloads use the browser's normal single-stream download. That download is already resumable and fills a Wi-Fi link. Parallel "turbo" downloads switch on automatically where the API exists.
- Android picks the band for its private hotspot, and many phones choose 2.4 GHz. The app shows the band. For top speed, use your normal hotspot set to 5 GHz, or a 5 GHz router.
- Android 15 limits data-sync foreground services to 6 h/day. X Beam stops cleanly when it hits the limit.
- Files shared from other apps stay available while X Beam is running. Files picked inside X Beam are remembered across restarts.
