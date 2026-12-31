#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "decoder.h"
#include "protocol.h"
#include "transport.h"

#include <obs-module.h>
#include <util/platform.h>

#include <math.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define MAX_DISCOVERED_DEVICES 32

struct mcam_source {
	obs_source_t   *source;

	pthread_mutex_t lock;
	pthread_t       thread;
	bool            thread_started;
	volatile bool   running;
	volatile bool   user_active;
	bool            is_visible;

	/* Connection settings */
	mcam_conn_type_t conn_type;
	char             device_id[128];
	char             manual_ip[128];
	int              manual_port;
	bool             auto_reconnect;
	bool             deactivate_when_hidden;
	bool             keep_last_frame;
	int              color_range_mode; /* 0=auto, 1=partial, 2=full */

	/* Camera configuration */
	mcam_config_t    cfg;
	bool             pending_config;
	bool             pending_keyframe;
	bool             pending_autofocus;

	/* Telemetry & UI status */
	char             status_text[256];
	char             device_model[96];
	int              battery_pct;
	double           temp_c;
	double           stream_fps;
	int              stream_bitrate_kbps;

	/* Cached discovery list */
	mcam_device_info_t devices[MAX_DISCOVERED_DEVICES];
	int                device_count;
};

static const char *mcam_get_name(void *unused)
{
	UNUSED_PARAMETER(unused);
	return obs_module_text("SourceName");
}

static void parse_resolution(const char *res, int *w, int *h)
{
	int rw = 1920, rh = 1080;
	if (res && sscanf(res, "%dx%d", &rw, &rh) == 2 && rw >= 160 && rh >= 120) {
		*w = rw;
		*h = rh;
	} else {
		*w = 1920;
		*h = 1080;
	}
}

static void set_status(struct mcam_source *s, const char *text)
{
	pthread_mutex_lock(&s->lock);
	snprintf(s->status_text, sizeof(s->status_text), "%s", text);
	pthread_mutex_unlock(&s->lock);
}

static void sleep_interruptible(const struct mcam_source *s, int ms)
{
	int elapsed = 0;
	while (s->running && elapsed < ms) {
		int step = (ms - elapsed > 100) ? 100 : (ms - elapsed);
		struct timespec ts = { .tv_sec = 0, .tv_nsec = (long)step * 1000000L };
		nanosleep(&ts, NULL);
		elapsed += step;
	}
}

static bool mcam_config_equal(const mcam_config_t *a, const mcam_config_t *b)
{
	return strcmp(a->camera, b->camera) == 0 &&
	       a->width == b->width &&
	       a->height == b->height &&
	       a->fps == b->fps &&
	       a->bitrate_kbps == b->bitrate_kbps &&
	       strcmp(a->codec, b->codec) == 0 &&
	       a->audio == b->audio &&
	       a->audio_rate == b->audio_rate &&
	       a->audio_channels == b->audio_channels &&
	       strcmp(a->antibanding, b->antibanding) == 0 &&
	       a->ae_lock == b->ae_lock &&
	       a->af_lock == b->af_lock &&
	       a->ev == b->ev &&
	       strcmp(a->wb, b->wb) == 0 &&
	       fabs(a->zoom - b->zoom) < 1e-6 &&
	       a->torch == b->torch &&
	       a->rotation == b->rotation &&
	       a->mirror == b->mirror &&
	       a->landscape_lock_mode == b->landscape_lock_mode;
}

static bool send_config_command(int fd, const mcam_config_t *cfg)
{
	char json[1024];
	int n = mcam_format_config_json(cfg, json, sizeof(json));
	if (n <= 0 || (size_t)n >= sizeof(json))
		return false;
	return mcam_send_packet(fd, MCAM_PKT_CONTROL_JSON, 0, mcam_now_us(), json, (uint32_t)n);
}

static void handle_control_json(struct mcam_source *s, const char *json)
{
	char msg_type[64] = {0};
	mcam_json_get_string(json, "type", msg_type, sizeof(msg_type));

	pthread_mutex_lock(&s->lock);
	if (strcmp(msg_type, "hello") == 0) {
		char model[96] = {0};
		if (mcam_json_get_string(json, "model", model, sizeof(model)) && model[0])
			snprintf(s->device_model, sizeof(s->device_model), "%s", model);
		int bat = -1;
		if (mcam_json_get_int(json, "battery", &bat))
			s->battery_pct = bat;
		double tmp = 0.0;
		if (mcam_json_get_double(json, "temp_c", &tmp))
			s->temp_c = tmp;
	} else if (strcmp(msg_type, "stats") == 0) {
		double fps = 0.0;
		if (mcam_json_get_double(json, "fps", &fps))
			s->stream_fps = fps;
		int br = 0;
		if (mcam_json_get_int(json, "bitrate_kbps", &br))
			s->stream_bitrate_kbps = br;
		int bat = -1;
		if (mcam_json_get_int(json, "battery", &bat))
			s->battery_pct = bat;
		double tmp = 0.0;
		if (mcam_json_get_double(json, "temp_c", &tmp))
			s->temp_c = tmp;
	}

	if (s->device_model[0]) {
		if (s->battery_pct >= 0 && s->temp_c > 0.0) {
			snprintf(s->status_text, sizeof(s->status_text),
			         "Connected: %s | %.1f fps | %d kbps | Bat %d%% | %.1f°C",
			         s->device_model, s->stream_fps, s->stream_bitrate_kbps,
			         s->battery_pct, s->temp_c);
		} else if (s->battery_pct >= 0) {
			snprintf(s->status_text, sizeof(s->status_text),
			         "Connected: %s | %.1f fps | %d kbps | Bat %d%%",
			         s->device_model, s->stream_fps, s->stream_bitrate_kbps,
			         s->battery_pct);
		} else if (s->temp_c > 0.0) {
			snprintf(s->status_text, sizeof(s->status_text),
			         "Connected: %s | %.1f fps | %d kbps | %.1f°C",
			         s->device_model, s->stream_fps, s->stream_bitrate_kbps,
			         s->temp_c);
		} else {
			snprintf(s->status_text, sizeof(s->status_text),
			         "Connected: %s | %.1f fps | %d kbps",
			         s->device_model, s->stream_fps, s->stream_bitrate_kbps);
		}
	}
	pthread_mutex_unlock(&s->lock);
}

static int open_connection(struct mcam_source *s)
{
	mcam_conn_type_t type;
	char device_id[128];
	char manual_ip[128];
	int manual_port;

	pthread_mutex_lock(&s->lock);
	type = s->conn_type;
	snprintf(device_id, sizeof(device_id), "%s", s->device_id);
	snprintf(manual_ip, sizeof(manual_ip), "%s", s->manual_ip);
	manual_port = s->manual_port > 0 ? s->manual_port : MCAM_DEFAULT_PORT;
	pthread_mutex_unlock(&s->lock);

	if (type == MCAM_CONN_USB_ADB) {
		set_status(s, "Connecting via USB (ADB)...");
		const char *serial = (device_id[0] && strcmp(device_id, "auto") != 0)
		                         ? device_id
		                         : NULL;
		if (!serial) {
			mcam_device_info_t devs[4];
			int n = mcam_adb_list_devices(devs, 4);
			if (n > 0)
				return mcam_adb_connect_tcp(devs[0].id, manual_port, 1500);
			return -1;
		}
		return mcam_adb_connect_tcp(serial, manual_port, 1500);
	}

	if (type == MCAM_CONN_WIFI_AUTO) {
		if (device_id[0] && strcmp(device_id, "auto") != 0) {
			char host[128];
			int port = manual_port;
			char *colon = strchr(device_id, ':');
			if (colon) {
				size_t hl = (size_t)(colon - device_id);
				if (hl >= sizeof(host))
					hl = sizeof(host) - 1;
				memcpy(host, device_id, hl);
				host[hl] = '\0';
				int p = atoi(colon + 1);
				if (p > 0 && p <= 65535)
					port = p;
			} else {
				snprintf(host, sizeof(host), "%s", device_id);
			}
			set_status(s, "Connecting via Wi-Fi...");
			return mcam_tcp_connect(host, port, 1500);
		}
		set_status(s, "Searching LAN for Mobile Cam to OBS...");
		mcam_device_info_t devs[4];
		int n = mcam_wifi_discover_devices(1500, devs, 4);
		if (n > 0)
			return mcam_tcp_connect(devs[0].id, devs[0].port, 1500);
		return -1;
	}

	/* Manual Wi-Fi IP */
	if (!manual_ip[0]) {
		set_status(s, "Waiting: Enter phone IP address");
		return -1;
	}
	char msg[192];
	snprintf(msg, sizeof(msg), "Connecting to %s:%d...", manual_ip, manual_port);
	set_status(s, msg);
	return mcam_tcp_connect(manual_ip, manual_port, 2000);
}

static void output_video_frame(struct mcam_source *s, const mcam_decoded_frame_t *df,
                               uint64_t ts_ns)
{
	int range_mode;
	pthread_mutex_lock(&s->lock);
	range_mode = s->color_range_mode;
	pthread_mutex_unlock(&s->lock);

	enum video_format fmt = (df->format == MCAM_PIX_NV12)
	                            ? VIDEO_FORMAT_NV12
	                            : VIDEO_FORMAT_I420;
	enum video_range_type range = df->full_range ? VIDEO_RANGE_FULL : VIDEO_RANGE_PARTIAL;
	if (range_mode == 1)
		range = VIDEO_RANGE_PARTIAL;
	else if (range_mode == 2)
		range = VIDEO_RANGE_FULL;

	enum video_colorspace cs = df->is_bt709 ? VIDEO_CS_709 : VIDEO_CS_601;

	struct obs_source_frame2 frame;
	memset(&frame, 0, sizeof(frame));
	frame.width = df->width;
	frame.height = df->height;
	frame.timestamp = ts_ns;
	frame.format = fmt;
	frame.range = range;
	frame.trc = VIDEO_TRC_DEFAULT;

	int planes = (fmt == VIDEO_FORMAT_NV12) ? 2 : 3;
	for (int i = 0; i < planes; i++) {
		frame.data[i] = df->data[i];
		frame.linesize[i] = df->linesize[i];
	}

	video_format_get_parameters_for_format(
		cs, range, fmt,
		frame.color_matrix, frame.color_range_min, frame.color_range_max);

	obs_source_output_video2(s->source, &frame);
}

static void *mcam_worker_thread(void *arg)
{
	struct mcam_source *s = (struct mcam_source *)arg;
	mcam_decoder_t *dec = mcam_decoder_create();
	uint8_t *rx_buf = NULL;
	size_t rx_cap = 0;

	while (s->running) {
		int fd = open_connection(s);
		if (fd < 0) {
			bool keep = false, recon = true;
			pthread_mutex_lock(&s->lock);
			keep = s->keep_last_frame;
			recon = s->auto_reconnect;
			pthread_mutex_unlock(&s->lock);

			if (!keep)
				obs_source_output_video2(s->source, NULL);

			if (!recon) {
				set_status(s, "Disconnected (Auto-Reconnect off)");
				break;
			}
			set_status(s, "Waiting for phone app... retrying");
			sleep_interruptible(s, 1500);
			continue;
		}

		mcam_decoder_reset(dec);

		mcam_config_t local_cfg;
		pthread_mutex_lock(&s->lock);
		local_cfg = s->cfg;
		s->pending_config = false;
		s->pending_keyframe = false;
		s->pending_autofocus = false;
		s->device_model[0] = '\0';
		s->battery_pct = -1;
		s->temp_c = 0.0;
		s->stream_fps = 0.0;
		s->stream_bitrate_kbps = 0;
		snprintf(s->status_text, sizeof(s->status_text), "Connected (negotiating...)");
		pthread_mutex_unlock(&s->lock);

		if (!send_config_command(fd, &local_cfg)) {
			mcam_close_fd(&fd);
			sleep_interruptible(s, 1000);
			continue;
		}

		uint64_t last_rx_ms = mcam_now_ms();
		uint64_t last_ping_ms = last_rx_ms;
		uint64_t fps_win_start_ms = last_rx_ms;
		int fps_frames = 0;
		uint64_t pts_origin_us = 0;
		uint64_t ns_origin = 0;

		while (s->running) {
			/* Push pending live control updates without reconnecting */
			bool do_cfg = false, do_kf = false, do_af = false;
			pthread_mutex_lock(&s->lock);
			if (s->pending_config) {
				local_cfg = s->cfg;
				s->pending_config = false;
				do_cfg = true;
			}
			if (s->pending_keyframe) {
				s->pending_keyframe = false;
				do_kf = true;
			}
			if (s->pending_autofocus) {
				s->pending_autofocus = false;
				do_af = true;
			}
			pthread_mutex_unlock(&s->lock);

			if (do_cfg && !send_config_command(fd, &local_cfg))
				break;
			if (do_kf) {
				const char *kf = "{\"cmd\":\"keyframe\"}";
				if (!mcam_send_packet(fd, MCAM_PKT_CONTROL_JSON, 0, mcam_now_us(), kf, (uint32_t)strlen(kf)))
					break;
			}
			if (do_af) {
				const char *af = "{\"cmd\":\"autofocus\"}";
				if (!mcam_send_packet(fd, MCAM_PKT_CONTROL_JSON, 0, mcam_now_us(), af, (uint32_t)strlen(af)))
					break;
			}

			uint64_t now_ms = mcam_now_ms();
			if (now_ms - last_ping_ms >= MCAM_PING_INTERVAL_MS) {
				if (!mcam_send_packet(fd, MCAM_PKT_PING, 0, mcam_now_us(), NULL, 0))
					break;
				last_ping_ms = now_ms;
			}
			if (now_ms - last_rx_ms >= MCAM_TIMEOUT_MS) {
				blog(LOG_WARNING, "[mobile-cam-to-obs] stream timeout (%d ms)", MCAM_TIMEOUT_MS);
				break;
			}

			mcam_header_t hdr;
			int rc = mcam_recv_packet(fd, &hdr, &rx_buf, &rx_cap, &s->running, 100);
			if (rc < 0)
				break;
			if (rc == 0)
				continue;

			last_rx_ms = mcam_now_ms();

			if (hdr.type == MCAM_PKT_PING) {
				mcam_send_packet(fd, MCAM_PKT_PONG, 0, hdr.pts_us, NULL, 0);
				continue;
			}
			if (hdr.type == MCAM_PKT_PONG) {
				continue;
			}
			if (hdr.type == MCAM_PKT_CONTROL_JSON) {
				if (rx_buf && hdr.payload_len > 0)
					handle_control_json(s, (const char *)rx_buf);
				continue;
			}

			if (hdr.type == MCAM_PKT_VIDEO_H264 ||
			    hdr.type == MCAM_PKT_VIDEO_HEVC ||
			    hdr.type == MCAM_PKT_VIDEO_MJPEG) {
				bool need_mirror = local_cfg.mirror && !(hdr.flags & MCAM_FLAG_MIRRORED);
				int stream_rot = (int)(((hdr.flags & MCAM_FLAG_ROT_MASK) >> MCAM_FLAG_ROT_SHIFT) * 90u);
				int total_rot = (stream_rot + local_cfg.rotation) % 360;
				if (total_rot < 0)
					total_rot += 360;
				mcam_decoded_frame_t df;
				int dec_rc = mcam_decoder_decode(dec, hdr.type, rx_buf, hdr.payload_len,
				                                 hdr.pts_us, total_rot, need_mirror, &df);
				if (dec_rc == 1) {
					uint64_t ts_ns;
					uint64_t host_now_ns = os_gettime_ns();
					if (hdr.pts_us > 0) {
						if (pts_origin_us == 0 || hdr.pts_us < pts_origin_us) {
							pts_origin_us = hdr.pts_us;
							ns_origin = host_now_ns;
						}
						ts_ns = ns_origin + (hdr.pts_us - pts_origin_us) * 1000ULL;
						/* Re-anchor if phone clock jumped > 2s relative to host monotonic clock */
						int64_t drift_ns = (int64_t)(ts_ns - host_now_ns);
						if (drift_ns > 2000000000LL || drift_ns < -2000000000LL) {
							pts_origin_us = hdr.pts_us;
							ns_origin = host_now_ns;
							ts_ns = host_now_ns;
						}
					} else {
						ts_ns = host_now_ns;
					}
					output_video_frame(s, &df, ts_ns);
					fps_frames++;
					uint64_t fn = mcam_now_ms();
					if (fn - fps_win_start_ms >= 1000) {
						double measured = (double)fps_frames * 1000.0 / (double)(fn - fps_win_start_ms);
						fps_frames = 0;
						fps_win_start_ms = fn;
						pthread_mutex_lock(&s->lock);
						s->stream_fps = measured;
						if (s->device_model[0] && s->battery_pct >= 0 && s->temp_c > 0.0) {
							snprintf(s->status_text, sizeof(s->status_text),
							         "Live: %s | %ux%u @ %.1f fps | Bat %d%% | %.1f°C",
							         s->device_model, df.width, df.height, measured,
							         s->battery_pct, s->temp_c);
						} else if (s->device_model[0] && s->temp_c > 0.0) {
							snprintf(s->status_text, sizeof(s->status_text),
							         "Live: %s | %ux%u @ %.1f fps | %.1f°C",
							         s->device_model, df.width, df.height, measured,
							         s->temp_c);
						} else if (s->device_model[0]) {
							snprintf(s->status_text, sizeof(s->status_text),
							         "Live: %s | %ux%u @ %.1f fps",
							         s->device_model, df.width, df.height, measured);
						} else {
							snprintf(s->status_text, sizeof(s->status_text),
							         "Live: %ux%u @ %.1f fps",
							         df.width, df.height, measured);
						}
						pthread_mutex_unlock(&s->lock);
					}
				}
				continue;
			}

			if (hdr.type == MCAM_PKT_AUDIO_PCM16 && local_cfg.audio && hdr.payload_len >= 2) {
				int ch = (hdr.flags & MCAM_FLAG_CH_MASK);
				if (ch != 1 && ch != 2)
					ch = (local_cfg.audio_channels == 2) ? 2 : 1;
				uint32_t sample_bytes = (uint32_t)(2 * ch);
				uint32_t frames = hdr.payload_len / sample_bytes;
				if (frames > 0) {
					struct obs_source_audio audio;
					memset(&audio, 0, sizeof(audio));
					audio.data[0] = rx_buf;
					audio.frames = frames;
					audio.speakers = (ch == 2) ? SPEAKERS_STEREO : SPEAKERS_MONO;
					audio.format = AUDIO_FORMAT_16BIT;
					audio.samples_per_sec = (uint32_t)(local_cfg.audio_rate > 0 ? local_cfg.audio_rate : 48000);
					audio.timestamp = os_gettime_ns();
					obs_source_output_audio(s->source, &audio);
				}
			}
		}

		mcam_close_fd(&fd);

		bool keep = false, recon = true;
		pthread_mutex_lock(&s->lock);
		keep = s->keep_last_frame;
		recon = s->auto_reconnect;
		pthread_mutex_unlock(&s->lock);

		if (!keep)
			obs_source_output_video2(s->source, NULL);

		if (s->running && !recon) {
			set_status(s, "Disconnected");
			break;
		}
		if (s->running) {
			set_status(s, "Connection lost — reconnecting...");
			sleep_interruptible(s, 1500);
		}
	}

	free(rx_buf);
	mcam_decoder_destroy(dec);
	return NULL;
}

static void start_worker(struct mcam_source *s)
{
	if (s->thread_started)
		return;
	s->running = true;
	if (pthread_create(&s->thread, NULL, mcam_worker_thread, s) == 0)
		s->thread_started = true;
	else
		s->running = false;
}

static void stop_worker(struct mcam_source *s)
{
	if (!s->thread_started)
		return;
	s->running = false;
	pthread_join(s->thread, NULL);
	s->thread_started = false;
	obs_source_output_video2(s->source, NULL);
	set_status(s, "Stopped");
}

static void sync_worker_state(struct mcam_source *s)
{
	bool should_run = s->user_active &&
	                  (!s->deactivate_when_hidden || s->is_visible);
	if (should_run)
		start_worker(s);
	else
		stop_worker(s);
}

static void apply_settings(struct mcam_source *s, obs_data_t *settings)
{
	mcam_conn_type_t new_conn = (mcam_conn_type_t)obs_data_get_int(settings, "conn_type");
	const char *new_dev = obs_data_get_string(settings, "device_id");
	const char *new_ip = obs_data_get_string(settings, "manual_ip");
	int new_port = (int)obs_data_get_int(settings, "port");
	if (new_port <= 0 || new_port > 65535)
		new_port = MCAM_DEFAULT_PORT;

	mcam_config_t ncfg;
	memset(&ncfg, 0, sizeof(ncfg));
	snprintf(ncfg.camera, sizeof(ncfg.camera), "%s", obs_data_get_string(settings, "camera"));
	if (!ncfg.camera[0])
		snprintf(ncfg.camera, sizeof(ncfg.camera), "back");

	parse_resolution(obs_data_get_string(settings, "resolution"), &ncfg.width, &ncfg.height);
	ncfg.fps = (int)obs_data_get_int(settings, "fps");
	if (ncfg.fps != 25 && ncfg.fps != 30 && ncfg.fps != 60)
		ncfg.fps = 30;
	ncfg.bitrate_kbps = (int)obs_data_get_int(settings, "bitrate_kbps");
	if (ncfg.bitrate_kbps < 500)
		ncfg.bitrate_kbps = 4500;

	snprintf(ncfg.codec, sizeof(ncfg.codec), "%s", obs_data_get_string(settings, "codec"));
	if (!ncfg.codec[0])
		snprintf(ncfg.codec, sizeof(ncfg.codec), "h264");

	ncfg.audio = obs_data_get_bool(settings, "audio_enabled");
	ncfg.audio_rate = 48000;
	ncfg.audio_channels = (int)obs_data_get_int(settings, "audio_channels");
	if (ncfg.audio_channels != 2)
		ncfg.audio_channels = 1;

	snprintf(ncfg.antibanding, sizeof(ncfg.antibanding), "%s",
	         obs_data_get_string(settings, "antibanding"));
	if (!ncfg.antibanding[0])
		snprintf(ncfg.antibanding, sizeof(ncfg.antibanding), "50hz");

	ncfg.ae_lock = obs_data_get_bool(settings, "ae_lock");
	ncfg.af_lock = obs_data_get_bool(settings, "af_lock");
	ncfg.ev = (int)obs_data_get_int(settings, "ev");
	snprintf(ncfg.wb, sizeof(ncfg.wb), "%s", obs_data_get_string(settings, "wb"));
	if (!ncfg.wb[0])
		snprintf(ncfg.wb, sizeof(ncfg.wb), "auto");
	ncfg.zoom = obs_data_get_double(settings, "zoom");
	if (!(ncfg.zoom >= 1.0))
		ncfg.zoom = 1.0;
	if (ncfg.zoom > 5.0)
		ncfg.zoom = 5.0;
	ncfg.torch = obs_data_get_bool(settings, "torch");
	ncfg.rotation = (int)obs_data_get_int(settings, "rotation");
	ncfg.mirror = obs_data_get_bool(settings, "mirror");
	int lm = (int)obs_data_get_int(settings, "landscape_lock_mode");
	if (!obs_data_has_user_value(settings, "landscape_lock_mode") &&
	    obs_data_get_bool(settings, "landscape_lock")) {
		lm = MCAM_LANDSCAPE_LOCK;
	}
	if (lm < MCAM_LANDSCAPE_FOLLOW_PHONE || lm > MCAM_LANDSCAPE_UNLOCK)
		lm = MCAM_LANDSCAPE_FOLLOW_PHONE;
	ncfg.landscape_lock_mode = lm;

	bool reconnect_needed = false;
	pthread_mutex_lock(&s->lock);
	if (s->conn_type != new_conn ||
	    strcmp(s->device_id, new_dev ? new_dev : "") != 0 ||
	    strcmp(s->manual_ip, new_ip ? new_ip : "") != 0 ||
	    s->manual_port != new_port) {
		reconnect_needed = true;
	}
	s->conn_type = new_conn;
	snprintf(s->device_id, sizeof(s->device_id), "%s", new_dev ? new_dev : "auto");
	snprintf(s->manual_ip, sizeof(s->manual_ip), "%s", new_ip ? new_ip : "");
	s->manual_port = new_port;
	s->auto_reconnect = obs_data_get_bool(settings, "auto_reconnect");
	s->deactivate_when_hidden = obs_data_get_bool(settings, "deactivate_when_hidden");
	s->keep_last_frame = obs_data_get_bool(settings, "keep_last_frame");
	s->color_range_mode = (int)obs_data_get_int(settings, "color_range");
	s->user_active = obs_data_get_bool(settings, "active");

	if (!mcam_config_equal(&s->cfg, &ncfg)) {
		s->cfg = ncfg;
		s->pending_config = true;
	}
	pthread_mutex_unlock(&s->lock);

	if (reconnect_needed && s->thread_started) {
		stop_worker(s);
	}
	sync_worker_state(s);
}

static void *mcam_create(obs_data_t *settings, obs_source_t *source)
{
	struct mcam_source *s = (struct mcam_source *)calloc(1, sizeof(*s));
	if (!s)
		return NULL;
	s->source = source;
	s->is_visible = true;
	s->battery_pct = -1;
	pthread_mutex_init(&s->lock, NULL);
	snprintf(s->status_text, sizeof(s->status_text), "Idle");

	apply_settings(s, settings);
	blog(LOG_INFO, "[mobile-cam-to-obs] Source created");
	return s;
}

static void mcam_destroy(void *data)
{
	struct mcam_source *s = (struct mcam_source *)data;
	if (!s)
		return;
	stop_worker(s);
	pthread_mutex_destroy(&s->lock);
	free(s);
	blog(LOG_INFO, "[mobile-cam-to-obs] Source destroyed");
}

static void mcam_update(void *data, obs_data_t *settings)
{
	struct mcam_source *s = (struct mcam_source *)data;
	apply_settings(s, settings);
}

static void mcam_show(void *data)
{
	struct mcam_source *s = (struct mcam_source *)data;
	s->is_visible = true;
	sync_worker_state(s);
}

static void mcam_hide(void *data)
{
	struct mcam_source *s = (struct mcam_source *)data;
	s->is_visible = false;
	sync_worker_state(s);
}

static void mcam_get_defaults(obs_data_t *settings)
{
	obs_data_set_default_int(settings, "conn_type", MCAM_CONN_USB_ADB);
	obs_data_set_default_string(settings, "device_id", "auto");
	obs_data_set_default_string(settings, "manual_ip", "");
	obs_data_set_default_int(settings, "port", MCAM_DEFAULT_PORT);
	obs_data_set_default_bool(settings, "active", true);
	obs_data_set_default_bool(settings, "auto_reconnect", true);
	obs_data_set_default_bool(settings, "deactivate_when_hidden", true);
	obs_data_set_default_bool(settings, "keep_last_frame", true);

	obs_data_set_default_string(settings, "camera", "back");
	obs_data_set_default_string(settings, "resolution", "1920x1080");
	obs_data_set_default_int(settings, "fps", 30);
	obs_data_set_default_string(settings, "codec", "h264");
	obs_data_set_default_int(settings, "bitrate_kbps", 4500);
	obs_data_set_default_int(settings, "rotation", 0);
	obs_data_set_default_bool(settings, "mirror", false);
	obs_data_set_default_int(settings, "landscape_lock_mode", MCAM_LANDSCAPE_FOLLOW_PHONE);
	obs_data_set_default_int(settings, "color_range", 0);

	obs_data_set_default_string(settings, "antibanding", "50hz");
	obs_data_set_default_int(settings, "ev", 0);
	obs_data_set_default_bool(settings, "ae_lock", false);
	obs_data_set_default_bool(settings, "af_lock", false);
	obs_data_set_default_string(settings, "wb", "auto");
	obs_data_set_default_double(settings, "zoom", 1.0);
	obs_data_set_default_bool(settings, "torch", false);
	obs_data_set_default_bool(settings, "audio_enabled", false);
	obs_data_set_default_int(settings, "audio_channels", 1);
}

static void populate_device_list(struct mcam_source *s, obs_property_t *dev_list,
                                 mcam_conn_type_t mode)
{
	obs_property_list_clear(dev_list);
	obs_property_list_add_string(dev_list, obs_module_text("DeviceAuto"), "auto");

	pthread_mutex_lock(&s->lock);
	for (int i = 0; i < s->device_count; i++) {
		if (s->devices[i].type != mode)
			continue;
		if (mode == MCAM_CONN_WIFI_AUTO) {
			char val[160];
			snprintf(val, sizeof(val), "%s:%d", s->devices[i].id, s->devices[i].port);
			obs_property_list_add_string(dev_list, s->devices[i].label, val);
		} else {
			obs_property_list_add_string(dev_list, s->devices[i].label, s->devices[i].id);
		}
	}
	pthread_mutex_unlock(&s->lock);
}

static bool on_refresh_devices(obs_properties_t *props, obs_property_t *property, void *data)
{
	UNUSED_PARAMETER(property);
	struct mcam_source *s = (struct mcam_source *)data;

	mcam_device_info_t found[MAX_DISCOVERED_DEVICES];
	int total = 0;
	total += mcam_adb_list_devices(found + total, MAX_DISCOVERED_DEVICES - total);
	if (total < MAX_DISCOVERED_DEVICES)
		total += mcam_wifi_discover_devices(1200, found + total, MAX_DISCOVERED_DEVICES - total);

	mcam_conn_type_t mode;
	pthread_mutex_lock(&s->lock);
	memcpy(s->devices, found, (size_t)total * sizeof(mcam_device_info_t));
	s->device_count = total;
	mode = s->conn_type;
	pthread_mutex_unlock(&s->lock);

	obs_property_t *dev_list = obs_properties_get(props, "device_id");
	if (dev_list)
		populate_device_list(s, dev_list, mode);

	obs_data_t *st = obs_source_get_settings(s->source);
	if (st) {
		pthread_mutex_lock(&s->lock);
		obs_data_set_string(st, "status", s->status_text);
		pthread_mutex_unlock(&s->lock);
		obs_data_release(st);
	}
	return true;
}

static bool on_toggle_active(obs_properties_t *props, obs_property_t *property, void *data)
{
	UNUSED_PARAMETER(props);
	UNUSED_PARAMETER(property);
	struct mcam_source *s = (struct mcam_source *)data;
	obs_data_t *st = obs_source_get_settings(s->source);
	if (!st)
		return false;
	bool cur = obs_data_get_bool(st, "active");
	obs_data_set_bool(st, "active", !cur);
	s->user_active = !cur;
	sync_worker_state(s);
	pthread_mutex_lock(&s->lock);
	obs_data_set_string(st, "status", s->status_text);
	pthread_mutex_unlock(&s->lock);
	obs_data_release(st);
	return true;
}

static bool on_trigger_af(obs_properties_t *props, obs_property_t *property, void *data)
{
	UNUSED_PARAMETER(props);
	UNUSED_PARAMETER(property);
	struct mcam_source *s = (struct mcam_source *)data;
	pthread_mutex_lock(&s->lock);
	s->pending_autofocus = true;
	pthread_mutex_unlock(&s->lock);
	return false;
}

static bool on_request_kf(obs_properties_t *props, obs_property_t *property, void *data)
{
	UNUSED_PARAMETER(props);
	UNUSED_PARAMETER(property);
	struct mcam_source *s = (struct mcam_source *)data;
	pthread_mutex_lock(&s->lock);
	s->pending_keyframe = true;
	pthread_mutex_unlock(&s->lock);
	return false;
}

static bool on_conn_type_modified(obs_properties_t *props, obs_property_t *property,
                                  obs_data_t *settings)
{
	UNUSED_PARAMETER(property);
	mcam_conn_type_t mode = (mcam_conn_type_t)obs_data_get_int(settings, "conn_type");
	bool manual = (mode == MCAM_CONN_WIFI_MANUAL);
	obs_property_t *p_dev = obs_properties_get(props, "device_id");
	obs_property_t *p_ref = obs_properties_get(props, "refresh_devices");
	obs_property_t *p_ip = obs_properties_get(props, "manual_ip");
	if (p_dev)
		obs_property_set_visible(p_dev, !manual);
	if (p_ref)
		obs_property_set_visible(p_ref, !manual);
	if (p_ip)
		obs_property_set_visible(p_ip, manual);
	return true;
}

static obs_properties_t *mcam_get_properties(void *data)
{
	struct mcam_source *s = (struct mcam_source *)data;
	obs_properties_t *props = obs_properties_create();

	/* Connection section */
	obs_property_t *p_conn = obs_properties_add_list(
		props, "conn_type", obs_module_text("ConnType"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_conn, obs_module_text("ConnUSB"), MCAM_CONN_USB_ADB);
	obs_property_list_add_int(p_conn, obs_module_text("ConnWifiAuto"), MCAM_CONN_WIFI_AUTO);
	obs_property_list_add_int(p_conn, obs_module_text("ConnWifiManual"), MCAM_CONN_WIFI_MANUAL);
	obs_property_set_modified_callback(p_conn, on_conn_type_modified);

	obs_property_t *p_dev = obs_properties_add_list(
		props, "device_id", obs_module_text("Device"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	populate_device_list(s, p_dev, s->conn_type);

	obs_properties_add_button2(props, "refresh_devices",
	                           obs_module_text("RefreshDevices"),
	                           on_refresh_devices, s);

	obs_properties_add_text(props, "manual_ip", obs_module_text("ManualIP"), OBS_TEXT_DEFAULT);
	obs_properties_add_int(props, "port", obs_module_text("Port"), 1024, 65535, 1);

	obs_properties_add_bool(props, "active", obs_module_text("Active"));
	obs_properties_add_button2(props, "toggle_active",
	                           obs_module_text("ToggleActive"),
	                           on_toggle_active, s);
	obs_properties_add_bool(props, "auto_reconnect", obs_module_text("AutoReconnect"));
	obs_properties_add_bool(props, "deactivate_when_hidden", obs_module_text("DeactivateHidden"));
	obs_properties_add_bool(props, "keep_last_frame", obs_module_text("KeepLastFrame"));

	obs_data_t *st = obs_source_get_settings(s->source);
	if (st) {
		pthread_mutex_lock(&s->lock);
		obs_data_set_string(st, "status", s->status_text);
		pthread_mutex_unlock(&s->lock);
		obs_data_release(st);
	}
	obs_property_t *p_status = obs_properties_add_text(
		props, "status", obs_module_text("Status"), OBS_TEXT_DEFAULT);
	obs_property_set_enabled(p_status, false);

	/* Video stream section */
	obs_property_t *p_cam = obs_properties_add_list(
		props, "camera", obs_module_text("CameraLens"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p_cam, obs_module_text("CameraBack"), "back");
	obs_property_list_add_string(p_cam, obs_module_text("CameraFront"), "front");
	obs_property_list_add_string(p_cam, "Camera ID 2", "2");
	obs_property_list_add_string(p_cam, "Camera ID 3", "3");

	obs_property_t *p_res = obs_properties_add_list(
		props, "resolution", obs_module_text("Resolution"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p_res, "1920x1080 (Full HD)", "1920x1080");
	obs_property_list_add_string(p_res, "1280x720 (HD)", "1280x720");
	obs_property_list_add_string(p_res, "2560x1440 (2K QHD)", "2560x1440");
	obs_property_list_add_string(p_res, "3840x2160 (4K UHD)", "3840x2160");
	obs_property_list_add_string(p_res, "854x480 (SD)", "854x480");

	obs_property_t *p_fps = obs_properties_add_list(
		props, "fps", obs_module_text("FPS"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_fps, "25 fps (50Hz Anti-Flicker)", 25);
	obs_property_list_add_int(p_fps, "30 fps", 30);
	obs_property_list_add_int(p_fps, "60 fps", 60);

	obs_property_t *p_codec = obs_properties_add_list(
		props, "codec", obs_module_text("Codec"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p_codec, "H.264 / AVC (Recommended)", "h264");
	obs_property_list_add_string(p_codec, "H.265 / HEVC", "hevc");
	obs_property_list_add_string(p_codec, "MJPEG", "mjpeg");

	obs_properties_add_int_slider(props, "bitrate_kbps",
	                              obs_module_text("Bitrate"), 1000, 25000, 500);

	obs_property_t *p_rot = obs_properties_add_list(
		props, "rotation", obs_module_text("Rotation"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_rot, "0°", 0);
	obs_property_list_add_int(p_rot, "90°", 90);
	obs_property_list_add_int(p_rot, "180°", 180);
	obs_property_list_add_int(p_rot, "270°", 270);

	obs_properties_add_bool(props, "mirror", obs_module_text("Mirror"));
	obs_property_t *p_lm = obs_properties_add_list(
		props, "landscape_lock_mode", obs_module_text("LandscapeMode"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_lm, obs_module_text("LandscapeFollowPhone"), MCAM_LANDSCAPE_FOLLOW_PHONE);
	obs_property_list_add_int(p_lm, obs_module_text("LandscapeForce"), MCAM_LANDSCAPE_LOCK);
	obs_property_list_add_int(p_lm, obs_module_text("LandscapeAutoRotate"), MCAM_LANDSCAPE_UNLOCK);

	obs_property_t *p_range = obs_properties_add_list(
		props, "color_range", obs_module_text("ColorRange"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_range, obs_module_text("RangeAuto"), 0);
	obs_property_list_add_int(p_range, obs_module_text("RangePartial"), 1);
	obs_property_list_add_int(p_range, obs_module_text("RangeFull"), 2);

	/* Pro camera controls */
	obs_property_t *p_ab = obs_properties_add_list(
		props, "antibanding", obs_module_text("AntiBanding"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p_ab, "50Hz (Iran / EU)", "50hz");
	obs_property_list_add_string(p_ab, "60Hz (US)", "60hz");
	obs_property_list_add_string(p_ab, "Auto", "auto");
	obs_property_list_add_string(p_ab, "Off", "off");

	obs_properties_add_int_slider(props, "ev", obs_module_text("ExposureEV"), -12, 12, 1);
	obs_properties_add_bool(props, "ae_lock", obs_module_text("AELock"));
	obs_properties_add_bool(props, "af_lock", obs_module_text("AFLock"));
	obs_properties_add_button2(props, "trigger_af",
	                           obs_module_text("TriggerAF"), on_trigger_af, s);
	obs_properties_add_button2(props, "request_kf",
	                           obs_module_text("RequestKeyframe"), on_request_kf, s);

	obs_property_t *p_wb = obs_properties_add_list(
		props, "wb", obs_module_text("WhiteBalance"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p_wb, "Auto", "auto");
	obs_property_list_add_string(p_wb, "Daylight", "daylight");
	obs_property_list_add_string(p_wb, "Cloudy", "cloudy");
	obs_property_list_add_string(p_wb, "Tungsten / Incandescent", "tungsten");
	obs_property_list_add_string(p_wb, "Fluorescent", "fluorescent");
	obs_property_list_add_string(p_wb, "Warm Fluorescent", "warm_fluorescent");

	obs_properties_add_float_slider(props, "zoom", obs_module_text("Zoom"), 1.0, 5.0, 0.1);
	obs_properties_add_bool(props, "torch", obs_module_text("Torch"));

	/* Audio */
	obs_properties_add_bool(props, "audio_enabled", obs_module_text("AudioEnabled"));
	obs_property_t *p_ach = obs_properties_add_list(
		props, "audio_channels", obs_module_text("AudioChannels"),
		OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(p_ach, "Mono (1 ch)", 1);
	obs_property_list_add_int(p_ach, "Stereo (2 ch)", 2);

	return props;
}

struct obs_source_info mobile_cam_source_info = {
	.id             = "mobile_cam_to_obs_source",
	.type           = OBS_SOURCE_TYPE_INPUT,
	.output_flags   = OBS_SOURCE_ASYNC_VIDEO | OBS_SOURCE_AUDIO | OBS_SOURCE_DO_NOT_DUPLICATE,
	.get_name       = mcam_get_name,
	.create         = mcam_create,
	.destroy        = mcam_destroy,
	.update         = mcam_update,
	.show           = mcam_show,
	.hide           = mcam_hide,
	.get_defaults   = mcam_get_defaults,
	.get_properties = mcam_get_properties,
	.icon_type      = OBS_ICON_TYPE_CAMERA,
};
