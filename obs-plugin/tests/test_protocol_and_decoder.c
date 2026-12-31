#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "decoder.h"
#include "protocol.h"
#include "transport.h"

#include <arpa/inet.h>
#include <assert.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static void test_protocol_roundtrip(void)
{
	mcam_header_t in = {
		.magic = MCAM_MAGIC,
		.version = MCAM_VERSION,
		.type = MCAM_PKT_VIDEO_H264,
		.flags = MCAM_FLAG_KEYFRAME | MCAM_FLAG_CODEC_CONFIG |
		         ((2u << MCAM_FLAG_ROT_SHIFT) & MCAM_FLAG_ROT_MASK), /* 180 deg */
		.payload_len = 123456u,
		.pts_us = 0x0102030405060708ULL,
	};
	uint8_t raw[MCAM_HEADER_SIZE];
	mcam_pack_header(&in, raw);

	mcam_header_t out;
	assert(mcam_unpack_header(raw, &out));
	assert(out.magic == in.magic);
	assert(out.version == in.version);
	assert(out.type == in.type);
	assert(out.flags == in.flags);
	assert(((out.flags & MCAM_FLAG_ROT_MASK) >> MCAM_FLAG_ROT_SHIFT) * 90u == 180u);
	assert(out.payload_len == in.payload_len);
	assert(out.pts_us == in.pts_us);

	/* Bad magic */
	uint8_t bad[MCAM_HEADER_SIZE];
	memcpy(bad, raw, sizeof(bad));
	bad[0] ^= 0xFF;
	assert(!mcam_unpack_header(bad, &out));

	/* Bad version */
	memcpy(bad, raw, sizeof(bad));
	bad[4] = 99;
	assert(!mcam_unpack_header(bad, &out));

	/* Oversized payload */
	memcpy(bad, raw, sizeof(bad));
	bad[8] = 0x01; /* 16 MiB > 8 MiB limit */
	assert(!mcam_unpack_header(bad, &out));

	/* JSON serialize + parse check */
	mcam_config_t cfg;
	memset(&cfg, 0, sizeof(cfg));
	snprintf(cfg.camera, sizeof(cfg.camera), "back");
	cfg.width = 1920;
	cfg.height = 1080;
	cfg.fps = 25;
	cfg.bitrate_kbps = 4500;
	snprintf(cfg.codec, sizeof(cfg.codec), "h264");
	snprintf(cfg.antibanding, sizeof(cfg.antibanding), "50hz");
	snprintf(cfg.wb, sizeof(cfg.wb), "auto");
	cfg.zoom = 1.5;

	char json[1024];
	int n;
	char cmd[32] = {0};
	int w = 0;

	/* Follow Phone (default 0): must omit landscape_lock key completely */
	cfg.landscape_lock_mode = MCAM_LANDSCAPE_FOLLOW_PHONE;
	n = mcam_format_config_json(&cfg, json, sizeof(json));
	assert(n > 20 && (size_t)n < sizeof(json));
	assert(mcam_json_get_string(json, "cmd", cmd, sizeof(cmd)));
	assert(strcmp(cmd, "configure") == 0);
	assert(mcam_json_get_int(json, "width", &w) && w == 1920);
	assert(strstr(json, "landscape_lock") == NULL);

	/* Force Landscape (1): emits "landscape_lock":true */
	cfg.landscape_lock_mode = MCAM_LANDSCAPE_LOCK;
	n = mcam_format_config_json(&cfg, json, sizeof(json));
	assert(n > 20 && (size_t)n < sizeof(json));
	assert(strstr(json, "\"landscape_lock\":true") != NULL);

	/* Allow Auto-Rotate (2): emits "landscape_lock":false */
	cfg.landscape_lock_mode = MCAM_LANDSCAPE_UNLOCK;
	n = mcam_format_config_json(&cfg, json, sizeof(json));
	assert(n > 20 && (size_t)n < sizeof(json));
	assert(strstr(json, "\"landscape_lock\":false") != NULL);
	printf("[PASS] protocol round-trip, rotation flags, rejection, and JSON helpers\n");
}

static void test_plane_rotation_and_mirror_pixels(void)
{
	/*
	 * 4x2 source plane:
	 *   row 0: [10, 20, 30, 40]
	 *   row 1: [50, 60, 70, 80]
	 */
	const uint8_t src[8] = {
		10, 20, 30, 40,
		50, 60, 70, 80,
	};
	uint8_t dst[8];

	/* 0 deg, no mirror */
	mcam_transform_plane(dst, 4, src, 4, 4, 2, 0, false);
	assert(dst[0] == 10 && dst[3] == 40 && dst[4] == 50 && dst[7] == 80);

	/* 0 deg, mirror */
	mcam_transform_plane(dst, 4, src, 4, 4, 2, 0, true);
	assert(dst[0] == 40 && dst[3] == 10 && dst[4] == 80 && dst[7] == 50);

	/* 90 deg CW -> 2x4: row0=[50,10], row1=[60,20], row2=[70,30], row3=[80,40] */
	mcam_transform_plane(dst, 2, src, 4, 4, 2, 90, false);
	assert(dst[0] == 50 && dst[1] == 10 && dst[6] == 80 && dst[7] == 40);

	/* 90 deg CW + mirror -> row0=[10,50], row3=[40,80] */
	mcam_transform_plane(dst, 2, src, 4, 4, 2, 90, true);
	assert(dst[0] == 10 && dst[1] == 50 && dst[6] == 40 && dst[7] == 80);

	/* 180 deg -> row0=[80,70,60,50], row1=[40,30,20,10] */
	mcam_transform_plane(dst, 4, src, 4, 4, 2, 180, false);
	assert(dst[0] == 80 && dst[3] == 50 && dst[4] == 40 && dst[7] == 10);

	/* 180 deg + mirror -> row0=[50,60,70,80], row1=[10,20,30,40] */
	mcam_transform_plane(dst, 4, src, 4, 4, 2, 180, true);
	assert(dst[0] == 50 && dst[3] == 80 && dst[4] == 10 && dst[7] == 40);

	/* 270 deg CW -> 2x4: row0=[40,80], row1=[30,70], row2=[20,60], row3=[10,50] */
	mcam_transform_plane(dst, 2, src, 4, 4, 2, 270, false);
	assert(dst[0] == 40 && dst[1] == 80 && dst[6] == 10 && dst[7] == 50);

	/* 270 deg CW + mirror -> row0=[80,40], row3=[50,10] */
	mcam_transform_plane(dst, 2, src, 4, 4, 2, 270, true);
	assert(dst[0] == 80 && dst[1] == 40 && dst[6] == 50 && dst[7] == 10);

	printf("[PASS] all 8 (rotation x mirror) pixel mappings verified\n");
}

struct srv_ctx {
	int listen_fd;
	uint8_t *h264_data;
	size_t h264_len;
};

static void *mock_server_thread(void *arg)
{
	struct srv_ctx *ctx = (struct srv_ctx *)arg;
	int conn = accept(ctx->listen_fd, NULL, NULL);
	if (conn < 0)
		return NULL;

	const char *hello = "{\"type\":\"hello\",\"ver\":1,\"model\":\"UnitTest\",\"battery\":95,\"temp_c\":34.5}";
	assert(mcam_send_packet(conn, MCAM_PKT_CONTROL_JSON, 0, 1000, hello, (uint32_t)strlen(hello)));

	int16_t pcm[480];
	for (int i = 0; i < 480; i++)
		pcm[i] = (int16_t)(i * 10);
	assert(mcam_send_packet(conn, MCAM_PKT_AUDIO_PCM16, 1, 2000, pcm, sizeof(pcm)));

	assert(mcam_send_packet(conn, MCAM_PKT_VIDEO_H264, MCAM_FLAG_KEYFRAME,
	                        3000, ctx->h264_data, (uint32_t)ctx->h264_len));
	assert(mcam_send_packet(conn, MCAM_PKT_PONG, 0, 4000, NULL, 0));

	usleep(100000);
	close(conn);
	return NULL;
}

static uint8_t *generate_h264_stream(size_t *out_len)
{
	const char *env_path = getenv("MCAM_TEST_H264");
	FILE *fp = NULL;
	bool from_file = false;
	if (env_path && env_path[0]) {
		fp = fopen(env_path, "rb");
		from_file = true;
	} else {
		const char *cmd =
			"ffmpeg -loglevel error -f lavfi -i testsrc2=size=640x360:rate=30 "
			"-frames:v 5 -c:v libx264 -preset ultrafast -tune zerolatency "
			"-pix_fmt yuv420p -g 5 -x264-params repeat-headers=1 -f h264 pipe:1";
		fp = popen(cmd, "r");
	}
	assert(fp != NULL);

	size_t cap = 65536, len = 0;
	uint8_t *buf = (uint8_t *)malloc(cap);
	assert(buf != NULL);

	for (;;) {
		if (cap - len < 16384) {
			cap *= 2;
			buf = (uint8_t *)realloc(buf, cap);
			assert(buf != NULL);
		}
		size_t r = fread(buf + len, 1, 16384, fp);
		if (r == 0)
			break;
		len += r;
	}
	int rc = from_file ? fclose(fp) : pclose(fp);
	assert(rc == 0 && len > 256);
	*out_len = len;
	return buf;
}

static void test_tcp_and_decoder(void)
{
	size_t h264_len = 0;
	uint8_t *h264_buf = generate_h264_stream(&h264_len);
	printf("[INFO] Generated %zu bytes of 640x360 H.264 Annex-B test stream\n", h264_len);

	int lfd = socket(AF_INET, SOCK_STREAM, 0);
	assert(lfd >= 0);
	int one = 1;
	setsockopt(lfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));

	struct sockaddr_in addr;
	memset(&addr, 0, sizeof(addr));
	addr.sin_family = AF_INET;
	addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
	addr.sin_port = 0;
	assert(bind(lfd, (struct sockaddr *)&addr, sizeof(addr)) == 0);
	assert(listen(lfd, 1) == 0);

	socklen_t alen = sizeof(addr);
	assert(getsockname(lfd, (struct sockaddr *)&addr, &alen) == 0);
	int port = ntohs(addr.sin_port);

	struct srv_ctx ctx = { .listen_fd = lfd, .h264_data = h264_buf, .h264_len = h264_len };
	pthread_t tid;
	assert(pthread_create(&tid, NULL, mock_server_thread, &ctx) == 0);

	int cfd = mcam_tcp_connect("127.0.0.1", port, 2000);
	assert(cfd >= 0);

	mcam_decoder_t *dec = mcam_decoder_create();
	assert(dec != NULL);

	uint8_t *rx = NULL;
	size_t rx_cap = 0;
	volatile bool running = true;
	bool got_hello = false, got_audio = false, got_frame = false, got_pong = false;
	bool got_rot90 = false, got_rot180 = false, got_rot270_mirror = false;

	for (int i = 0; i < 8; i++) {
		mcam_header_t hdr;
		int rc = mcam_recv_packet(cfd, &hdr, &rx, &rx_cap, &running, 1500);
		if (rc <= 0)
			break;
		if (hdr.type == MCAM_PKT_CONTROL_JSON) {
			char model[64] = {0};
			assert(mcam_json_get_string((const char *)rx, "model", model, sizeof(model)));
			assert(strcmp(model, "UnitTest") == 0);
			got_hello = true;
		} else if (hdr.type == MCAM_PKT_AUDIO_PCM16) {
			assert(hdr.payload_len == 960);
			got_audio = true;
		} else if (hdr.type == MCAM_PKT_VIDEO_H264) {
			mcam_decoded_frame_t df;
			if (mcam_decoder_decode(dec, hdr.type, rx, hdr.payload_len, hdr.pts_us, 0, false, &df) == 1) {
				assert(df.width == 640 && df.height == 360);
				assert(!df.is_bt709); /* SD 640x360 */
				got_frame = true;
			}
			if (mcam_decoder_decode(dec, hdr.type, rx, hdr.payload_len, hdr.pts_us + 1, 90, false, &df) == 1) {
				assert(df.width == 360 && df.height == 640);
				assert(!df.is_bt709); /* rotated SD must stay BT.601 */
				got_rot90 = true;
			}
			if (mcam_decoder_decode(dec, hdr.type, rx, hdr.payload_len, hdr.pts_us + 2, 180, false, &df) == 1) {
				assert(df.width == 640 && df.height == 360);
				got_rot180 = true;
			}
			if (mcam_decoder_decode(dec, hdr.type, rx, hdr.payload_len, hdr.pts_us + 3, 270, true, &df) == 1) {
				assert(df.width == 360 && df.height == 640);
				got_rot270_mirror = true;
			}
		} else if (hdr.type == MCAM_PKT_PONG) {
			got_pong = true;
			break;
		}
	}

	assert(got_hello && got_audio && got_frame && got_rot90 && got_rot180 && got_rot270_mirror && got_pong);
	mcam_close_fd(&cfd);
	pthread_join(tid, NULL);
	close(lfd);
	mcam_decoder_destroy(dec);
	free(rx);
	free(h264_buf);
	printf("[PASS] TCP loopback + JSON + PCM16 audio + FFmpeg H.264 decode (0/90/180/270 + mirror)\n");
}

int main(void)
{
	test_protocol_roundtrip();
	test_plane_rotation_and_mirror_pixels();
	test_tcp_and_decoder();
	printf("ALL OBS PLUGIN TESTS PASSED!\n");
	return 0;
}
