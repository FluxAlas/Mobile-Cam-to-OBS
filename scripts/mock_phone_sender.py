#!/usr/bin/env python3
"""Mock Android phone sender implementing MCAM v1 over TCP + UDP beacon.

Generates a real H.264 Annex-B test pattern using ffmpeg so the OBS Studio
plugin can be verified end-to-end without a physical phone attached.
"""

import argparse
import json
import math
import socket
import struct
import subprocess
import threading
import time

MCAM_MAGIC = 0x4D43414D
MCAM_VERSION = 1
PKT_VIDEO_H264 = 0x01
PKT_AUDIO_PCM16 = 0x10
PKT_CONTROL_JSON = 0x20
PKT_PING = 0x30
PKT_PONG = 0x31
FLAG_KEYFRAME = 0x0001


def pack_packet(pkt_type: int, flags: int, pts_us: int, payload: bytes) -> bytes:
    header = struct.pack(">IBBHIQ", MCAM_MAGIC, MCAM_VERSION, pkt_type, flags, len(payload), pts_us)
    return header + payload


def beacon_loop(stop_event: threading.Event, port: int, name: str):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    payload = json.dumps({
        "app": "MobileCamToOBS",
        "ver": 1,
        "name": name,
        "port": port,
        "cameras": ["back", "front"],
    }).encode("utf-8")
    while not stop_event.is_set():
        try:
            sock.sendto(payload, ("255.255.255.255", 47471))
            sock.sendto(payload, ("127.0.0.1", 47471))
        except OSError:
            pass
        stop_event.wait(2.0)
    sock.close()


def split_annexb_access_units(stream):
    """Yield raw H.264 Annex-B chunks grouped by IDR/non-IDR frame start codes."""
    buf = bytearray()
    chunk_size = 65536
    while True:
        data = stream.read(chunk_size)
        if not data:
            break
        buf.extend(data)
        while True:
            # Find first start code (00 00 00 01)
            pos1 = buf.find(b"\x00\x00\x00\x01")
            if pos1 < 0:
                break
            pos2 = buf.find(b"\x00\x00\x00\x01", pos1 + 4)
            if pos2 < 0:
                break
            unit = bytes(buf[pos1:pos2])
            del buf[:pos2]
            if unit:
                yield unit
    if buf:
        yield bytes(buf)


def handle_client(conn: socket.socket, width: int, height: int, fps: int, send_audio: bool):
    conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    send_lock = threading.Lock()
    stop_event = threading.Event()

    def send_pkt(pkt_type: int, flags: int, pts_us: int, payload: bytes) -> bool:
        pkt = pack_packet(pkt_type, flags, pts_us, payload)
        try:
            with send_lock:
                conn.sendall(pkt)
            return True
        except OSError:
            return False

    hello = json.dumps({
        "type": "hello",
        "ver": 1,
        "model": "Mock Phone (FFmpeg)",
        "cameras": ["0:back", "1:front"],
        "battery": 100,
        "temp_c": 31.0,
    }).encode("utf-8")
    send_pkt(PKT_CONTROL_JSON, 0, int(time.monotonic() * 1e6), hello)

    def rx_loop():
        conn.settimeout(0.5)
        try:
            while not stop_event.is_set():
                try:
                    hdr = bytearray()
                    while len(hdr) < 20 and not stop_event.is_set():
                        part = conn.recv(20 - len(hdr))
                        if not part:
                            stop_event.set()
                            return
                        hdr.extend(part)
                    if len(hdr) < 20:
                        break
                    magic, ver, ptype, _flags, plen, pts = struct.unpack(">IBBHIQ", hdr)
                    if magic != MCAM_MAGIC or ver != MCAM_VERSION or plen > 8 * 1024 * 1024:
                        break
                    payload = bytearray()
                    while len(payload) < plen and not stop_event.is_set():
                        part = conn.recv(plen - len(payload))
                        if not part:
                            stop_event.set()
                            return
                        payload.extend(part)
                    if ptype == PKT_PING:
                        send_pkt(PKT_PONG, 0, pts, b"")
                    elif ptype == PKT_CONTROL_JSON:
                        print(f"[mock] RX control: {payload.decode('utf-8', errors='replace')}")
                except socket.timeout:
                    continue
        finally:
            stop_event.set()

    rx_thread = threading.Thread(target=rx_loop, daemon=True)
    rx_thread.start()

    def audio_loop():
        phase = 0.0
        freq = 440.0
        rate = 48000
        samples = 960  # 20ms
        while not stop_event.is_set():
            pcm = bytearray(samples * 2)
            for i in range(samples):
                val = int(math.sin(phase) * 3000.0)
                struct.pack_into("<h", pcm, i * 2, val)
                phase += 2.0 * math.pi * freq / rate
            if not send_pkt(PKT_AUDIO_PCM16, 1, int(time.monotonic() * 1e6), bytes(pcm)):
                break
            time.sleep(0.02)

    if send_audio:
        threading.Thread(target=audio_loop, daemon=True).start()

    cmd = [
        "ffmpeg", "-loglevel", "error",
        "-re",
        "-f", "lavfi",
        "-i", f"testsrc2=size={width}x{height}:rate={fps}",
        "-c:v", "libx264",
        "-preset", "ultrafast",
        "-tune", "zerolatency",
        "-pix_fmt", "yuv420p",
        "-g", str(fps),
        "-x264-params", "repeat-headers=1",
        "-f", "h264",
        "pipe:1",
    ]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE)
    try:
        sps_pps = bytearray()
        for nal in split_annexb_access_units(proc.stdout):
            if stop_event.is_set():
                break
            if len(nal) < 5:
                continue
            nal_type = nal[4] & 0x1F
            if nal_type in (7, 8):
                sps_pps.extend(nal)
                continue
            flags = FLAG_KEYFRAME if nal_type == 5 else 0
            out = bytes(sps_pps) + nal if (nal_type == 5 and sps_pps) else nal
            if not send_pkt(PKT_VIDEO_H264, flags, int(time.monotonic() * 1e6), out):
                break
            if nal_type == 5:
                sps_pps.clear()
    finally:
        stop_event.set()
        proc.terminate()
        try:
            proc.wait(timeout=2)
        except subprocess.TimeoutExpired:
            proc.kill()
        conn.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=47470)
    ap.add_argument("--width", type=int, default=1280)
    ap.add_argument("--height", type=int, default=720)
    ap.add_argument("--fps", type=int, default=30)
    ap.add_argument("--audio", action="store_true")
    ap.add_argument("--name", default="Mock Phone")
    args = ap.parse_args()

    stop_event = threading.Event()
    threading.Thread(target=beacon_loop, args=(stop_event, args.port, args.name), daemon=True).start()

    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", args.port))
    srv.listen(4)
    print(f"[mock] Listening on 0.0.0.0:{args.port} (UDP beacon on 47471)...")
    try:
        while True:
            conn, addr = srv.accept()
            print(f"[mock] Client connected: {addr}")
            handle_client(conn, args.width, args.height, args.fps, args.audio)
            print(f"[mock] Client disconnected: {addr}")
    except KeyboardInterrupt:
        pass
    finally:
        stop_event.set()
        srv.close()


if __name__ == "__main__":
    main()
