# Mobile Cam to OBS

A lightweight, **zero-watermark**, low-latency solution to stream an Android phone camera directly into **OBS Studio** on Linux over **USB (ADB auto-tunnel)** or **Wi-Fi (LAN auto-discovery & manual IP)**.

## Components

- **`obs-plugin/`** — Native pure-C11 OBS Studio input source plugin (`mobile-cam-to-obs.so`) targeting Linux (including Flatpak `com.obsproject.Studio` 33.x). Decodes H.264, H.265/HEVC, and MJPEG using FFmpeg with low-delay settings, outputs optional 48 kHz PCM16 audio, and exposes live camera controls directly inside OBS Source Properties.
- **`android-app/`** — Native Kotlin Android application (`Camera2` + hardware `MediaCodec` H.264/H.265 encoder + optional `AudioRecord` + `ForegroundService` with screen-dim blackout mode for long classes).
- **`protocol/PROTOCOL.md`** — Binary wire protocol (`MCAM` v1) shared by both sides.
- **`scripts/mock_phone_sender.py`** — Local FFmpeg-based test sender implementing `MCAM` v1 for verifying the OBS plugin without a phone attached.

## Features

- **Zero watermarks, zero subscriptions, zero ads**
- **USB via ADB daemon (`127.0.0.1:5037`)** — Automatic device enumeration & tunneling (no manual `adb forward` needed)
- **Wi-Fi LAN Auto-Discovery** — UDP beacon on port `47471` + manual `IP:Port` fallback
- **Codecs:** H.264 (Annex-B), H.265 / HEVC (Annex-B), and MJPEG
- **Resolutions & FPS:** `854x480`, `1280x720`, `1920x1080`, `2560x1440`, `3840x2160` at `25`, `30`, or `60` fps
- **Live Camera Controls from OBS:** Lens selection, bitrate, anti-banding (`50Hz` / `60Hz` / `Auto` / `Off`), EV exposure compensation, AE/AF lock, tap/trigger autofocus, white balance, zoom (`1.0x–5.0x`), torch LED, rotation (`0°/90°/180°/270°`), mirror flip, color range, keyframe request, optional mic audio
- **Long-Session Reliability:** Foreground service, `PARTIAL_WAKE_LOCK`, `WifiLock`, double-tap screen blackout overlay, ping/pong keepalive & auto-reconnect

## Quick Start

### 1. OBS Plugin (Linux)

```bash
cd obs-plugin
make
./install.sh
```

The installer detects and installs into both:
- Flatpak OBS: `~/.var/app/com.obsproject.Studio/config/obs-studio/plugins/mobile-cam-to-obs/`
- Native OBS: `~/.config/obs-studio/plugins/mobile-cam-to-obs/`

Restart OBS Studio, click **Sources → `+` → Mobile Cam to OBS**.

### 2. Android App

Install `MobileCamToOBS-v1.0.0.apk` from Releases (or build with `./gradlew assembleRelease`), grant Camera (and optional Microphone/Notification) permissions, and tap **Start Server**.

- **USB:** Enable *USB Debugging*, plug into Linux, select **USB (ADB Auto)** in OBS.
- **Wi-Fi:** Connect both devices to the same network, select **Wi-Fi (Auto-Discovered)** or enter the phone's `IP:47470` shown at the top of the app.

### 3. Testing Without a Phone

```bash
python3 scripts/mock_phone_sender.py
```

Then in OBS choose **Wi-Fi (Manual IP)** → `127.0.0.1:47470` (or **Wi-Fi (Auto-Discovered)**).

## License

MIT
