#include "decoder.h"

#include <libavcodec/avcodec.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/pixfmt.h>
#include <libswscale/swscale.h>

#include <stdlib.h>
#include <string.h>

struct mcam_decoder {
	uint8_t            active_pkt_type;
	AVCodecContext    *ctx;
	AVPacket          *pkt;
	AVFrame           *frame;
	struct SwsContext *sws;
	int                sws_w;
	int                sws_h;
	enum AVPixelFormat sws_src_fmt;
	AVFrame           *conv_frame;
	uint8_t           *conv_buf;
	int                conv_buf_size;
	AVFrame           *rot_frame;
	uint8_t           *rot_buf;
	int                rot_buf_size;
	int                rot_w;
	int                rot_h;
};

static enum AVCodecID pkt_type_to_codec_id(uint8_t pkt_type)
{
	switch (pkt_type) {
	case MCAM_PKT_VIDEO_H264:
		return AV_CODEC_ID_H264;
	case MCAM_PKT_VIDEO_HEVC:
		return AV_CODEC_ID_HEVC;
	case MCAM_PKT_VIDEO_MJPEG:
		return AV_CODEC_ID_MJPEG;
	default:
		return AV_CODEC_ID_NONE;
	}
}

static int normalize_rotation(int rotation_deg)
{
	int r = rotation_deg % 360;
	if (r < 0)
		r += 360;
	if (r == 90 || r == 180 || r == 270)
		return r;
	return 0;
}

mcam_decoder_t *mcam_decoder_create(void)
{
	mcam_decoder_t *dec = (mcam_decoder_t *)calloc(1, sizeof(*dec));
	if (!dec)
		return NULL;
	dec->pkt = av_packet_alloc();
	dec->frame = av_frame_alloc();
	dec->conv_frame = av_frame_alloc();
	dec->rot_frame = av_frame_alloc();
	dec->sws_src_fmt = AV_PIX_FMT_NONE;
	if (!dec->pkt || !dec->frame || !dec->conv_frame || !dec->rot_frame) {
		mcam_decoder_destroy(dec);
		return NULL;
	}
	return dec;
}

static void close_codec(mcam_decoder_t *dec)
{
	if (dec->ctx) {
		avcodec_free_context(&dec->ctx);
		dec->ctx = NULL;
	}
	dec->active_pkt_type = 0;
}

static void free_buffers(mcam_decoder_t *dec)
{
	if (dec->sws) {
		sws_freeContext(dec->sws);
		dec->sws = NULL;
	}
	if (dec->conv_buf) {
		av_free(dec->conv_buf);
		dec->conv_buf = NULL;
	}
	if (dec->rot_buf) {
		av_free(dec->rot_buf);
		dec->rot_buf = NULL;
	}
	dec->conv_buf_size = 0;
	dec->rot_buf_size = 0;
	dec->sws_w = 0;
	dec->sws_h = 0;
	dec->rot_w = 0;
	dec->rot_h = 0;
	dec->sws_src_fmt = AV_PIX_FMT_NONE;
}

void mcam_decoder_reset(mcam_decoder_t *dec)
{
	if (!dec)
		return;
	if (dec->ctx)
		avcodec_flush_buffers(dec->ctx);
}

void mcam_decoder_destroy(mcam_decoder_t *dec)
{
	if (!dec)
		return;
	close_codec(dec);
	free_buffers(dec);
	if (dec->rot_frame)
		av_frame_free(&dec->rot_frame);
	if (dec->conv_frame)
		av_frame_free(&dec->conv_frame);
	if (dec->frame)
		av_frame_free(&dec->frame);
	if (dec->pkt)
		av_packet_free(&dec->pkt);
	free(dec);
}

static bool ensure_codec(mcam_decoder_t *dec, uint8_t pkt_type)
{
	if (dec->ctx && dec->active_pkt_type == pkt_type)
		return true;

	close_codec(dec);

	enum AVCodecID cid = pkt_type_to_codec_id(pkt_type);
	if (cid == AV_CODEC_ID_NONE)
		return false;

	const AVCodec *codec = avcodec_find_decoder(cid);
	if (!codec)
		return false;

	dec->ctx = avcodec_alloc_context3(codec);
	if (!dec->ctx)
		return false;

	dec->ctx->flags |= AV_CODEC_FLAG_LOW_DELAY;
	dec->ctx->flags2 |= AV_CODEC_FLAG2_FAST;
	dec->ctx->thread_count = 2;
	dec->ctx->thread_type = FF_THREAD_SLICE;

	if (avcodec_open2(dec->ctx, codec, NULL) < 0) {
		close_codec(dec);
		return false;
	}

	dec->active_pkt_type = pkt_type;
	return true;
}

static bool ensure_frame_buf(AVFrame *dst_frame, uint8_t **buf_ptr, int *buf_size_ptr,
                             int *cur_w, int *cur_h, int w, int h)
{
	int needed = av_image_get_buffer_size(AV_PIX_FMT_YUV420P, w, h, 32);
	if (needed <= 0)
		return false;

	if (*buf_ptr == NULL || *buf_size_ptr < needed || *cur_w != w || *cur_h != h) {
		if (*buf_ptr)
			av_free(*buf_ptr);
		*buf_ptr = (uint8_t *)av_malloc((size_t)needed);
		if (!*buf_ptr) {
			*buf_size_ptr = 0;
			return false;
		}
		*buf_size_ptr = needed;
		av_image_fill_arrays(dst_frame->data, dst_frame->linesize,
		                     *buf_ptr, AV_PIX_FMT_YUV420P, w, h, 32);
		dst_frame->width = w;
		dst_frame->height = h;
		dst_frame->format = AV_PIX_FMT_YUV420P;
		*cur_w = w;
		*cur_h = h;
	}
	return true;
}

static bool ensure_conv_buffer(mcam_decoder_t *dec, int w, int h,
                               enum AVPixelFormat src_fmt)
{
	if (!ensure_frame_buf(dec->conv_frame, &dec->conv_buf, &dec->conv_buf_size,
	                      &dec->sws_w, &dec->sws_h, w, h))
		return false;

	if (src_fmt != AV_PIX_FMT_YUV420P) {
		if (!dec->sws || dec->sws_src_fmt != src_fmt ||
		    dec->conv_frame->width != w || dec->conv_frame->height != h) {
			if (dec->sws)
				sws_freeContext(dec->sws);
			dec->sws = sws_getContext(w, h, src_fmt,
			                          w, h, AV_PIX_FMT_YUV420P,
			                          SWS_BILINEAR, NULL, NULL, NULL);
			if (!dec->sws)
				return false;
		}
	}
	dec->sws_src_fmt = src_fmt;
	return true;
}

void mcam_transform_plane(uint8_t *dst, int dst_ls,
                          const uint8_t *src, int src_ls,
                          int src_w, int src_h,
                          int rotation_deg, bool mirror)
{
	int rot = normalize_rotation(rotation_deg);
	if (rot == 0) {
		if (!mirror) {
			for (int dy = 0; dy < src_h; dy++)
				memcpy(dst + (size_t)dy * (size_t)dst_ls,
				       src + (size_t)dy * (size_t)src_ls, (size_t)src_w);
		} else {
			for (int dy = 0; dy < src_h; dy++) {
				const uint8_t *sr = src + (size_t)dy * (size_t)src_ls;
				uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
				for (int dx = 0; dx < src_w; dx++)
					dr[dx] = sr[src_w - 1 - dx];
			}
		}
		return;
	}

	if (rot == 180) {
		if (!mirror) {
			for (int dy = 0; dy < src_h; dy++) {
				const uint8_t *sr = src + (size_t)(src_h - 1 - dy) * (size_t)src_ls;
				uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
				for (int dx = 0; dx < src_w; dx++)
					dr[dx] = sr[src_w - 1 - dx];
			}
		} else {
			for (int dy = 0; dy < src_h; dy++) {
				memcpy(dst + (size_t)dy * (size_t)dst_ls,
				       src + (size_t)(src_h - 1 - dy) * (size_t)src_ls,
				       (size_t)src_w);
			}
		}
		return;
	}

	/* 90° or 270° CW swap dimensions: dst is (src_h x src_w) */
	int dst_w = src_h;
	int dst_h = src_w;
	if (rot == 90) {
		if (!mirror) {
			for (int dy = 0; dy < dst_h; dy++) {
				uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
				for (int dx = 0; dx < dst_w; dx++)
					dr[dx] = src[(size_t)(src_h - 1 - dx) * (size_t)src_ls + (size_t)dy];
			}
		} else {
			for (int dy = 0; dy < dst_h; dy++) {
				uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
				for (int dx = 0; dx < dst_w; dx++)
					dr[dx] = src[(size_t)dx * (size_t)src_ls + (size_t)dy];
			}
		}
		return;
	}

	/* rot == 270 */
	if (!mirror) {
		for (int dy = 0; dy < dst_h; dy++) {
			uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
			int sx = src_w - 1 - dy;
			for (int dx = 0; dx < dst_w; dx++)
				dr[dx] = src[(size_t)dx * (size_t)src_ls + (size_t)sx];
		}
	} else {
		for (int dy = 0; dy < dst_h; dy++) {
			uint8_t *dr = dst + (size_t)dy * (size_t)dst_ls;
			int sx = src_w - 1 - dy;
			for (int dx = 0; dx < dst_w; dx++)
				dr[dx] = src[(size_t)(src_h - 1 - dx) * (size_t)src_ls + (size_t)sx];
		}
	}
}

static bool detect_bt709(const AVFrame *f)
{
	if (f->colorspace == AVCOL_SPC_BT470BG || f->colorspace == AVCOL_SPC_SMPTE170M)
		return false;
	if (f->colorspace == AVCOL_SPC_BT709)
		return true;
	/* Check BEFORE rotation so rotated SD (e.g. 480x854) stays BT.601 */
	return (f->width >= 1280 || f->height >= 720);
}

static void fill_out_from_avframe(const AVFrame *f, mcam_pix_fmt_t fmt,
                                  bool full_range, bool is_bt709,
                                  mcam_decoded_frame_t *out)
{
	memset(out, 0, sizeof(*out));
	out->width = (uint32_t)f->width;
	out->height = (uint32_t)f->height;
	out->format = fmt;
	out->full_range = full_range;
	out->is_bt709 = is_bt709;

	int planes = (fmt == MCAM_PIX_NV12) ? 2 : 3;
	for (int i = 0; i < planes; i++) {
		out->data[i] = f->data[i];
		out->linesize[i] = (uint32_t)f->linesize[i];
	}
}

int mcam_decoder_decode(mcam_decoder_t *dec, uint8_t pkt_type,
                        const uint8_t *data, uint32_t size,
                        uint64_t pts_us, int rotation_deg, bool mirror,
                        mcam_decoded_frame_t *out_frame)
{
	if (!dec || !data || size == 0 || !out_frame)
		return -1;

	if (!ensure_codec(dec, pkt_type))
		return -1;

	av_packet_unref(dec->pkt);
	if (av_new_packet(dec->pkt, (int)size) < 0)
		return -1;
	memcpy(dec->pkt->data, data, size);
	dec->pkt->pts = (int64_t)pts_us;

	int send_rc = avcodec_send_packet(dec->ctx, dec->pkt);
	if (send_rc < 0 && send_rc != AVERROR(EAGAIN)) {
		av_packet_unref(dec->pkt);
		return -1;
	}

	int recv_rc = avcodec_receive_frame(dec->ctx, dec->frame);
	if (send_rc == AVERROR(EAGAIN)) {
		avcodec_send_packet(dec->ctx, dec->pkt);
	}
	av_packet_unref(dec->pkt);

	if (recv_rc == AVERROR(EAGAIN) || recv_rc == AVERROR_EOF)
		return 0;
	if (recv_rc < 0)
		return -1;

	AVFrame *f = dec->frame;
	int w = f->width;
	int h = f->height;
	int rot = normalize_rotation(rotation_deg);
	bool full_range = (f->color_range == AVCOL_RANGE_JPEG ||
	                   f->format == AV_PIX_FMT_YUVJ420P);
	bool is_bt709 = detect_bt709(f);

	/* Fast zero-copy path when no rotation or mirroring is needed */
	if (rot == 0 && !mirror) {
		if (f->format == AV_PIX_FMT_YUV420P || f->format == AV_PIX_FMT_YUVJ420P) {
			fill_out_from_avframe(f, MCAM_PIX_I420, full_range, is_bt709, out_frame);
			return 1;
		}
		if (f->format == AV_PIX_FMT_NV12) {
			fill_out_from_avframe(f, MCAM_PIX_NV12, full_range, is_bt709, out_frame);
			return 1;
		}
	}

	/* Ensure we have a YUV420P source frame before fused transform */
	const AVFrame *src_yuv = f;
	if (f->format != AV_PIX_FMT_YUV420P && f->format != AV_PIX_FMT_YUVJ420P) {
		if (!ensure_conv_buffer(dec, w, h, (enum AVPixelFormat)f->format))
			return -1;
		sws_scale(dec->sws, (const uint8_t *const *)f->data, f->linesize,
		          0, h, dec->conv_frame->data, dec->conv_frame->linesize);
		dec->conv_frame->colorspace = f->colorspace;
		src_yuv = dec->conv_frame;
	}

	if (rot == 0 && !mirror) {
		fill_out_from_avframe(src_yuv, MCAM_PIX_I420, full_range, is_bt709, out_frame);
		return 1;
	}

	int out_w = (rot == 90 || rot == 270) ? h : w;
	int out_h = (rot == 90 || rot == 270) ? w : h;
	if (!ensure_frame_buf(dec->rot_frame, &dec->rot_buf, &dec->rot_buf_size,
	                      &dec->rot_w, &dec->rot_h, out_w, out_h))
		return -1;

	mcam_transform_plane(dec->rot_frame->data[0], dec->rot_frame->linesize[0],
	                     src_yuv->data[0], src_yuv->linesize[0],
	                     w, h, rot, mirror);
	mcam_transform_plane(dec->rot_frame->data[1], dec->rot_frame->linesize[1],
	                     src_yuv->data[1], src_yuv->linesize[1],
	                     w / 2, h / 2, rot, mirror);
	mcam_transform_plane(dec->rot_frame->data[2], dec->rot_frame->linesize[2],
	                     src_yuv->data[2], src_yuv->linesize[2],
	                     w / 2, h / 2, rot, mirror);

	fill_out_from_avframe(dec->rot_frame, MCAM_PIX_I420, full_range, is_bt709, out_frame);
	return 1;
}
