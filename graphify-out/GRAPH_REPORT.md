# Graph Report - Mobile-Cam-to-OBS  (2026-12-31)

## Corpus Check
- 10 files · ~0 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 195 nodes · 372 edges · 10 communities (9 shown, 1 thin omitted)
- Extraction: 90% EXTRACTED · 10% INFERRED · 0% AMBIGUOUS · INFERRED: 39 edges (avg confidence: 0.85)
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

## God Nodes (most connected - your core abstractions)
1. `mcam_config` - 19 edges
2. `mcam_worker_thread()` - 16 edges
3. `handle_client()` - 11 edges
4. `mcam_decoder_decode()` - 10 edges
5. `test_tcp_and_decoder()` - 10 edges
6. `mcam_decoded_frame` - 9 edges
7. `mcam_decoder_t` - 9 edges
8. `mcam_adb_list_devices()` - 9 edges
9. `mcam_pkt_type` - 8 edges
10. `mcam_decoder_destroy()` - 7 edges

## Surprising Connections (you probably didn't know these)
- `mcam_worker_thread()` --calls--> `mcam_now_ms()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `mcam_worker_thread()` --calls--> `mcam_now_us()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `mcam_worker_thread()` --calls--> `mcam_recv_packet()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `mcam_worker_thread()` --calls--> `mcam_send_packet()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c
- `on_refresh_devices()` --calls--> `mcam_adb_list_devices()`  [INFERRED]
  obs-plugin/src/mobile-cam-source.c → obs-plugin/src/transport.c

## Import Cycles
- None detected.

## Communities (10 total, 1 thin omitted)

### Community 0 - "Module 0"
Cohesion: 0.11
Nodes (31): handle_control_json(), open_connection(), send_config_command(), mcam_config_t, mcam_header_t, mcam_pack_header(), mcam_unpack_header(), adb_expect_okay() (+23 more)

### Community 1 - "Module 1"
Cohesion: 0.10
Nodes (25): apply_settings(), mcam_create(), mcam_destroy(), mcam_get_defaults(), mcam_get_properties(), mcam_hide(), mcam_show(), mcam_update() (+17 more)

### Community 2 - "Module 2"
Cohesion: 0.12
Nodes (22): close_codec(), ensure_codec(), ensure_conv_buffer(), fill_out_from_avframe(), free_conv(), mcam_decoded_frame_t, mcam_decoder_create(), mcam_decoder_decode() (+14 more)

### Community 3 - "Module 3"
Cohesion: 0.13
Nodes (9): mcam_decoder, mcam_pix_fmt, MCAM_PIX_I420, MCAM_PIX_NV12, mcam_pkt_type_t, mcam_conn_type, MCAM_CONN_USB_ADB, MCAM_CONN_WIFI_AUTO (+1 more)

### Community 4 - "Module 4"
Cohesion: 0.17
Nodes (8): beacon_loop(), handle_client(), audio_loop(), rx_loop(), send_pkt(), main(), pack_packet(), split_annexb_access_units()

### Community 5 - "Module 5"
Cohesion: 0.11
Nodes (19): mcam_config, ae_lock, af_lock, antibanding, audio, audio_channels, audio_rate, bitrate_kbps (+11 more)

### Community 6 - "Module 6"
Cohesion: 0.25
Nodes (8): mcam_decoded_frame, data, format, full_range, height, is_bt709, linesize, width

### Community 7 - "Module 7"
Cohesion: 0.25
Nodes (8): mcam_pkt_type, MCAM_PKT_AUDIO_PCM16, MCAM_PKT_CONTROL_JSON, MCAM_PKT_PING, MCAM_PKT_PONG, MCAM_PKT_VIDEO_H264, MCAM_PKT_VIDEO_HEVC, MCAM_PKT_VIDEO_MJPEG

### Community 8 - "Module 8"
Cohesion: 0.29
Nodes (7): mcam_header, flags, magic, payload_len, pts_us, type, version

## Knowledge Gaps
- **47 isolated node(s):** `MCAM_PIX_I420`, `MCAM_PIX_NV12`, `data`, `linesize`, `width` (+42 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 74 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **1 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `mcam_config` connect `Module 5` to `Module 3`?**
  _High betweenness centrality (0.175) - this node is a cross-community bridge._
- **Are the 9 inferred relationships involving `mcam_worker_thread()` (e.g. with `mcam_decoder_create()` and `mcam_decoder_decode()`) actually correct?**
  _`mcam_worker_thread()` has 9 INFERRED edges - model-reasoned connections that need verification._
- **What connects `MCAM_PIX_I420`, `MCAM_PIX_NV12`, `data` to the rest of the system?**
  _47 weakly-connected nodes found - possible missing edges._
- **Should `Module 0` be split into smaller, more focused modules?**
  _Cohesion score 0.10512820512820513 - nodes in this community are weakly interconnected._
- **Why does `mcam_decoded_frame` connect `Module 6` to `Module 2`, `Module 3`?**
  _High betweenness centrality (0.070) - this node is a cross-community bridge._
- **Are the 2 inferred relationships involving `handle_client()` (e.g. with `audio_loop()` and `rx_loop()`) actually correct?**
  _`handle_client()` has 2 INFERRED edges - model-reasoned connections that need verification._
- **Should `Module 1` be split into smaller, more focused modules?**
  _Cohesion score 0.1 - nodes in this community are weakly interconnected._