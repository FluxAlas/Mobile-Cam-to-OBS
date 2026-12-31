# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 22 files · ~0 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 443 nodes · 868 edges · 18 communities (11 shown, 7 thin omitted)
- Extraction: 95% EXTRACTED · 5% INFERRED · 0% AMBIGUOUS · INFERRED: 42 edges (avg confidence: 0.85)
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

## God Nodes (most connected - your core abstractions)
1. `CameraController` - 37 edges
2. `StreamProtocol` - 29 edges
3. `CameraForegroundService` - 28 edges
4. `MainActivity` - 24 edges
5. `mcam_config` - 19 edges
6. `mcam_worker_thread()` - 16 edges
7. `StreamServer` - 13 edges
8. `VideoEncoder` - 11 edges
9. `handle_client()` - 11 edges
10. `mcam_decoder_decode()` - 10 edges

## Surprising Connections (you probably didn't know these)
- `mcam_worker_thread()` --calls--> `mcam_decoder_create()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c
- `test_tcp_and_decoder()` --calls--> `mcam_decoder_create()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/decoder.c
- `mcam_worker_thread()` --calls--> `mcam_decoder_destroy()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c
- `test_tcp_and_decoder()` --calls--> `mcam_decoder_destroy()`  [INFERRED]
  obs-plugin/tests/test_protocol_and_decoder.c → obs-plugin/src/decoder.c
- `mcam_worker_thread()` --calls--> `mcam_decoder_decode()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/decoder.c

## Import Cycles
- None detected.

## Communities (18 total, 7 thin omitted)

### Community 0 - "Module 0"
Cohesion: 0.08
Nodes (3): CameraController, StateCallback, StateCallback

### Community 1 - "Module 1"
Cohesion: 0.09
Nodes (33): mcam_decoder_reset(), handle_control_json(), mcam_worker_thread(), open_connection(), send_config_command(), sleep_interruptible(), mcam_config_t, adb_expect_okay() (+25 more)

### Community 2 - "Module 2"
Cohesion: 0.07
Nodes (3): MainActivity, SimpleOnGestureListener, LanDiscovery

### Community 3 - "Module 3"
Cohesion: 0.09
Nodes (4): AudioStreamer, CameraForegroundService, LocalBinder, StatusListener

### Community 4 - "Module 4"
Cohesion: 0.06
Nodes (34): mcam_decoder, mcam_pix_fmt, MCAM_PIX_I420, MCAM_PIX_NV12, mcam_header, flags, magic, payload_len (+26 more)

### Community 5 - "Module 5"
Cohesion: 0.10
Nodes (23): close_codec(), ensure_codec(), ensure_conv_buffer(), fill_out_from_avframe(), free_conv(), mcam_decoded_frame, data, format (+15 more)

### Community 6 - "Module 6"
Cohesion: 0.12
Nodes (10): StreamProtocol, CameraConfig, ControlCommand, Autofocus, Configure, Keyframe, Unknown, Packet (+2 more)

### Community 7 - "Module 7"
Cohesion: 0.12
Nodes (20): apply_settings(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_get_properties(), mcam_hide(), mcam_show(), mcam_update() (+12 more)

### Community 10 - "Module 10"
Cohesion: 0.17
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 11 - "Module 11"
Cohesion: 0.11
Nodes (19): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+11 more)

### Community 12 - "Module 12"
Cohesion: 0.23
Nodes (3): OnSeekBarChangeListener, OnSeekBarChangeListener, OnSeekBarChangeListener

## Knowledge Gaps
- **49 isolated node(s):** `Keyframe`, `Autofocus`, `MCAM_PIX_I420`, `MCAM_PIX_NV12`, `data` (+44 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 138 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **7 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `StreamProtocol` connect `Module 6` to `Module 0`, `Module 2`, `Module 3`, `Module 8`, `Module 9`?**
  _High betweenness centrality (0.257) - this node is a cross-community bridge._
- **What connects `Keyframe`, `Autofocus`, `MCAM_PIX_I420` to the rest of the system?**
  _49 weakly-connected nodes found - possible missing edges._
- **Should `Module 0` be split into smaller, more focused modules?**
  _Cohesion score 0.08081632653061224 - nodes in this community are weakly interconnected._
- **Why does `CameraForegroundService` connect `Module 3` to `Module 0`, `Module 2`, `Module 9`?**
  _High betweenness centrality (0.201) - this node is a cross-community bridge._
- **Should `Module 1` be split into smaller, more focused modules?**
  _Cohesion score 0.08673469387755102 - nodes in this community are weakly interconnected._
- **Why does `StreamServer` connect `Module 9` to `Module 3`?**
  _High betweenness centrality (0.182) - this node is a cross-community bridge._
- **Should `Module 2` be split into smaller, more focused modules?**
  _Cohesion score 0.07474747474747474 - nodes in this community are weakly interconnected._