# PocketStream — native Android app

A one-tap APK so end users don't need Termux. It runs the same idea as the Node
prototype: an embedded HTTP server (`StreamServer`, NanoHTTPD) serves a polished web
player (`app/src/main/assets/index.html`) so a locked-down PC streams in its browser
with nothing installed.

Status: **working and signed (v0.4).** The native app is a Jetpack Compose / Material 3
UI with a guided flow (grant access → pick folder → go live), quick folder shortcuts, a
built-in folder browser (reaches any folder — no SAF restrictions), a short **6-digit
access code**, a copyable link and a scannable QR code. The web player is a full
redesign: thumbnail grid, search, format badges, an overlay video player and image
viewer, plus shareable `?play=<file>` deep links. Native mp4/webm playback, image
viewing, downloads, HTTP-range seeking, PIN/token auth, brute-force lockout, DNS-rebind
host check, a foreground service, and **inline `.mkv`/`.avi` streaming** (bundled FFmpeg
remux, with graceful download fallback for codecs it can't remux) are all verified on
Android 15 — the emulator run exercised the native UI, web UI, and every server route
including mkv→mp4 streaming end-to-end.

## What's here
```
android/
  settings.gradle.kts, build.gradle.kts      Gradle config (AGP 8.5.2, Kotlin 2.0.0)
  gradle.properties                           AndroidX + packaging flags
  gradlew + gradle/wrapper/                   pinned Gradle 8.9 wrapper
  local.properties                            sdk.dir (machine-specific, git-ignored)
  keystore/  + keystore.properties            release signing (git-ignored — keep safe!)
  app/src/main/AndroidManifest.xml            permissions, launcher, foreground service
  app/src/main/res/                           Compose theme, colors, adaptive launcher icon
  app/src/main/assets/index.html              redesigned web player (grid, search, player, ?play deep links)
  app/src/main/java/com/pocketstream/app/
      MainActivity.kt                         Compose UI: guided flow, QR, quick folders, token, permissions
      StreamService.kt                        foreground service hosting the server
      StreamServer.kt                         NanoHTTPD: auth + list/raw(range)/info/stream
```

## Build it (command line — no Android Studio needed)
The toolchain is the Android command-line SDK + JDK 17. From `android/`:
```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew :app:assembleRelease      # signed release APK
./gradlew :app:assembleDebug        # debuggable build
```
Outputs:
```
app/build/outputs/apk/release/app-release.apk   <- the one you hand out
app/build/outputs/apk/debug/app-debug.apk
```
(Or `./build-release.sh` which just sets JAVA_HOME and runs the release build.)

## Signing / keystore
Release builds are signed with `keystore/pocketstream-release.jks`, configured via
`keystore.properties` (both git-ignored). **Keep these safe and back them up** — the
same keystore is required to ship any future update to people who already installed
the app; lose it and they'd have to uninstall + reinstall a re-keyed build.

## Install / distribute (sideload)
1. Send `app-release.apk` to the user (link, USB, email, etc.).
2. On their phone: open it → Android asks to "allow installing unknown apps" from that
   source → allow → Install.
3. First run: grant **All files access**, pick a folder (a quick-pick chip or **Browse
   all folders** — the built-in browser reaches any folder, unlike the system picker),
   then tap **Start sharing**. The screen shows a short **6-digit access code**, the
   `http://<ip>:8080/?t=<code>` link, and a QR code.
4. On the other device (same hotspot/Wi-Fi): open the link, or go to `http://<ip>:8080`
   and type the code. Anyone on the Wi-Fi without it is blocked.

## mkv/avi inline streaming (bundled ffmpeg)
`.mkv`/`.avi` with **H.264 video** stream inline: the app execs bundled `libffmpeg.so` /
`libffprobe.so` (FFmpeg 8.1.1, arm64-v8a) to remux to fragmented MP4 on the fly, and
re-encodes audio to AAC when needed (e.g. AC3 movie tracks). Files it can't remux (HEVC,
MPEG-4/DivX, …) fall back to download — the web UI detects this via `/api/info`'s
`streamable` flag and `/stream` returns `415`.

- Binaries live in `app/src/main/jniLibs/arm64-v8a/`. `useLegacyPackaging` + a
  `keepDebugSymbols` rule make the installer extract them into an executable dir, and
  `StreamService.resolveFfmpeg()` picks them up (`/api/meta` → `ffmpeg:true`).
- It's an **LGPL-2.1** build (`--disable-gpl --disable-nonfree`, no libx264), from
  github.com/hzw1199/Android-FFmpeg-Prebuilt. The binaries need API 28+ (Android 9); on
  older devices mkv/avi gracefully fall back to download.
- LGPL note: keep FFmpeg's attribution/source link available when distributing. To swap
  in your own build (e.g. a GPL one with libx264 for full transcoding), replace the two
  `lib*.so` files and rebuild.

## Reference: the source of truth
The debugged behaviour lives in the Node prototype one folder up: `../server.js`
(routes, range handling, ffmpeg arg selection, codec probe). `StreamServer.kt` ports it.

## Roadmap
- Full transcoding (HEVC, DivX/XviD) via a GPL ffmpeg build with libx264.
- HLS output + subtitle passthrough.
- Optional SAF-only mode (no All-Files-Access) for a softer permission story.
