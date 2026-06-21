# 📡 PocketStream

Stream your **phone's videos and photos to a locked-down PC** over the LAN / your
phone's hotspot — **nothing to install on the PC**, it just opens a link in the browser.

This repo holds two things:

| | What | Where |
|---|---|---|
| ⭐ **The app** | A polished **native Android app** — one tap, no Termux. | [`android/`](android/) → [`README-ANDROID.md`](android/README-ANDROID.md) |
| 🧪 Prototype | The original zero-dependency **Node.js** server it grew from. | [`server.js`](server.js), [`public/`](public/) |

---

## ⭐ The Android app (the real product)

A signed Android APK — install it, open it, tap **Start sharing**. No Termux, no Node,
no command line.

- **Jetpack Compose / Material 3 UI** with a guided flow: grant access → pick a folder → go live.
- **Built-in folder browser** that reaches any folder (no SAF restrictions).
- A short **6-digit access code**, a copyable link, and a **QR code** for instant pairing.
- Redesigned **web player**: thumbnail grid, search, format badges, overlay video/image
  viewer, and shareable `?play=<file>` deep links.
- Native mp4/webm playback with **HTTP-range seeking**, image viewing, downloads.
- **Inline `.mkv` / `.avi` streaming** via a **bundled FFmpeg** that remuxes to MP4 on
  the fly (re-encodes audio when needed), with a graceful download fallback for codecs
  it can't remux.
- PIN/token auth, brute-force lockout, DNS-rebind host check, foreground service.

➡️ **Build & install instructions: [`android/README-ANDROID.md`](android/README-ANDROID.md)**

```sh
cd android
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew :app:assembleRelease   # -> app/build/outputs/apk/release/app-release.apk
```

> The release keystore (`android/keystore/`, `keystore.properties`) is intentionally
> **kept out of this repo**. Without it, release builds fall back to the debug key so the
> project still builds for anyone who clones it.

---

## 🧪 The Node.js prototype (where it started)

The same idea, built first as a zero-dependency Node server you run in **Termux** on the
phone. Kept here because it's the debugged source of truth for the routes, range
handling, and ffmpeg arg selection that `StreamServer.kt` ports.

### Run it on your phone (Termux)
1. Install **Termux** (from F-Droid — the Play Store build is outdated).
2. In Termux:
   ```sh
   pkg update -y && pkg install -y nodejs ffmpeg
   termux-setup-storage        # grants access to /sdcard, tap "Allow"
   ```
3. Copy this folder onto the phone (or recreate `server.js` + `public/index.html`),
   `cd` into it, then:
   ```sh
   node server.js /sdcard/Download
   ```
   It prints the link(s), e.g. `http://192.168.43.1:8080`.
4. On the **locked PC**, connect to the phone's hotspot and open that link in Edge/Chrome.

### Options
```sh
PORT=8080 PIN=1234 node server.js /sdcard          # share all of internal storage, with a PIN
node server.js /sdcard/Movies                       # share just one folder
```

### Run it on a PC (testing)
```sh
node server.js "C:\path\to\folder"     # Windows
node server.js ~/Videos                # mac/linux
```
ffmpeg must be on PATH for mkv/avi streaming; without it those files are download-only.

---

## Notes / known limits
- **AP isolation**: some hotspots block device-to-device traffic. If the PC can't reach
  the link at all, that's why — there's no app-side fix, only a different network.
- **Transcoded seek is coarse**: dragging the bar restarts ffmpeg from that timestamp
  (snaps to the nearest keyframe). Native mp4/webm seek is frame-accurate.
- **Security**: anyone on the same hotspot can reach it. Use the access code / PIN and
  don't run it on untrusted Wi-Fi.
- The bundled FFmpeg is an **LGPL** build — it remuxes H.264 mkv/avi inline; HEVC /
  MPEG-4 (DivX) fall back to download. Swap in a GPL build with libx264 for full
  transcoding.
