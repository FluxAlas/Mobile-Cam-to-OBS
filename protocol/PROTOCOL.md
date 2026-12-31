# MCAM Wire Protocol v1 (`Mobile Cam to OBS`)

Both `obs-plugin/src/protocol.h` and `android-app/.../protocol/StreamProtocol.kt` implement this specification identically.

## Transport

- **Stream Socket:** Single TCP connection on port **`47470`** (`TCP_NODELAY = 1`).
  - **USB Mode (ADB Auto):** OBS plugin connects directly to the host ADB daemon on `127.0.0.1:5037`, lists devices via `host:devices`, and opens a tunneled TCP stream to the phone server via `host:transport:<serial>` followed by `tcp:47470`.
  - **Wi-Fi Mode:** Direct TCP connection to the phone's LAN IP and configured port (default `47470`).
- **LAN Auto-Discovery:** Phone broadcasts a UDP JSON beacon every 2 seconds on port **`47471`** to `255.255.255.255`:
  ```json
  {
    "app": "MobileCamToOBS",
    "ver": 1,
    "name": "Pixel 8",
    "port": 47470,
    "cameras": ["back", "front"]
  }
  ```

## Packet Framing

Every message starts with a **20-byte Big-Endian header**, followed by `payload_len` bytes of payload:

| Offset | Size | Field | Type | Description |
|--------|------|-------|------|-------------|
| 0 | 4 | `magic` | `uint32` | `0x4D43414D` (`"MCAM"`) |
| 4 | 1 | `version` | `uint8` | Protocol version (`1`) |
| 5 | 1 | `type` | `uint8` | Packet type ID |
| 6 | 2 | `flags` | `uint16` | Bitfield flags |
| 8 | 4 | `payload_len` | `uint32` | Payload byte length (max `8 * 1024 * 1024`) |
| 12 | 8 | `pts_us` | `uint64` | Monotonic presentation timestamp in microseconds |

### Packet Types

| Value | Name | Direction | Description |
|-------|------|-----------|-------------|
| `0x01` | `MCAM_PKT_VIDEO_H264` | Phone → OBS | Annex-B H.264 NAL units (SPS/PPS prepended to keyframes) |
| `0x02` | `MCAM_PKT_VIDEO_HEVC` | Phone → OBS | Annex-B H.265/HEVC NAL units (VPS/SPS/PPS prepended to keyframes) |
| `0x03` | `MCAM_PKT_VIDEO_MJPEG` | Phone → OBS | Complete single JPEG frame |
| `0x10` | `MCAM_PKT_AUDIO_PCM16` | Phone → OBS | Signed 16-bit LE PCM audio, 48000 Hz (`flags & 0x03` = channels `1` or `2`) |
| `0x20` | `MCAM_PKT_CONTROL_JSON` | Bidirectional | UTF-8 JSON command, hello, or stats object |
| `0x30` | `MCAM_PKT_PING` | Bidirectional | Keepalive ping (empty payload) |
| `0x31` | `MCAM_PKT_PONG` | Bidirectional | Keepalive response (empty payload) |

### Flags (`uint16`)

- `0x0001` (`MCAM_FLAG_KEYFRAME`): Video packet contains an IDR / keyframe.
- `0x0002` (`MCAM_FLAG_CODEC_CONFIG`): Video packet contains codec config data (SPS/PPS/VPS).
- `0x0004` (`MCAM_FLAG_MIRRORED`): Video frame is already horizontally mirrored.
- `0x0018` (`MCAM_FLAG_ROT_MASK`, shift `3`): Clockwise stream rotation applied on the OBS host (`0 = 0°`, `1 = 90°`, `2 = 180°`, `3 = 270°`), keeping the Android `Camera2 → MediaCodec` path strictly zero-copy without phone GPU shaders.
- For `MCAM_PKT_AUDIO_PCM16`, bits `0..1` (`flags & 0x0003`) encode channel count (`1` = mono, `2` = stereo; defaults to `1` if `0`).

## Control JSON Messages

### OBS → Phone: `configure`
```json
{
  "cmd": "configure",
  "camera": "back",
  "width": 1920,
  "height": 1080,
  "fps": 30,
  "bitrate_kbps": 8000,
  "codec": "h264",
  "audio": false,
  "audio_rate": 48000,
  "audio_channels": 1,
  "antibanding": "50hz",
  "ae_lock": false,
  "af_lock": false,
  "ev": 0,
  "wb": "auto",
  "zoom": 1.0,
  "torch": false,
  "rotation": 0,
  "mirror": false
}
```
- Optional field: `"landscape_lock": true | false`. When OBS Orientation Lock is set to **Follow Phone (default)**, this key is omitted so the phone's own lock toggle is preserved across reconnects and unrelated OBS setting changes.

### OBS → Phone: `keyframe` & `autofocus`
```json
{"cmd": "keyframe"}
{"cmd": "autofocus"}
```

### Phone → OBS: `hello`
```json
{
  "type": "hello",
  "ver": 1,
  "model": "Google Pixel 8",
  "cameras": ["0:back", "1:front"],
  "battery": 84,
  "temp_c": 34.5
}
```

### Phone → OBS: `stats`
```json
{
  "type": "stats",
  "fps": 29.9,
  "bitrate_kbps": 7850,
  "battery": 83,
  "temp_c": 35.1
}
```

## Keepalive & Reconnect

- OBS sends `MCAM_PKT_PING` every `2s` when idle/streaming.
- Phone immediately replies with `MCAM_PKT_PONG`.
- If no packet is received within `6s`, the OBS client closes the socket and reconnects (with `1.5s` backoff when Auto-Reconnect is enabled).
