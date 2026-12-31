#ifndef MCAM_PROTOCOL_H
#define MCAM_PROTOCOL_H

#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MCAM_MAGIC            0x4D43414Du /* "MCAM" */
#define MCAM_VERSION          1u
#define MCAM_HEADER_SIZE      20u
#define MCAM_MAX_PAYLOAD_LEN  (8u * 1024u * 1024u)

#define MCAM_DEFAULT_PORT     47470
#define MCAM_DISCOVERY_PORT   47471
#define MCAM_ADB_HOST         "127.0.0.1"
#define MCAM_ADB_PORT         5037
#define MCAM_PING_INTERVAL_MS 2000
#define MCAM_TIMEOUT_MS       6000

typedef enum mcam_pkt_type {
	MCAM_PKT_VIDEO_H264   = 0x01,
	MCAM_PKT_VIDEO_HEVC   = 0x02,
	MCAM_PKT_VIDEO_MJPEG  = 0x03,
	MCAM_PKT_AUDIO_PCM16  = 0x10,
	MCAM_PKT_CONTROL_JSON = 0x20,
	MCAM_PKT_PING         = 0x30,
	MCAM_PKT_PONG         = 0x31,
} mcam_pkt_type_t;

#define MCAM_FLAG_KEYFRAME     (1u << 0)
#define MCAM_FLAG_CODEC_CONFIG (1u << 1)
#define MCAM_FLAG_MIRRORED     (1u << 2)
#define MCAM_FLAG_ROT_SHIFT    3u
#define MCAM_FLAG_ROT_MASK     (0x3u << MCAM_FLAG_ROT_SHIFT) /* 0=0°, 1=90°, 2=180°, 3=270° CW */
#define MCAM_FLAG_CH_MASK      0x0003u

typedef struct mcam_header {
	uint32_t magic;
	uint8_t  version;
	uint8_t  type;
	uint16_t flags;
	uint32_t payload_len;
	uint64_t pts_us;
} mcam_header_t;

#define MCAM_LANDSCAPE_FOLLOW_PHONE 0
#define MCAM_LANDSCAPE_LOCK         1
#define MCAM_LANDSCAPE_UNLOCK       2

typedef struct mcam_config {
	char   camera[64];
	int    width;
	int    height;
	int    fps;
	int    bitrate_kbps;
	char   codec[16];      /* "h264", "hevc", "mjpeg" */
	bool   audio;
	int    audio_rate;
	int    audio_channels;
	char   antibanding[16]; /* "50hz", "60hz", "auto", "off" */
	bool   ae_lock;
	bool   af_lock;
	int    ev;             /* -12 .. +12 */
	char   wb[32];         /* "auto", "daylight", "cloudy", "tungsten", "fluorescent", "warm_fluorescent" */
	double zoom;           /* 1.0 .. 5.0 */
	bool   torch;
	int    rotation;       /* 0, 90, 180, 270 */
	bool   mirror;
	int    landscape_lock_mode; /* 0=follow phone (omit key), 1=force landscape, 2=auto-rotate */
} mcam_config_t;

static inline void mcam_pack_header(const mcam_header_t *hdr, uint8_t out[MCAM_HEADER_SIZE])
{
	out[0]  = (uint8_t)((hdr->magic >> 24) & 0xFFu);
	out[1]  = (uint8_t)((hdr->magic >> 16) & 0xFFu);
	out[2]  = (uint8_t)((hdr->magic >> 8)  & 0xFFu);
	out[3]  = (uint8_t)( hdr->magic        & 0xFFu);
	out[4]  = hdr->version;
	out[5]  = hdr->type;
	out[6]  = (uint8_t)((hdr->flags >> 8) & 0xFFu);
	out[7]  = (uint8_t)( hdr->flags       & 0xFFu);
	out[8]  = (uint8_t)((hdr->payload_len >> 24) & 0xFFu);
	out[9]  = (uint8_t)((hdr->payload_len >> 16) & 0xFFu);
	out[10] = (uint8_t)((hdr->payload_len >> 8)  & 0xFFu);
	out[11] = (uint8_t)( hdr->payload_len        & 0xFFu);
	out[12] = (uint8_t)((hdr->pts_us >> 56) & 0xFFu);
	out[13] = (uint8_t)((hdr->pts_us >> 48) & 0xFFu);
	out[14] = (uint8_t)((hdr->pts_us >> 40) & 0xFFu);
	out[15] = (uint8_t)((hdr->pts_us >> 32) & 0xFFu);
	out[16] = (uint8_t)((hdr->pts_us >> 24) & 0xFFu);
	out[17] = (uint8_t)((hdr->pts_us >> 16) & 0xFFu);
	out[18] = (uint8_t)((hdr->pts_us >> 8)  & 0xFFu);
	out[19] = (uint8_t)( hdr->pts_us        & 0xFFu);
}

static inline bool mcam_unpack_header(const uint8_t in[MCAM_HEADER_SIZE], mcam_header_t *hdr)
{
	hdr->magic = ((uint32_t)in[0] << 24) |
	             ((uint32_t)in[1] << 16) |
	             ((uint32_t)in[2] << 8)  |
	             ((uint32_t)in[3]);
	hdr->version = in[4];
	hdr->type    = in[5];
	hdr->flags   = (uint16_t)(((uint16_t)in[6] << 8) | (uint16_t)in[7]);
	hdr->payload_len = ((uint32_t)in[8]  << 24) |
	                   ((uint32_t)in[9]  << 16) |
	                   ((uint32_t)in[10] << 8)  |
	                   ((uint32_t)in[11]);
	hdr->pts_us = ((uint64_t)in[12] << 56) |
	              ((uint64_t)in[13] << 48) |
	              ((uint64_t)in[14] << 40) |
	              ((uint64_t)in[15] << 32) |
	              ((uint64_t)in[16] << 24) |
	              ((uint64_t)in[17] << 16) |
	              ((uint64_t)in[18] << 8)  |
	              ((uint64_t)in[19]);

	if (hdr->magic != MCAM_MAGIC)
		return false;
	if (hdr->version != MCAM_VERSION)
		return false;
	if (hdr->payload_len > MCAM_MAX_PAYLOAD_LEN)
		return false;
	return true;
}

#ifdef __cplusplus
}
#endif

#endif /* MCAM_PROTOCOL_H */
