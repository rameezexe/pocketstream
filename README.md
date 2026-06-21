# 📡 PocketStream

Stream your **phone's files to a locked-down PC** over the LAN / your phone's hotspot —
**nothing to install on the PC**, it just opens a link in the browser.

- Native formats (mp4/webm) → instant seek via HTTP range.
- `.mkv` / `.avi` / etc. → remuxed to fragmented MP4 by **ffmpeg on the fly** so they
  play inline in any browser. Streams copy the video/audio when codecs are already
  browser-friendly (fast), and only transcode the parts that aren't.
- Browse folders, play, or download. Optional PIN.
- Zero npm dependencies — just Node built-ins.

## Run it on your phone (Termux)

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

## Run it on a PC (testing)
```sh
node server.js "C:\path\to\folder"     # Windows
node server.js ~/Videos                # mac/linux
```
ffmpeg must be on PATH for mkv/avi streaming; without it those files are download-only.

## Notes / known limits (MVP)
- **AP isolation**: some hotspots block device-to-device traffic. If the PC can't reach
  the link at all, that's why — there's no app-side fix, only a different network.
- **Transcoded seek is coarse**: dragging the bar restarts ffmpeg from that timestamp
  (snaps to the nearest keyframe). Native mp4/webm seek is frame-accurate.
- **Security**: anyone on the same hotspot can reach it. Use `PIN=` and don't run it on
  untrusted Wi-Fi.
- HEVC/AC3-heavy files will transcode (CPU-heavy on a phone) — fine for h264+aac, which
  is most web-sourced video.

## Roadmap to a real product
- Native Android APK (Kotlin + Ktor) wrapping this same web UI — one tap, no Termux.
- HLS output + subtitle track passthrough.
- QR pairing for phone↔phone; resumable downloads.
