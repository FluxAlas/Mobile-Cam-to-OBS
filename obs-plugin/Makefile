CC       ?= gcc
CFLAGS   ?= -std=c11 -O2 -Wall -Wextra -fPIC -D_GNU_SOURCE -D_FILE_OFFSET_BITS=64
LDFLAGS  ?= -shared -Wl,--as-needed

FLATPAK_OBS_DIR := /var/lib/flatpak/app/com.obsproject.Studio/current/active/files

ifeq ($(wildcard $(FLATPAK_OBS_DIR)/include/obs/obs-module.h),)
  # System OBS headers via pkg-config
  OBS_CFLAGS := $(shell pkg-config --cflags libobs libavcodec libavutil libswscale 2>/dev/null)
  OBS_LIBS   := $(shell pkg-config --libs libobs libavcodec libavutil libswscale 2>/dev/null)
else
  # Flatpak OBS 33.x SDK headers & libs — NO rpath hardcoded so plugin resolves /app/lib at runtime
  OBS_CFLAGS := -I$(FLATPAK_OBS_DIR)/include -I$(FLATPAK_OBS_DIR)/include/obs
  OBS_LIBS   := -L$(FLATPAK_OBS_DIR)/lib -lobs -lavcodec -lavutil -lswscale
endif

INCLUDES := -Isrc $(OBS_CFLAGS)
LIBS     := $(OBS_LIBS) -lpthread

BUILD_DIR := build
TARGET    := $(BUILD_DIR)/mobile-cam-to-obs.so

SRCS := src/plugin-main.c \
        src/mobile-cam-source.c \
        src/transport.c \
        src/decoder.c

OBJS := $(patsubst src/%.c,$(BUILD_DIR)/%.o,$(SRCS))

.PHONY: all clean test install

all: $(TARGET)

$(BUILD_DIR):
	mkdir -p $(BUILD_DIR)

$(BUILD_DIR)/%.o: src/%.c src/protocol.h src/transport.h src/decoder.h | $(BUILD_DIR)
	$(CC) $(CFLAGS) $(INCLUDES) -c $< -o $@

$(TARGET): $(OBJS)
	$(CC) $(LDFLAGS) -o $@ $(OBJS) $(LIBS)

test: tests/test_protocol_and_decoder
	@if [ -d "$(FLATPAK_OBS_DIR)" ] && command -v flatpak >/dev/null 2>&1; then \
		TMP_H264="$(CURDIR)/tests/.sample.h264"; \
		ffmpeg -y -loglevel error -f lavfi -i testsrc2=size=640x360:rate=30 \
			-frames:v 5 -c:v libx264 -preset ultrafast -tune zerolatency \
			-pix_fmt yuv420p -g 5 -x264-params repeat-headers=1 -f h264 "$$TMP_H264"; \
		flatpak run --command=sh com.obsproject.Studio -c "cd '$(CURDIR)' && MCAM_TEST_H264='$$TMP_H264' LD_LIBRARY_PATH=/app/lib ./tests/test_protocol_and_decoder"; \
		rm -f "$$TMP_H264"; \
	else \
		./tests/test_protocol_and_decoder; \
	fi

tests/test_protocol_and_decoder: tests/test_protocol_and_decoder.c src/transport.c src/decoder.c src/protocol.h src/transport.h src/decoder.h
	$(CC) $(CFLAGS) -Isrc $(OBS_CFLAGS) \
	    tests/test_protocol_and_decoder.c src/transport.c src/decoder.c \
	    -o $@ $(OBS_LIBS) -lpthread -Wl,--unresolved-symbols=ignore-in-shared-libs

install: all
	./install.sh

clean:
	rm -rf $(BUILD_DIR) tests/test_protocol_and_decoder
