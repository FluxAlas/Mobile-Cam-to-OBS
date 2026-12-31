#ifndef MCAM_DECODER_H
#define MCAM_DECODER_H

#include "protocol.h"

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum mcam_pix_fmt {
	MCAM_PIX_I420 = 0,
	MCAM_PIX_NV12 = 1,
} mcam_pix_fmt_t;

typedef struct mcam_decoded_frame {
	uint8_t       *data[4];
	uint32_t       linesize[4];
	uint32_t       width;
	uint32_t       height;
	mcam_pix_fmt_t format;
	bool           full_range;
	bool           is_bt709;
} mcam_decoded_frame_t;

typedef struct mcam_decoder mcam_decoder_t;

mcam_decoder_t *mcam_decoder_create(void);
void mcam_decoder_destroy(mcam_decoder_t *dec);
void mcam_decoder_reset(mcam_decoder_t *dec);

/*
 * Transform one planar image buffer: rotate clockwise by rotation_deg
 * (0, 90, 180, or 270) and optionally mirror horizontally after rotation.
 */
void mcam_transform_plane(uint8_t *dst, int dst_ls,
                          const uint8_t *src, int src_ls,
                          int src_w, int src_h,
                          int rotation_deg, bool mirror);

/*
 * Decode one MCAM video packet (H264, HEVC, or MJPEG).
 * If rotation_deg != 0 or mirror is true, output frame is rotated clockwise
 * and then horizontally mirrored into a reusable internal buffer.
 * Returned pointers remain valid until the next call to mcam_decoder_decode(),
 * mcam_decoder_reset(), or mcam_decoder_destroy().
 *
 * Returns:
 *   1 = decoded frame ready in *out_frame
 *   0 = packet accepted, no output frame ready yet
 *  -1 = decoding error
 */
int mcam_decoder_decode(mcam_decoder_t *dec, uint8_t pkt_type,
                        const uint8_t *data, uint32_t size,
                        uint64_t pts_us, int rotation_deg, bool mirror,
                        mcam_decoded_frame_t *out_frame);

#ifdef __cplusplus
}
#endif

#endif /* MCAM_DECODER_H */
