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

mcam_decoder_t *mcam_decoder_create(void)
{
	mcam_decoder_t *dec = (mcam_decoder_t *)calloc(1, sizeof(*dec));
	if (!dec)
		return NULL;
	dec->pkt = av_packet_alloc();
	dec->frame = av_frame_alloc();
	dec->conv_frame = av_frame_alloc();
	dec->sws_src_fmt = AV_PIX_FMT_NONE;
	if (!dec->pkt || !dec->frame || !dec->conv_frame) {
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

static void free_conv(mcam_decoder_t *dec)
{
	if (dec->sws) {
		sws_freeContext(dec->sws);
		dec->sws = NULL;
	}
	if (dec->conv_buf) {
		av_free(dec->conv_buf);
		dec->conv_buf = NULL;
	}
	dec->conv_buf_size = 0;
	dec->sws_w = 0;
	dec->sws_h = 0;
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
	free_conv(dec);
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

static bool ensure_conv_buffer(mcam_decoder_t *dec, int w, int h,
                               enum AVPixelFormat src_fmt)
{
	int needed = av_image_get_buffer_size(AV_PIX_FMT_YUV420P, w, h, 32);
	if (needed <= 0)
		return false;

	if (dec->conv_buf == NULL || dec->conv_buf_size < needed ||
	    dec->sws_w != w || dec->sws_h != h) {
		if (dec->conv_buf)
			av_free(dec->conv_buf);
		dec->conv_buf = (uint8_t *)av_malloc((size_t)needed);
		if (!dec->conv_buf) {
			dec->conv_buf_size = 0;
			return false;
		}
		dec->conv_buf_size = needed;
		av_image_fill_arrays(dec->conv_frame->data, dec->conv_frame->linesize,
		                     dec->conv_buf, AV_PIX_FMT_YUV420P, w, h, 32);
		dec->conv_frame->width = w;
		dec->conv_frame->height = h;
		dec->conv_frame->format = AV_PIX_FMT_YUV420P;
	}

	if (src_fmt != AV_PIX_FMT_YUV420P) {
		if (!dec->sws || dec->sws_w != w || dec->sws_h != h ||
		    dec->sws_src_fmt != src_fmt) {
			if (dec->sws)
				sws_freeContext(dec->sws);
			dec->sws = sws_getContext(w, h, src_fmt,
			                          w, h, AV_PIX_FMT_YUV420P,
			                          SWS_BILINEAR, NULL, NULL, NULL);
			if (!dec->sws)
				return false;
		}
	}

	dec->sws_w = w;
	dec->sws_h = h;
	dec->sws_src_fmt = src_fmt;
	return true;
}

static void mirror_copy_plane(uint8_t *dst, int dst_ls,
                              const uint8_t *src, int src_ls,
                              int w, int h)
{
	for (int y = 0; y < h; y++) {
		const uint8_t *sr = src + (size_t)y * (size_t)src_ls;
		uint8_t *dr = dst + (size_t)y * (size_t)dst_ls;
		for (int x = 0; x < w; x++)
			dr[x] = sr[w - 1 - x];
	}
}

static void mirror_inplace_plane(uint8_t *buf, int ls, int w, int h)
{
	for (int y = 0; y < h; y++) {
		uint8_t *row = buf + (size_t)y * (size_t)ls;
		int l = 0, r = w - 1;
		while (l < r) {
			uint8_t tmp = row[l];
			row[l] = row[r];
			row[r] = tmp;
			l++;
			r--;
		}
	}
}

static void fill_out_from_avframe(const AVFrame *f, mcam_pix_fmt_t fmt,
                                  bool full_range, mcam_decoded_frame_t *out)
{
	memset(out, 0, sizeof(*out));
	out->width = (uint32_t)f->width;
	out->height = (uint32_t)f->height;
	out->format = fmt;
	out->full_range = full_range;
	out->is_bt709 = (f->height >= 720);
	if (f->colorspace == AVCOL_SPC_BT470BG || f->colorspace == AVCOL_SPC_SMPTE170M)
		out->is_bt709 = false;
	else if (f->colorspace == AVCOL_SPC_BT709)
		out->is_bt709 = true;

	int planes = (fmt == MCAM_PIX_NV12) ? 2 : 3;
	for (int i = 0; i < planes; i++) {
		out->data[i] = f->data[i];
		out->linesize[i] = (uint32_t)f->linesize[i];
	}
}

int mcam_decoder_decode(mcam_decoder_t *dec, uint8_t pkt_type,
                        const uint8_t *data, uint32_t size,
                        uint64_t pts_us, bool mirror,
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
	bool full_range = (f->color_range == AVCOL_RANGE_JPEG ||
	                   f->format == AV_PIX_FMT_YUVJ420P);

	if ((f->format == AV_PIX_FMT_YUV420P || f->format == AV_PIX_FMT_YUVJ420P) && !mirror) {
		fill_out_from_avframe(f, MCAM_PIX_I420, full_range, out_frame);
		return 1;
	}
	if (f->format == AV_PIX_FMT_NV12 && !mirror) {
		fill_out_from_avframe(f, MCAM_PIX_NV12, full_range, out_frame);
		return 1;
	}

	/* Convert to I420 (or mirror directly into conv_frame) */
	if (f->format == AV_PIX_FMT_YUV420P || f->format == AV_PIX_FMT_YUVJ420P) {
		if (!ensure_conv_buffer(dec, w, h, AV_PIX_FMT_YUV420P))
			return -1;
		mirror_copy_plane(dec->conv_frame->data[0], dec->conv_frame->linesize[0],
		                  f->data[0], f->linesize[0], w, h);
		mirror_copy_plane(dec->conv_frame->data[1], dec->conv_frame->linesize[1],
		                  f->data[1], f->linesize[1], w / 2, h / 2);
		mirror_copy_plane(dec->conv_frame->data[2], dec->conv_frame->linesize[2],
		                  f->data[2], f->linesize[2], w / 2, h / 2);
		dec->conv_frame->colorspace = f->colorspace;
		fill_out_from_avframe(dec->conv_frame, MCAM_PIX_I420, full_range, out_frame);
		return 1;
	}

	if (!ensure_conv_buffer(dec, w, h, (enum AVPixelFormat)f->format))
		return -1;

	sws_scale(dec->sws, (const uint8_t *const *)f->data, f->linesize,
	          0, h, dec->conv_frame->data, dec->conv_frame->linesize);

	if (mirror) {
		mirror_inplace_plane(dec->conv_frame->data[0], dec->conv_frame->linesize[0], w, h);
		mirror_inplace_plane(dec->conv_frame->data[1], dec->conv_frame->linesize[1], w / 2, h / 2);
		mirror_inplace_plane(dec->conv_frame->data[2], dec->conv_frame->linesize[2], w / 2, h / 2);
	}

	dec->conv_frame->colorspace = f->colorspace;
	fill_out_from_avframe(dec->conv_frame, MCAM_PIX_I420, full_range, out_frame);
	return 1;
}
