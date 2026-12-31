# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 33 files · ~30,524 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 34 file(s) not represented in the graph (top: .xml 25, (none) 3, .properties 2)
- WARNING: 34 of 82 files seen (41%) have no supported extractor and are missing from this graph entirely. It may look complete while representing only part of the codebase.

## Summary
- 663 nodes · 1343 edges · 33 communities (22 shown, 11 thin omitted)
- Extraction: 96% EXTRACTED · 4% INFERRED · 0% AMBIGUOUS · INFERRED: 50 edges (avg confidence: 0.86)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `02b8a15e`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- transport.c
- MainActivity
- CameraController
- PowerPolicy
- protocol.h
- StreamServer.kt
- StreamProtocol
- mobile-cam-source.c
- FramingOverlayView.kt
- mock_phone_sender.py
- mcam_config
- PreviewTransform
- OnSeekBarChangeListener
- test_protocol_and_decoder.c
- generate_app_icons.py
- install.sh
- decoder.c
- CameraForegroundService
- تحقیق UI/UX و نقشه بازطراحی اپلیکیشن Mobile Cam to OBS
- mcam_worker_thread
- Control JSON Messages
- Mobile Cam to OBS
- mcam_pkt_type
- RulerSliderView.kt
- mcam_decoded_frame
- mcam_wifi_discover_devices

## God Nodes (most connected - your core abstractions)
1. `MainActivity` - 72 edges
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
- `۵. نقشه راه مرحله‌بندی‌شده برای پچ‌های بعدی` --references--> `RulerSliderView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/RulerSliderView.kt
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `MainActivity`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/MainActivity.kt
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `RulerSliderView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/RulerSliderView.kt
- `ث) انتخاب فناوری پیاده‌سازی در اندروید` --references--> `FramingOverlayView`  [INFERRED]
  docs/UI_REDESIGN_RESEARCH.md → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/ui/FramingOverlayView.kt
- `mock_server_thread()` --calls--> `mcam_send_packet()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/transport.c

## Import Cycles
- None detected.

## Communities (33 total, 11 thin omitted)

### Community 0 - "transport.c"
Cohesion: 0.18
Nodes (11): open_connection(), adb_expect_okay(), adb_send_cmd(), json_escape(), mcam_adb_connect_tcp(), mcam_adb_ensure_server(), mcam_adb_list_devices(), mcam_tcp_connect() (+3 more)

### Community 1 - "MainActivity"
Cohesion: 0.05
Nodes (8): MainActivity, ActiveRuler, EV, NONE, ZOOM, SimpleOnGestureListener, SimpleOnGestureListener, SurfaceTextureListener

### Community 2 - "CameraController"
Cohesion: 0.09
Nodes (4): CameraController, StateCallback, StateCallback, StreamProtocol

### Community 3 - "PowerPolicy"
Cohesion: 0.09
Nodes (8): AudioStreamer, PowerPolicy, ThermalDecision, ThermalTier, MODERATE, NONE, SEVERE, PowerPolicyTest

### Community 4 - "protocol.h"
Cohesion: 0.14
Nodes (14): mcam_decoder, mcam_pix_fmt, MCAM_PIX_I420, MCAM_PIX_NV12, mcam_header_t, mcam_pack_header(), mcam_pkt_type_t, mcam_unpack_header() (+6 more)

### Community 6 - "StreamProtocol"
Cohesion: 0.08
Nodes (11): StreamServer, OutPacket, CameraConfig, ControlCommand, Autofocus, Configure, Keyframe, Unknown (+3 more)

### Community 7 - "mobile-cam-source.c"
Cohesion: 0.10
Nodes (26): apply_settings(), mcam_config_equal(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_get_properties(), mcam_hide(), mcam_show() (+18 more)

### Community 8 - "FramingOverlayView.kt"
Cohesion: 0.14
Nodes (7): FramingOverlayView, TallyState, ALERT, IDLE, LIVE, WAITING, ث) انتخاب فناوری پیاده‌سازی در اندروید

### Community 9 - "mock_phone_sender.py"
Cohesion: 0.16
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 10 - "mcam_config"
Cohesion: 0.10
Nodes (20): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+12 more)

### Community 11 - "PreviewTransform"
Cohesion: 0.16
Nodes (3): PreviewTransform, TransformParams, PreviewTransformTest

### Community 13 - "test_protocol_and_decoder.c"
Cohesion: 0.18
Nodes (6): mcam_close_fd(), generate_h264_stream(), main(), mock_server_thread(), test_plane_rotation_and_mirror_pixels(), test_tcp_and_decoder()

### Community 14 - "generate_app_icons.py"
Cohesion: 0.33
Nodes (3): main(), make_adaptive_fg(), make_round_icon()

### Community 20 - "decoder.c"
Cohesion: 0.15
Nodes (18): close_codec(), detect_bt709(), ensure_codec(), ensure_conv_buffer(), ensure_frame_buf(), fill_out_from_avframe(), free_buffers(), mcam_decoded_frame_t (+10 more)

### Community 21 - "CameraForegroundService"
Cohesion: 0.07
Nodes (4): CameraForegroundService, LocalBinder, StatusListener, LanDiscovery

### Community 22 - "تحقیق UI/UX و نقشه بازطراحی اپلیکیشن Mobile Cam to OBS"
Cohesion: 0.14
Nodes (13): الف) پالت رنگی و تایپوگرافی, انتخاب پیشنهادی برای Mobile Cam to OBS: **«Hybrid Cinema Glass HUD»**, ب) ابزارهای کمکی مخصوص مدرس و استریمر, ت) ارتقای حالت OLED Blackout (ضد سوختگی پیکسل), تحقیق UI/UX و نقشه بازطراحی اپلیکیشن Mobile Cam to OBS, جزئیات هر سطح, پ) بازخورد لمسی (Haptics) و ایمنی در برابر لمس تصادفی, ۱. تحلیل انتقادی وضعیت فعلی UI (`v1.0.0`) (+5 more)

### Community 23 - "mcam_worker_thread"
Cohesion: 0.36
Nodes (9): mcam_worker_thread(), send_config_command(), sleep_interruptible(), mcam_config_t, mcam_format_config_json(), mcam_now_ms(), mcam_now_us(), mcam_send_packet() (+1 more)

### Community 24 - "Control JSON Messages"
Cohesion: 0.17
Nodes (11): Control JSON Messages, Flags (`uint16`), Keepalive & Reconnect, MCAM Wire Protocol v1 (`Mobile Cam to OBS`), OBS → Phone: `configure`, OBS → Phone: `keyframe` & `autofocus`, Packet Framing, Packet Types (+3 more)

### Community 25 - "Mobile Cam to OBS"
Cohesion: 0.22
Nodes (8): 1. OBS Plugin (Linux), 2. Android App, 3. Testing Without a Phone, Components, Features, License, Mobile Cam to OBS, Quick Start

### Community 26 - "mcam_pkt_type"
Cohesion: 0.12
Nodes (15): mcam_header, flags, magic, payload_len, pts_us, type, version, mcam_pkt_type (+7 more)

### Community 29 - "mcam_decoded_frame"
Cohesion: 0.25
Nodes (8): mcam_decoded_frame, data, format, full_range, height, is_bt709, linesize, width

### Community 30 - "mcam_wifi_discover_devices"
Cohesion: 0.48
Nodes (7): handle_control_json(), find_json_key_value(), mcam_json_get_double(), mcam_json_get_int(), mcam_json_get_string(), mcam_wifi_discover_devices(), test_protocol_roundtrip()

## Knowledge Gaps
- **60 isolated node(s):** `NONE`, `EV`, `ZOOM`, `IDLE`, `WAITING` (+55 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 198 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **11 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `CameraForegroundService` connect `CameraForegroundService` to `MainActivity`, `CameraController`, `PowerPolicy`, `StreamProtocol`, `MainActivity.kt`?**
  _High betweenness centrality (0.225) - this node is a cross-community bridge._
- **What connects `NONE`, `EV`, `ZOOM` to the rest of the system?**
  _60 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `MainActivity` be split into smaller, more focused modules?**
  _Cohesion score 0.05444596443228454 - nodes in this community are weakly interconnected._
- **Why does `StreamProtocol` connect `CameraController` to `MainActivity`, `PowerPolicy`, `StreamServer.kt`, `StreamProtocol`, `MainActivity.kt`, `CameraForegroundService`?**
  _High betweenness centrality (0.203) - this node is a cross-community bridge._
- **Should `CameraController` be split into smaller, more focused modules?**
  _Cohesion score 0.08701298701298701 - nodes in this community are weakly interconnected._
- **Why does `StreamServer` connect `StreamProtocol` to `StreamServer.kt`, `mock_phone_sender.py`, `CameraForegroundService`?**
  _High betweenness centrality (0.174) - this node is a cross-community bridge._
- **Should `PowerPolicy` be split into smaller, more focused modules?**
  _Cohesion score 0.09047619047619047 - nodes in this community are weakly interconnected._