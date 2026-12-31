# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 33 files · ~29,241 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 34 file(s) not represented in the graph (top: .xml 25, (none) 3, .properties 2)
- WARNING: 34 of 82 files seen (41%) have no supported extractor and are missing from this graph entirely. It may look complete while representing only part of the codebase.

## Summary
- 646 nodes · 1305 edges · 34 communities (21 shown, 13 thin omitted)
- Extraction: 96% EXTRACTED · 4% INFERRED · 0% AMBIGUOUS · INFERRED: 50 edges (avg confidence: 0.86)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `dcea9092`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- transport.c
- MainActivity
- CameraController
- CameraForegroundService
- protocol.h
- StreamServer.kt
- StreamProtocol
- mobile-cam-source.c
- RulerSliderView.kt
- mock_phone_sender.py
- mcam_config
- PreviewTransform
- OnSeekBarChangeListener
- test_protocol_and_decoder.c
- generate_app_icons.py
- install.sh
- decoder.c
- CameraForegroundService.kt
- on_refresh_devices
- mcam_worker_thread
- Control JSON Messages
- Mobile Cam to OBS
- mcam_pkt_type
- mcam_header
- mcam_conn_type

## God Nodes (most connected - your core abstractions)
1. `MainActivity` - 65 edges
2. `CameraController` - 44 edges
3. `CameraForegroundService` - 37 edges
4. `StreamProtocol` - 34 edges
5. `mcam_config` - 20 edges
6. `mcam_worker_thread()` - 16 edges
7. `VideoEncoder` - 14 edges
8. `StreamServer` - 13 edges
9. `PowerPolicy` - 12 edges
10. `mcam_decoder_decode()` - 12 edges

## Surprising Connections (you probably didn't know these)
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `MainActivity`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/MainActivity.kt
- `۵. نقشه راه مرحله‌بندی‌شده برای پچ‌های بعدی` --references--> `RulerSliderView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/RulerSliderView.kt
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `FramingOverlayView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/FramingOverlayView.kt
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `RulerSliderView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/RulerSliderView.kt
- `mcam_worker_thread()` --calls--> `mcam_decoder_create()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c

## Import Cycles
- None detected.

## Communities (34 total, 13 thin omitted)

### Community 0 - "transport.c"
Cohesion: 0.17
Nodes (15): handle_control_json(), open_connection(), adb_expect_okay(), adb_send_cmd(), find_json_key_value(), mcam_adb_connect_tcp(), mcam_adb_ensure_server(), mcam_adb_list_devices() (+7 more)

### Community 1 - "MainActivity"
Cohesion: 0.08
Nodes (8): MainActivity, ActiveRuler, EV, NONE, ZOOM, SimpleOnGestureListener, SimpleOnGestureListener, SurfaceTextureListener

### Community 2 - "CameraController"
Cohesion: 0.09
Nodes (3): CameraController, StateCallback, StateCallback

### Community 3 - "CameraForegroundService"
Cohesion: 0.06
Nodes (11): AudioStreamer, CameraForegroundService, StatusListener, LanDiscovery, PowerPolicy, ThermalDecision, ThermalTier, MODERATE (+3 more)

### Community 4 - "protocol.h"
Cohesion: 0.18
Nodes (11): mcam_decoder, mcam_pix_fmt, MCAM_PIX_I420, MCAM_PIX_NV12, mcam_header_t, mcam_pack_header(), mcam_pkt_type_t, mcam_unpack_header() (+3 more)

### Community 6 - "StreamProtocol"
Cohesion: 0.07
Nodes (12): StreamServer, OutPacket, StreamProtocol, CameraConfig, ControlCommand, Autofocus, Configure, Keyframe (+4 more)

### Community 7 - "mobile-cam-source.c"
Cohesion: 0.21
Nodes (13): apply_settings(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_hide(), mcam_show(), mcam_update(), on_toggle_active() (+5 more)

### Community 8 - "RulerSliderView.kt"
Cohesion: 0.06
Nodes (21): FramingOverlayView, TallyState, ALERT, IDLE, LIVE, WAITING, RulerSliderView, الف) پالت رنگی و تایپوگرافی (+13 more)

### Community 9 - "mock_phone_sender.py"
Cohesion: 0.17
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 10 - "mcam_config"
Cohesion: 0.10
Nodes (20): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+12 more)

### Community 11 - "PreviewTransform"
Cohesion: 0.17
Nodes (3): PreviewTransform, TransformParams, PreviewTransformTest

### Community 13 - "test_protocol_and_decoder.c"
Cohesion: 0.16
Nodes (5): mcam_close_fd(), generate_h264_stream(), main(), test_plane_rotation_and_mirror_pixels(), test_tcp_and_decoder()

### Community 14 - "generate_app_icons.py"
Cohesion: 0.33
Nodes (3): main(), make_adaptive_fg(), make_round_icon()

### Community 20 - "decoder.c"
Cohesion: 0.11
Nodes (25): close_codec(), detect_bt709(), ensure_codec(), ensure_conv_buffer(), ensure_frame_buf(), fill_out_from_avframe(), free_buffers(), mcam_decoded_frame (+17 more)

### Community 22 - "on_refresh_devices"
Cohesion: 0.20
Nodes (12): mcam_get_properties(), on_conn_type_modified(), on_refresh_devices(), on_request_kf(), on_trigger_af(), populate_device_list(), mcam_conn_type_t, mcam_device_info (+4 more)

### Community 23 - "mcam_worker_thread"
Cohesion: 0.22
Nodes (13): mcam_decoder_reset(), mcam_worker_thread(), send_config_command(), sleep_interruptible(), mcam_config_t, json_escape(), mcam_format_config_json(), mcam_now_ms() (+5 more)

### Community 24 - "Control JSON Messages"
Cohesion: 0.17
Nodes (11): Control JSON Messages, Flags (`uint16`), Keepalive & Reconnect, MCAM Wire Protocol v1 (`Mobile Cam to OBS`), OBS → Phone: `configure`, OBS → Phone: `keyframe` & `autofocus`, Packet Framing, Packet Types (+3 more)

### Community 25 - "Mobile Cam to OBS"
Cohesion: 0.22
Nodes (8): 1. OBS Plugin (Linux), 2. Android App, 3. Testing Without a Phone, Components, Features, License, Mobile Cam to OBS, Quick Start

### Community 26 - "mcam_pkt_type"
Cohesion: 0.25
Nodes (8): mcam_pkt_type, MCAM_PKT_AUDIO_PCM16, MCAM_PKT_CONTROL_JSON, MCAM_PKT_PING, MCAM_PKT_PONG, MCAM_PKT_VIDEO_H264, MCAM_PKT_VIDEO_HEVC, MCAM_PKT_VIDEO_MJPEG

### Community 27 - "mcam_header"
Cohesion: 0.29
Nodes (7): mcam_header, flags, magic, payload_len, pts_us, type, version

### Community 30 - "mcam_conn_type"
Cohesion: 0.50
Nodes (4): mcam_conn_type, MCAM_CONN_USB_ADB, MCAM_CONN_WIFI_AUTO, MCAM_CONN_WIFI_MANUAL

## Knowledge Gaps
- **60 isolated node(s):** `NONE`, `EV`, `ZOOM`, `NONE`, `MODERATE` (+55 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 191 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **13 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `CameraForegroundService` connect `CameraForegroundService` to `MainActivity`, `CameraController`, `StreamProtocol`, `MainActivity.kt`, `CameraForegroundService.kt`, `Intent`?**
  _High betweenness centrality (0.225) - this node is a cross-community bridge._
- **What connects `NONE`, `EV`, `ZOOM` to the rest of the system?**
  _60 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `MainActivity` be split into smaller, more focused modules?**
  _Cohesion score 0.07688828584350972 - nodes in this community are weakly interconnected._
- **Why does `StreamProtocol` connect `StreamProtocol` to `MainActivity`, `CameraController`, `CameraForegroundService`, `StreamServer.kt`, `PreviewTransform`, `MainActivity.kt`, `CameraForegroundService.kt`?**
  _High betweenness centrality (0.206) - this node is a cross-community bridge._
- **Should `CameraController` be split into smaller, more focused modules?**
  _Cohesion score 0.08686868686868687 - nodes in this community are weakly interconnected._
- **Why does `StreamServer` connect `StreamProtocol` to `CameraForegroundService`, `StreamServer.kt`, `test_protocol_and_decoder.c`?**
  _High betweenness centrality (0.175) - this node is a cross-community bridge._
- **Should `CameraForegroundService` be split into smaller, more focused modules?**
  _Cohesion score 0.05920745920745921 - nodes in this community are weakly interconnected._