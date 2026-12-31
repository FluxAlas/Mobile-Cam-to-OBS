# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 27 files · ~0 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 519 nodes · 1046 edges · 25 communities (20 shown, 5 thin omitted)
- Extraction: 96% EXTRACTED · 4% INFERRED · 0% AMBIGUOUS · INFERRED: 45 edges (avg confidence: 0.85)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- Module 0
- Module 1
- Module 2
- Module 3
- Module 4
- Module 5
- Module 6
- Module 7
- Module 8
- Module 9
- Module 10
- Module 11
- Module 12
- Module 13
- Module 14
- Module 15
- Module 16
- Module 17
- Module 18
- Module 19
- Module 20
- Module 21

## God Nodes (most connected - your core abstractions)
1. `CameraController` - 41 edges
2. `MainActivity` - 33 edges
3. `StreamProtocol` - 33 edges
4. `CameraForegroundService` - 32 edges
5. `mcam_config` - 19 edges
6. `mcam_worker_thread()` - 16 edges
7. `VideoEncoder` - 14 edges
8. `StreamServer` - 13 edges
9. `mcam_decoder_decode()` - 12 edges
10. `PowerPolicy` - 11 edges

## Surprising Connections (you probably didn't know these)
- `mcam_worker_thread()` --calls--> `mcam_decoder_create()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c
- `test_tcp_and_decoder()` --calls--> `mcam_decoder_create()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/decoder.c
- `mcam_worker_thread()` --calls--> `mcam_decoder_destroy()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c
- `test_tcp_and_decoder()` --calls--> `mcam_decoder_destroy()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/decoder.c
- `test_plane_rotation_and_mirror_pixels()` --calls--> `mcam_transform_plane()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/decoder.c

## Import Cycles
- None detected.

## Communities (25 total, 5 thin omitted)

### Community 0 - "Module 0"
Cohesion: 0.06
Nodes (3): MainActivity, SimpleOnGestureListener, SurfaceTextureListener

### Community 1 - "Module 1"
Cohesion: 0.08
Nodes (3): CameraController, StateCallback, StateCallback

### Community 2 - "Module 2"
Cohesion: 0.07
Nodes (5): AudioStreamer, CameraForegroundService, LocalBinder, StatusListener, LanDiscovery

### Community 4 - "Module 4"
Cohesion: 0.09
Nodes (12): StreamServer, OutPacket, StreamProtocol, CameraConfig, ControlCommand, Autofocus, Configure, Keyframe (+4 more)

### Community 5 - "Module 5"
Cohesion: 0.10
Nodes (25): close_codec(), detect_bt709(), ensure_codec(), ensure_conv_buffer(), ensure_frame_buf(), fill_out_from_avframe(), free_buffers(), mcam_decoded_frame (+17 more)

### Community 6 - "Module 6"
Cohesion: 0.13
Nodes (19): apply_settings(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_get_properties(), mcam_hide(), mcam_show(), mcam_update() (+11 more)

### Community 7 - "Module 7"
Cohesion: 0.14
Nodes (7): PowerPolicy, ThermalDecision, ThermalTier, MODERATE, NONE, SEVERE, PowerPolicyTest

### Community 8 - "Module 8"
Cohesion: 0.17
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 9 - "Module 9"
Cohesion: 0.11
Nodes (19): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+11 more)

### Community 10 - "Module 10"
Cohesion: 0.21
Nodes (9): open_connection(), adb_expect_okay(), adb_send_cmd(), mcam_adb_connect_tcp(), mcam_adb_ensure_server(), mcam_adb_list_devices(), mcam_tcp_connect(), read_exact_poll() (+1 more)

### Community 11 - "Module 11"
Cohesion: 0.21
Nodes (3): PreviewTransform, TransformParams, PreviewTransformTest

### Community 12 - "Module 12"
Cohesion: 0.23
Nodes (3): OnSeekBarChangeListener, OnSeekBarChangeListener, OnSeekBarChangeListener

### Community 13 - "Module 13"
Cohesion: 0.20
Nodes (14): mcam_decoder_reset(), mcam_worker_thread(), send_config_command(), sleep_interruptible(), mcam_config_t, mcam_pack_header(), json_escape(), mcam_format_config_json() (+6 more)

### Community 14 - "Module 14"
Cohesion: 0.19
Nodes (5): mcam_close_fd(), generate_h264_stream(), main(), test_plane_rotation_and_mirror_pixels(), test_tcp_and_decoder()

### Community 15 - "Module 15"
Cohesion: 0.17
Nodes (11): mcam_conn_type, MCAM_CONN_USB_ADB, MCAM_CONN_WIFI_AUTO, MCAM_CONN_WIFI_MANUAL, mcam_conn_type_t, mcam_device_info, id, label (+3 more)

### Community 16 - "Module 16"
Cohesion: 0.23
Nodes (8): mcam_decoder, mcam_pix_fmt, MCAM_PIX_I420, MCAM_PIX_NV12, mcam_header_t, mcam_pkt_type_t, mcam_unpack_header(), mcam_recv_packet()

### Community 17 - "Module 17"
Cohesion: 0.25
Nodes (8): mcam_pkt_type, MCAM_PKT_AUDIO_PCM16, MCAM_PKT_CONTROL_JSON, MCAM_PKT_PING, MCAM_PKT_PONG, MCAM_PKT_VIDEO_H264, MCAM_PKT_VIDEO_HEVC, MCAM_PKT_VIDEO_MJPEG

### Community 18 - "Module 18"
Cohesion: 0.39
Nodes (3): main(), make_adaptive_fg(), make_round_icon()

### Community 19 - "Module 19"
Cohesion: 0.48
Nodes (7): handle_control_json(), find_json_key_value(), mcam_json_get_double(), mcam_json_get_int(), mcam_json_get_string(), mcam_wifi_discover_devices(), test_protocol_roundtrip()

### Community 20 - "Module 20"
Cohesion: 0.29
Nodes (7): mcam_header, flags, magic, payload_len, pts_us, type, version

## Knowledge Gaps
- **52 isolated node(s):** `NONE`, `MODERATE`, `SEVERE`, `Keyframe`, `Autofocus` (+47 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 147 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **5 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `StreamProtocol` connect `Module 4` to `Module 0`, `Module 1`, `Module 2`, `Module 3`, `Module 7`?**
  _High betweenness centrality (0.265) - this node is a cross-community bridge._
- **What connects `NONE`, `MODERATE`, `SEVERE` to the rest of the system?**
  _52 weakly-connected nodes found - possible missing edges._
- **Should `Module 0` be split into smaller, more focused modules?**
  _Cohesion score 0.06428571428571428 - nodes in this community are weakly interconnected._
- **Why does `CameraForegroundService` connect `Module 2` to `Module 0`, `Module 1`, `Module 4`, `Module 7`?**
  _High betweenness centrality (0.223) - this node is a cross-community bridge._
- **Should `Module 1` be split into smaller, more focused modules?**
  _Cohesion score 0.08106219426974144 - nodes in this community are weakly interconnected._
- **Why does `StreamServer` connect `Module 4` to `Module 2`, `Module 3`?**
  _High betweenness centrality (0.185) - this node is a cross-community bridge._
- **Should `Module 2` be split into smaller, more focused modules?**
  _Cohesion score 0.06708595387840671 - nodes in this community are weakly interconnected._