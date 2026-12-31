#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "transport.h"

#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

uint64_t mcam_now_us(void)
{
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (uint64_t)ts.tv_sec * 1000000ULL + (uint64_t)ts.tv_nsec / 1000ULL;
}

uint64_t mcam_now_ms(void)
{
	return mcam_now_us() / 1000ULL;
}

void mcam_close_fd(int *fd)
{
	if (fd && *fd >= 0) {
		close(*fd);
		*fd = -1;
	}
}

static void set_nodelay(int fd)
{
	int flag = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &flag, sizeof(flag));
	int rcvbuf = 2 * 1024 * 1024;
	setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcvbuf, sizeof(rcvbuf));
}

int mcam_tcp_connect(const char *host, int port, int timeout_ms)
{
	if (!host || !host[0] || port <= 0 || port > 65535)
		return -1;

	char port_str[16];
	snprintf(port_str, sizeof(port_str), "%d", port);

	struct addrinfo hints;
	memset(&hints, 0, sizeof(hints));
	hints.ai_family = AF_UNSPEC;
	hints.ai_socktype = SOCK_STREAM;

	struct addrinfo *res = NULL;
	if (getaddrinfo(host, port_str, &hints, &res) != 0)
		return -1;

	int fd = -1;
	for (struct addrinfo *ai = res; ai != NULL; ai = ai->ai_next) {
		fd = socket(ai->ai_family, ai->ai_socktype, ai->ai_protocol);
		if (fd < 0)
			continue;

		int flags = fcntl(fd, F_GETFL, 0);
		if (flags >= 0)
			fcntl(fd, F_SETFL, flags | O_NONBLOCK);

		int rc = connect(fd, ai->ai_addr, ai->ai_addrlen);
		if (rc == 0) {
			if (flags >= 0)
				fcntl(fd, F_SETFL, flags);
			set_nodelay(fd);
			break;
		}
		if (errno == EINPROGRESS) {
			struct pollfd pfd;
			pfd.fd = fd;
			pfd.events = POLLOUT;
			pfd.revents = 0;
			int pr = poll(&pfd, 1, timeout_ms > 0 ? timeout_ms : 1500);
			if (pr > 0) {
				int err = 0;
				socklen_t errlen = sizeof(err);
				if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &errlen) == 0 && err == 0) {
					if (flags >= 0)
						fcntl(fd, F_SETFL, flags);
					set_nodelay(fd);
					break;
				}
			}
		}

		close(fd);
		fd = -1;
	}

	freeaddrinfo(res);
	return fd;
}

static bool write_all_timeout(int fd, const uint8_t *data, size_t len, int timeout_ms)
{
	size_t sent = 0;
	uint64_t deadline = mcam_now_ms() + (uint64_t)(timeout_ms > 0 ? timeout_ms : 2000);

	while (sent < len) {
		uint64_t now = mcam_now_ms();
		if (now >= deadline)
			return false;
		int wait_ms = (int)(deadline - now);
		if (wait_ms > 250)
			wait_ms = 250;

		struct pollfd pfd = { .fd = fd, .events = POLLOUT, .revents = 0 };
		int pr = poll(&pfd, 1, wait_ms);
		if (pr < 0) {
			if (errno == EINTR)
				continue;
			return false;
		}
		if (pr == 0)
			continue;

		ssize_t n = send(fd, data + sent, len - sent, MSG_NOSIGNAL);
		if (n < 0) {
			if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)
				continue;
			return false;
		}
		if (n == 0)
			return false;
		sent += (size_t)n;
	}
	return true;
}

static int read_exact_poll(int fd, uint8_t *dst, size_t len,
                           const volatile bool *running, int timeout_ms)
{
	size_t got = 0;
	uint64_t deadline = mcam_now_ms() + (uint64_t)(timeout_ms > 0 ? timeout_ms : 1000);

	while (got < len) {
		if (running && !(*running))
			return -1;
		uint64_t now = mcam_now_ms();
		if (now >= deadline) {
			return got == 0 ? 0 : -1;
		}
		int wait_ms = (int)(deadline - now);
		if (wait_ms > 100)
			wait_ms = 100;

		struct pollfd pfd = { .fd = fd, .events = POLLIN, .revents = 0 };
		int pr = poll(&pfd, 1, wait_ms);
		if (pr < 0) {
			if (errno == EINTR)
				continue;
			return -1;
		}
		if (pr == 0)
			continue;

		ssize_t n = recv(fd, dst + got, len - got, 0);
		if (n < 0) {
			if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)
				continue;
			return -1;
		}
		if (n == 0)
			return -1;
		got += (size_t)n;
	}
	return 1;
}

bool mcam_send_packet(int fd, uint8_t type, uint16_t flags, uint64_t pts_us,
                      const void *payload, uint32_t payload_len)
{
	if (fd < 0 || payload_len > MCAM_MAX_PAYLOAD_LEN)
		return false;

	mcam_header_t hdr;
	hdr.magic = MCAM_MAGIC;
	hdr.version = MCAM_VERSION;
	hdr.type = type;
	hdr.flags = flags;
	hdr.payload_len = payload_len;
	hdr.pts_us = pts_us;

	uint8_t raw[MCAM_HEADER_SIZE];
	mcam_pack_header(&hdr, raw);
	if (!write_all_timeout(fd, raw, sizeof(raw), 2000))
		return false;
	if (payload_len > 0 && payload != NULL) {
		if (!write_all_timeout(fd, (const uint8_t *)payload, payload_len, 2500))
			return false;
	}
	return true;
}

int mcam_recv_packet(int fd, mcam_header_t *hdr_out, uint8_t **buf,
                     size_t *buf_cap, const volatile bool *running,
                     int timeout_ms)
{
	if (fd < 0 || !hdr_out || !buf || !buf_cap)
		return -1;

	uint8_t raw[MCAM_HEADER_SIZE];
	int rc = read_exact_poll(fd, raw, sizeof(raw), running, timeout_ms);
	if (rc <= 0)
		return rc;

	if (!mcam_unpack_header(raw, hdr_out))
		return -1;

	if (hdr_out->payload_len > 0) {
		size_t needed = (size_t)hdr_out->payload_len + 1u; /* +1 for optional NUL */
		if (needed > *buf_cap) {
			uint8_t *new_buf = (uint8_t *)realloc(*buf, needed);
			if (!new_buf)
				return -1;
			*buf = new_buf;
			*buf_cap = needed;
		}
		int prc = read_exact_poll(fd, *buf, hdr_out->payload_len, running, 4000);
		if (prc != 1)
			return -1;
		(*buf)[hdr_out->payload_len] = '\0';
	} else if (*buf && *buf_cap > 0) {
		(*buf)[0] = '\0';
	}

	return 1;
}

/* ---------- ADB daemon raw socket helpers ---------- */

static bool adb_send_cmd(int fd, const char *cmd)
{
	size_t len = strlen(cmd);
	if (len > 0xFFFFu)
		return false;
	char prefix[5];
	snprintf(prefix, sizeof(prefix), "%04zx", len);
	return write_all_timeout(fd, (const uint8_t *)prefix, 4, 1500) &&
	       write_all_timeout(fd, (const uint8_t *)cmd, len, 1500);
}

static bool adb_expect_okay(int fd)
{
	uint8_t status[4];
	if (read_exact_poll(fd, status, 4, NULL, 1500) != 1)
		return false;
	return memcmp(status, "OKAY", 4) == 0;
}

static bool spawn_adb_start_server(void)
{
	const char *home = getenv("HOME");
	char user_adb[512];
	snprintf(user_adb, sizeof(user_adb), "%s/.local/bin/adb", home ? home : "");

	bool in_flatpak = (access("/.flatpak-info", F_OK) == 0);
	const char *argv_flatpak[] = {
		"flatpak-spawn", "--host", user_adb, "start-server", NULL
	};
	const char *argv_flatpak_sys[] = {
		"flatpak-spawn", "--host", "adb", "start-server", NULL
	};
	const char *argv_user[] = {
		user_adb, "start-server", NULL
	};
	const char *argv_sys[] = {
		"adb", "start-server", NULL
	};

	const char *const *attempts[4];
	int n_attempts = 0;
	if (in_flatpak) {
		attempts[n_attempts++] = argv_flatpak;
		attempts[n_attempts++] = argv_flatpak_sys;
	} else {
		attempts[n_attempts++] = argv_user;
		attempts[n_attempts++] = argv_sys;
	}

	for (int i = 0; i < n_attempts; i++) {
		pid_t pid = fork();
		if (pid == 0) {
			int devnull = open("/dev/null", O_WRONLY);
			if (devnull >= 0) {
				dup2(devnull, STDOUT_FILENO);
				dup2(devnull, STDERR_FILENO);
				close(devnull);
			}
			execvp(attempts[i][0], (char *const *)attempts[i]);
			_exit(127);
		} else if (pid > 0) {
			int wstatus = 0;
			bool exited = false;
			uint64_t deadline = mcam_now_ms() + 4000;
			while (mcam_now_ms() < deadline) {
				pid_t w = waitpid(pid, &wstatus, WNOHANG);
				if (w == pid) {
					exited = true;
					break;
				}
				struct timespec sl = { .tv_sec = 0, .tv_nsec = 50000000L };
				nanosleep(&sl, NULL);
			}
			if (!exited) {
				kill(pid, SIGKILL);
				waitpid(pid, &wstatus, 0);
				continue;
			}
			if (WIFEXITED(wstatus) && WEXITSTATUS(wstatus) == 0)
				return true;
		}
	}
	return false;
}

bool mcam_adb_ensure_server(void)
{
	int fd = mcam_tcp_connect(MCAM_ADB_HOST, MCAM_ADB_PORT, 350);
	if (fd >= 0) {
		close(fd);
		return true;
	}
	spawn_adb_start_server();
	for (int i = 0; i < 6; i++) {
		fd = mcam_tcp_connect(MCAM_ADB_HOST, MCAM_ADB_PORT, 300);
		if (fd >= 0) {
			close(fd);
			return true;
		}
		struct timespec sl = { .tv_sec = 0, .tv_nsec = 150000000L };
		nanosleep(&sl, NULL);
	}
	return false;
}

int mcam_adb_list_devices(mcam_device_info_t *out, int max_out)
{
	if (!out || max_out <= 0)
		return 0;

	if (!mcam_adb_ensure_server())
		return 0;

	int fd = mcam_tcp_connect(MCAM_ADB_HOST, MCAM_ADB_PORT, 600);
	if (fd < 0)
		return 0;

	int count = 0;
	if (!adb_send_cmd(fd, "host:devices") || !adb_expect_okay(fd)) {
		close(fd);
		return 0;
	}

	uint8_t len_hex[5];
	if (read_exact_poll(fd, len_hex, 4, NULL, 1000) != 1) {
		close(fd);
		return 0;
	}
	len_hex[4] = '\0';
	unsigned long payload_len = strtoul((char *)len_hex, NULL, 16);
	if (payload_len == 0 || payload_len > 65536) {
		close(fd);
		return 0;
	}

	char *text = (char *)malloc(payload_len + 1);
	if (!text) {
		close(fd);
		return 0;
	}
	if (read_exact_poll(fd, (uint8_t *)text, payload_len, NULL, 1000) != 1) {
		free(text);
		close(fd);
		return 0;
	}
	text[payload_len] = '\0';
	close(fd);

	char *saveptr = NULL;
	for (char *line = strtok_r(text, "\r\n", &saveptr);
	     line && count < max_out;
	     line = strtok_r(NULL, "\r\n", &saveptr)) {
		char *tab = strchr(line, '\t');
		if (!tab)
			continue;
		*tab = '\0';
		char *state = tab + 1;
		while (*state == ' ')
			state++;
		if (strcmp(state, "device") != 0)
			continue;

		mcam_device_info_t *d = &out[count++];
		memset(d, 0, sizeof(*d));
		d->type = MCAM_CONN_USB_ADB;
		d->port = MCAM_DEFAULT_PORT;
		snprintf(d->id, sizeof(d->id), "%s", line);
		snprintf(d->label, sizeof(d->label), "USB: %s", line);
	}

	free(text);
	return count;
}

int mcam_adb_connect_tcp(const char *serial, int port, int timeout_ms)
{
	if (!mcam_adb_ensure_server())
		return -1;

	int fd = mcam_tcp_connect(MCAM_ADB_HOST, MCAM_ADB_PORT, timeout_ms > 0 ? timeout_ms : 1500);
	if (fd < 0)
		return -1;

	char cmd[256];
	if (serial && serial[0] && strcmp(serial, "auto") != 0) {
		snprintf(cmd, sizeof(cmd), "host:transport:%s", serial);
	} else {
		snprintf(cmd, sizeof(cmd), "host:transport-usb");
	}

	if (!adb_send_cmd(fd, cmd) || !adb_expect_okay(fd)) {
		close(fd);
		return -1;
	}

	snprintf(cmd, sizeof(cmd), "tcp:%d", port > 0 ? port : MCAM_DEFAULT_PORT);
	if (!adb_send_cmd(fd, cmd) || !adb_expect_okay(fd)) {
		close(fd);
		return -1;
	}

	set_nodelay(fd);
	return fd;
}

/* ---------- Minimal JSON helpers ---------- */

static const char *find_json_key_value(const char *json, const char *key)
{
	if (!json || !key)
		return NULL;
	char needle[128];
	snprintf(needle, sizeof(needle), "\"%s\"", key);
	const char *p = json;
	while ((p = strstr(p, needle)) != NULL) {
		const char *after = p + strlen(needle);
		while (*after && isspace((unsigned char)*after))
			after++;
		if (*after == ':') {
			after++;
			while (*after && isspace((unsigned char)*after))
				after++;
			return after;
		}
		p = after;
	}
	return NULL;
}

bool mcam_json_get_string(const char *json, const char *key, char *out, size_t out_size)
{
	if (!out || out_size == 0)
		return false;
	const char *val = find_json_key_value(json, key);
	if (!val || *val != '"')
		return false;
	val++;
	size_t i = 0;
	while (*val && *val != '"' && i + 1 < out_size) {
		if (*val == '\\' && val[1]) {
			val++;
		}
		out[i++] = *val++;
	}
	out[i] = '\0';
	return true;
}

bool mcam_json_get_int(const char *json, const char *key, int *out)
{
	const char *val = find_json_key_value(json, key);
	if (!val || !out)
		return false;
	char *end = NULL;
	long v = strtol(val, &end, 10);
	if (end == val)
		return false;
	*out = (int)v;
	return true;
}

bool mcam_json_get_double(const char *json, const char *key, double *out)
{
	const char *val = find_json_key_value(json, key);
	if (!val || !out)
		return false;
	char *end = NULL;
	double v = strtod(val, &end);
	if (end == val)
		return false;
	*out = v;
	return true;
}

static void json_escape(const char *in, char *out, size_t out_size)
{
	size_t j = 0;
	for (size_t i = 0; in && in[i] && j + 2 < out_size; i++) {
		char c = in[i];
		if (c == '"' || c == '\\') {
			out[j++] = '\\';
			out[j++] = c;
		} else if ((unsigned char)c >= 0x20) {
			out[j++] = c;
		}
	}
	out[j] = '\0';
}

int mcam_format_config_json(const mcam_config_t *cfg, char *out, size_t out_size)
{
	char cam_esc[128], codec_esc[32], ab_esc[32], wb_esc[64];
	json_escape(cfg->camera[0] ? cfg->camera : "back", cam_esc, sizeof(cam_esc));
	json_escape(cfg->codec[0] ? cfg->codec : "h264", codec_esc, sizeof(codec_esc));
	json_escape(cfg->antibanding[0] ? cfg->antibanding : "50hz", ab_esc, sizeof(ab_esc));
	json_escape(cfg->wb[0] ? cfg->wb : "auto", wb_esc, sizeof(wb_esc));

	const char *lock_suffix = "";
	if (cfg->landscape_lock_mode == MCAM_LANDSCAPE_LOCK)
		lock_suffix = ",\"landscape_lock\":true";
	else if (cfg->landscape_lock_mode == MCAM_LANDSCAPE_UNLOCK)
		lock_suffix = ",\"landscape_lock\":false";

	return snprintf(
		out, out_size,
		"{\"cmd\":\"configure\",\"camera\":\"%s\",\"width\":%d,\"height\":%d,"
		"\"fps\":%d,\"bitrate_kbps\":%d,\"codec\":\"%s\","
		"\"audio\":%s,\"audio_rate\":%d,\"audio_channels\":%d,"
		"\"antibanding\":\"%s\",\"ae_lock\":%s,\"af_lock\":%s,"
		"\"ev\":%d,\"wb\":\"%s\",\"zoom\":%.2f,\"torch\":%s,"
		"\"rotation\":%d,\"mirror\":%s%s}",
		cam_esc, cfg->width, cfg->height, cfg->fps, cfg->bitrate_kbps,
		codec_esc,
		cfg->audio ? "true" : "false",
		cfg->audio_rate > 0 ? cfg->audio_rate : 48000,
		cfg->audio_channels == 2 ? 2 : 1,
		ab_esc,
		cfg->ae_lock ? "true" : "false",
		cfg->af_lock ? "true" : "false",
		cfg->ev, wb_esc, cfg->zoom >= 1.0 ? cfg->zoom : 1.0,
		cfg->torch ? "true" : "false",
		cfg->rotation,
		cfg->mirror ? "true" : "false",
		lock_suffix);
}

/* ---------- Wi-Fi UDP discovery ---------- */

int mcam_wifi_discover_devices(int timeout_ms, mcam_device_info_t *out, int max_out)
{
	if (!out || max_out <= 0)
		return 0;

	int fd = socket(AF_INET, SOCK_DGRAM, 0);
	if (fd < 0)
		return 0;

	int one = 1;
	setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
#ifdef SO_REUSEPORT
	setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &one, sizeof(one));
#endif

	struct sockaddr_in addr;
	memset(&addr, 0, sizeof(addr));
	addr.sin_family = AF_INET;
	addr.sin_addr.s_addr = htonl(INADDR_ANY);
	addr.sin_port = htons(MCAM_DISCOVERY_PORT);

	if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
		close(fd);
		return 0;
	}

	int count = 0;
	uint64_t deadline = mcam_now_ms() + (uint64_t)(timeout_ms > 0 ? timeout_ms : 1200);

	while (mcam_now_ms() < deadline && count < max_out) {
		int wait_ms = (int)(deadline - mcam_now_ms());
		if (wait_ms > 200)
			wait_ms = 200;

		struct pollfd pfd = { .fd = fd, .events = POLLIN, .revents = 0 };
		int pr = poll(&pfd, 1, wait_ms);
		if (pr <= 0)
			continue;

		char buf[1024];
		struct sockaddr_in src;
		socklen_t srclen = sizeof(src);
		ssize_t n = recvfrom(fd, buf, sizeof(buf) - 1, 0,
		                     (struct sockaddr *)&src, &srclen);
		if (n <= 0)
			continue;
		buf[n] = '\0';

		char app[64] = {0};
		if (!mcam_json_get_string(buf, "app", app, sizeof(app)) ||
		    strcmp(app, "MobileCamToOBS") != 0)
			continue;

		char name[96] = "Android Phone";
		mcam_json_get_string(buf, "name", name, sizeof(name));
		int port = MCAM_DEFAULT_PORT;
		mcam_json_get_int(buf, "port", &port);
		if (port <= 0 || port > 65535)
			port = MCAM_DEFAULT_PORT;

		char ip[INET_ADDRSTRLEN] = {0};
		inet_ntop(AF_INET, &src.sin_addr, ip, sizeof(ip));
		if (!ip[0])
			continue;

		bool dup = false;
		for (int i = 0; i < count; i++) {
			if (strcmp(out[i].id, ip) == 0 && out[i].port == port) {
				dup = true;
				break;
			}
		}
		if (dup)
			continue;

		mcam_device_info_t *d = &out[count++];
		memset(d, 0, sizeof(*d));
		d->type = MCAM_CONN_WIFI_AUTO;
		d->port = port;
		snprintf(d->id, sizeof(d->id), "%s", ip);
		snprintf(d->label, sizeof(d->label), "Wi-Fi: %s (%s:%d)", name, ip, port);
	}

	close(fd);
	return count;
}
