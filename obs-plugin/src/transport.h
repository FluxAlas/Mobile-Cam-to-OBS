#ifndef MCAM_TRANSPORT_H
#define MCAM_TRANSPORT_H

#include "protocol.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum mcam_conn_type {
	MCAM_CONN_USB_ADB     = 0,
	MCAM_CONN_WIFI_AUTO   = 1,
	MCAM_CONN_WIFI_MANUAL = 2,
} mcam_conn_type_t;

typedef struct mcam_device_info {
	mcam_conn_type_t type;
	char id[128];     /* ADB serial or IP address */
	char label[160];  /* Human-readable display label */
	int  port;
} mcam_device_info_t;

/* Monotonic clock in microseconds and milliseconds. */
uint64_t mcam_now_us(void);
uint64_t mcam_now_ms(void);

/* Ensure host ADB daemon is listening on 127.0.0.1:5037 (best effort). */
bool mcam_adb_ensure_server(void);

/* List connected ADB USB devices in "device" state. Returns count stored. */
int mcam_adb_list_devices(mcam_device_info_t *out, int max_out);

/* Connect via ADB daemon directly to phone TCP port (no adb forward required). */
int mcam_adb_connect_tcp(const char *serial, int port, int timeout_ms);

/* Listen for UDP discovery beacons on MCAM_DISCOVERY_PORT for timeout_ms. */
int mcam_wifi_discover_devices(int timeout_ms, mcam_device_info_t *out, int max_out);

/* Open a TCP connection with TCP_NODELAY=1 and non-blocking connect timeout. */
int mcam_tcp_connect(const char *host, int port, int timeout_ms);

/* Send a framed MCAM packet over TCP. Returns true on success. */
bool mcam_send_packet(int fd, uint8_t type, uint16_t flags, uint64_t pts_us,
                      const void *payload, uint32_t payload_len);

/*
 * Receive a framed MCAM packet.
 * Returns:
 *   1 = packet received into *buf (resized via realloc if needed)
 *   0 = timeout (no full packet within timeout_ms)
 *  -1 = error, EOF, malformed header, or *running became false
 */
int mcam_recv_packet(int fd, mcam_header_t *hdr_out, uint8_t **buf,
                     size_t *buf_cap, const volatile bool *running,
                     int timeout_ms);

/* Close socket descriptor safely if >= 0. */
void mcam_close_fd(int *fd);

/* Serialize mcam_config_t to a compact JSON string ("configure" command). */
int mcam_format_config_json(const mcam_config_t *cfg, char *out, size_t out_size);

/* Minimal JSON string/number extractors for discovery & telemetry messages. */
bool mcam_json_get_string(const char *json, const char *key, char *out, size_t out_size);
bool mcam_json_get_int(const char *json, const char *key, int *out);
bool mcam_json_get_double(const char *json, const char *key, double *out);

#ifdef __cplusplus
}
#endif

#endif /* MCAM_TRANSPORT_H */
