# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 27 files · ~0 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 529 nodes · 1067 edges · 19 communities (13 shown, 6 thin omitted)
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

## God Nodes (most connected - your core abstractions)
1. `CameraController` - 41 edges
2. `MainActivity` - 38 edges
3. `StreamProtocol` - 33 edges
4. `CameraForegroundService` - 32 edges
5. `mcam_config` - 19 edges
6. `mcam_worker_thread()` - 16 edges
7. `VideoEncoder` - 14 edges
8. `StreamServer` - 13 edges
9. `mcam_decoder_decode()` - 12 edges
10. `PowerPolicy` - 11 edges

## Surprising Connections (you probably didn't know these)
- `on_refresh_devices()` --calls--> `mcam_adb_list_devices()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `on_refresh_devices()` --calls--> `mcam_wifi_discover_devices()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `mock_server_thread()` --calls--> `mcam_send_packet()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/transport.c
- `MainActivity` --references--> `CameraForegroundService`  [EXTRACTED]
  android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/MainActivity.kt → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/network/CameraForegroundService.kt
- `MainActivity` --implements--> `StatusListener`  [EXTRACTED]
  android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/MainActivity.kt → android-app/app/src/main/java/com/fluxalas/mobilecamtoobs/network/CameraForegroundService.kt

## Import Cycles
- None detected.

## Communities (19 total, 6 thin omitted)

### Community 0 - "Module 0"
Cohesion: 0.06
Nodes (54): close_codec(), detect_bt709(), ensure_codec(), ensure_conv_buffer(), ensure_frame_buf(), fill_out_from_avframe(), free_buffers(), mcam_decoded_frame_t (+46 more)

### Community 1 - "Module 1"
Cohesion: 0.05
Nodes (3): MainActivity, SimpleOnGestureListener, SurfaceTextureListener

### Community 2 - "Module 2"
Cohesion: 0.08
Nodes (4): CameraController, StateCallback, StateCallback, StreamProtocol

### Community 3 - "Module 3"
Cohesion: 0.06
Nodes (5): AudioStreamer, CameraForegroundService, LocalBinder, StatusListener, LanDiscovery

### Community 4 - "Module 4"
Cohesion: 0.05
Nodes (39): mcam_decoded_frame, data, format, full_range, height, is_bt709, linesize, width (+31 more)

### Community 6 - "Module 6"
Cohesion: 0.08
Nodes (9): CameraConfig, ControlCommand, Autofocus, Configure, Keyframe, Unknown, Packet, PacketHeader (+1 more)

### Community 7 - "Module 7"
Cohesion: 0.12
Nodes (20): apply_settings(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_get_properties(), mcam_hide(), mcam_show(), mcam_update() (+12 more)

### Community 8 - "Module 8"
Cohesion: 0.15
Nodes (7): PowerPolicy, ThermalDecision, ThermalTier, MODERATE, NONE, SEVERE, PowerPolicyTest

### Community 9 - "Module 9"
Cohesion: 0.17
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 10 - "Module 10"
Cohesion: 0.11
Nodes (19): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+11 more)

### Community 11 - "Module 11"
Cohesion: 0.21
Nodes (3): PreviewTransform, TransformParams, PreviewTransformTest

### Community 12 - "Module 12"
Cohesion: 0.23
Nodes (3): OnSeekBarChangeListener, OnSeekBarChangeListener, OnSeekBarChangeListener

### Community 14 - "Module 14"
Cohesion: 0.39
Nodes (3): main(), make_adaptive_fg(), make_round_icon()

## Knowledge Gaps
- **52 isolated node(s):** `NONE`, `MODERATE`, `SEVERE`, `Keyframe`, `Autofocus` (+47 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 151 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **6 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `StreamProtocol` connect `Module 2` to `Module 1`, `Module 3`, `Module 5`, `Module 6`, `Module 8`, `Module 13`?**
  _High betweenness centrality (0.261) - this node is a cross-community bridge._
- **What connects `NONE`, `MODERATE`, `SEVERE` to the rest of the system?**
  _52 weakly-connected nodes found - possible missing edges._
- **Should `Module 0` be split into smaller, more focused modules?**
  _Cohesion score 0.05744888023369036 - nodes in this community are weakly interconnected._
- **Why does `CameraForegroundService` connect `Module 3` to `Module 1`, `Module 2`, `Module 8`, `Module 13`?**
  _High betweenness centrality (0.224) - this node is a cross-community bridge._
- **Should `Module 1` be split into smaller, more focused modules?**
  _Cohesion score 0.05432692307692308 - nodes in this community are weakly interconnected._
- **Why does `StreamServer` connect `Module 13` to `Module 3`, `Module 5`?**
  _High betweenness centrality (0.185) - this node is a cross-community bridge._
- **Should `Module 2` be split into smaller, more focused modules?**
  _Cohesion score 0.08020050125313283 - nodes in this community are weakly interconnected._