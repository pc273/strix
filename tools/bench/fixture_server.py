#!/usr/bin/env python3
"""Local live-TV fixture for Strix A/B benchmarks (stdlib only; run with `python3 -I`).

Shaped like the owner's daily setup rather than a synthetic catalogue:
  * 40 live HLS channels (mostly 720p25, four 1080p25, two 720p50), 6 s segments,
    a 5-segment sliding live window. Masters on --port, variants/segments on --port+1
    (mimics masters on raw.githubusercontent.com pointing at a CDN).
  * Channels 6-10 return 403 on *every* host unless the playlist's User-Agent/Referer
    arrive (expressed with #EXTVLCOPT, tvg attributes, `url|UA=` and #EXTHTTP).
  * backup.m3u: 12 backups sharing tvg-id with primaries; some dead (404, hang,
    403-on-segments).
  * ~512 px logos, a small XMLTV (40 ch x 2 days) plus a stale variant, and a mock
    Stremio addon with proxyHeaders.
  * /control for faults (rtt, bandwidth, stall, 403 burst, connection drop, addon
    down) and /control/log for the request log.

Media is rendered once with ffmpeg into tools/bench/media/ (gitignored).
"""

import argparse
import datetime as dt
import hashlib
import json
import pathlib
import re
import struct
import subprocess
import threading
import time
import urllib.parse
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = pathlib.Path(__file__).resolve().parent
MEDIA = HERE / "media"
COUNT = 40
SEGMENT_S = 6
LOOP_SEGMENTS = 5
WINDOW = 5
HEADER_CHANNELS = range(6, 11)
BENCH_UA = "StrixBench/1.0 (TV)"
BENCH_REFERER = "http://bench.local/"
ADDON_TOKEN_HEADER = "X-Bench-Addon"
COLORS = [
    "0xE53935", "0x8E24AA", "0x3949AB", "0x039BE5", "0x00897B", "0x7CB342", "0xFDD835", "0xFB8C00",
    "0x6D4C41", "0x546E7A", "0xD81B60", "0x5E35B1", "0x1E88E5", "0x00ACC1", "0x43A047", "0xC0CA33",
    "0xFFB300", "0xF4511E", "0x757575", "0x26A69A",
]


def profile(n):
    """(size, fps, kbps) per channel number."""
    if n in (35, 36, 37, 38):
        return "1920x1080", 25, 4500
    if n in (39, 40):
        return "1280x720", 50, 3500
    return "1280x720", 25, 2500


def color(n):
    return COLORS[(n - 1) % len(COLORS)]


def render_media(n):
    size, fps, kbps = profile(n)
    dest = MEDIA / f"ch{n:02}"
    if len(list(dest.glob("*.ts"))) == LOOP_SEGMENTS:
        return
    dest.mkdir(parents=True, exist_ok=True)
    w, h = (int(v) for v in size.split("x"))
    marker = f"overlay=x='mod(t*{w // 6},{w}-320)':y='{h // 2 - 90}+{h // 4}*sin(t)'"
    gop = fps * 2
    subprocess.run(
        [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", f"color=c={color(n)}:s={size}:r={fps}",
            "-f", "lavfi", "-i", f"testsrc2=s=320x180:r={fps}",
            "-f", "lavfi", "-i", f"sine=frequency={300 + n * 10}:sample_rate=48000",
            "-filter_complex", f"[0:v][1:v]{marker}[v]", "-map", "[v]", "-map", "2:a",
            "-t", str(SEGMENT_S * LOOP_SEGMENTS),
            "-c:v", "libx264", "-preset", "veryfast", "-profile:v", "high", "-pix_fmt", "yuv420p",
            "-g", str(gop), "-keyint_min", str(gop), "-sc_threshold", "0",
            "-b:v", f"{kbps}k", "-maxrate", f"{kbps}k", "-bufsize", f"{kbps * 2}k",
            "-c:a", "aac", "-b:a", "96k",
            "-f", "hls", "-hls_time", str(SEGMENT_S), "-hls_list_size", "0",
            "-hls_segment_filename", str(dest / "%d.ts"), str(dest / "index.m3u8"),
        ],
        check=True,
        timeout=600,
    )
    assert len(list(dest.glob("*.ts"))) == LOOP_SEGMENTS, dest


def png(size, rgb, label_box):
    """Solid logo with an inset box; enough bytes to resemble a real 512 px logo."""
    w = h = size
    (r, g, b), (bx0, by0, bx1, by1) = rgb, label_box
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            inside = bx0 <= x < bx1 and by0 <= y < by1
            noise = (x * 7 + y * 13) % 23
            raw += bytes((255 - noise, 255 - noise, 255 - noise, 255) if inside else (r, g, b, 255))
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + \
        chunk(b"IDAT", zlib.compress(bytes(raw), 6)) + chunk(b"IEND", b"")


class State:
    def __init__(self):
        self.lock = threading.Lock()
        self.begin = time.monotonic()
        self.events = []
        self.reset()

    def reset(self):
        self.rtt_ms = 0
        self.bandwidth_kbps = 0
        self.stall = {}  # channel -> until (monotonic)
        self.forbid = {}  # channel -> remaining 403s
        self.drop = {}  # channel -> remaining dropped connections
        self.addon_down = False
        self.dead = set()  # channels made permanently unavailable
        self.header_gate = True  # timing suites turn this off so stepping never lands on a 403

    def log(self, **event):
        with self.lock:
            event["t"] = round(time.monotonic() - self.begin, 3)
            self.events.append(event)
            if len(self.events) > 200_000:
                del self.events[:100_000]


def build_playlists(master, media):
    lines = ['#EXTM3U x-tvg-url="%s/epg.xml"' % master]
    for n in range(1, COUNT + 1):
        group = "Marathi" if n <= 14 else "News" if n <= 24 else "Documentary" if n <= 32 else "Sports" if n <= 36 else "Kids"
        url = f"{master}/live/{n}/master.m3u8"
        attrs = f'tvg-id="Bench{n:02}.in" tvg-logo="{master}/logo/{n}.png" group-title="{group}" tvg-chno="{n}"'
        if n == 6:  # real-world shape (with the doubled-prefix bug the owner's script writes)
            lines.append(f"#EXTINF:-1 {attrs},Bench {n:02}")
            lines.append(f"#EXTVLCOPT:http-user-agent=#EXTVLCOPT:http-user-agent={BENCH_UA}")
            lines.append(f"#EXTVLCOPT:http-referrer={BENCH_REFERER}")
        elif n == 7:
            lines.append(f"#EXTINF:-1 {attrs},Bench {n:02}")
            lines.append(f"#EXTVLCOPT:http-user-agent={BENCH_UA}")
            lines.append(f"#EXTVLCOPT:http-referrer={BENCH_REFERER}")
        elif n == 8:
            lines.append(f'#EXTINF:-1 {attrs} http-user-agent="{BENCH_UA}" http-referrer="{BENCH_REFERER}",Bench {n:02}')
        elif n == 9:
            lines.append(f"#EXTINF:-1 {attrs},Bench {n:02}")
            ua = urllib.parse.quote(BENCH_UA)
            url = f"{url}|User-Agent={ua}&Referer={BENCH_REFERER}"
        elif n == 10:
            lines.append(f"#EXTINF:-1 {attrs},Bench {n:02}")
            lines.append("#EXTHTTP:" + json.dumps({"User-Agent": BENCH_UA, "Referer": BENCH_REFERER}))
        else:
            lines.append(f"#EXTINF:-1 {attrs},Bench {n:02}")
        lines.append(url)
    backups = ['#EXTM3U']
    # 12 backups: 1-8 healthy, 9 404, 10 hangs, 11 403 on segments, 12 healthy for a header channel.
    for i, n in enumerate([1, 2, 3, 4, 11, 12, 13, 14, 15, 16, 17, 7], start=1):
        kind = {9: "b404", 10: "bhang", 11: "bseg403"}.get(i, "backup")
        backups.append(
            f'#EXTINF:-1 tvg-id="Bench{n:02}.in" group-title="Backup - Bench" tvg-chno="{10000 + i}" '
            f'tvg-name="Bench {n:02}",Bench {n:02}')  # same live identity as the primary, so Strix groups it
        backups.append(f"{media}/{kind}/{n}/index.m3u8")
    return ("\n".join(lines) + "\n").encode(), ("\n".join(backups) + "\n").encode()


LONG_TITLES = ["Prime Time News: Election Results Special with Live Analysis from Every Constituency",
               "Superhit Marathi Movie Premiere – Family Drama (2024)",
               "Wildlife Diaries: The Great Migration Across the Serengeti, Part 3"]
LONG_DESC = ("Reporters and analysts follow the counting through the evening, with interviews from party "
             "offices, a constituency-by-constituency breakdown, viewer questions and a look at what the "
             "result means for state politics over the coming months.")


def programme_title(n, i):
    # Odd channels carry long, realistic listings so truncation shows up in screenshots.
    return LONG_TITLES[(n + i) % len(LONG_TITLES)] if n % 2 else f"Bench {n:02} programme {i}"


def programme_desc(n, i):
    return LONG_DESC if n % 2 else f"Synthetic listing {i}."


def build_epg(stale):
    root = ['<?xml version="1.0" encoding="UTF-8"?>', "<tv>"]
    now = dt.datetime.now(dt.timezone.utc).replace(minute=0, second=0, microsecond=0)
    start = now - dt.timedelta(hours=6)
    end = now + (dt.timedelta(hours=2) if stale else dt.timedelta(hours=42))
    fmt = "%Y%m%d%H%M%S +0000"
    for n in range(1, COUNT + 1):
        root.append(f'<channel id="Bench{n:02}.in"><display-name>Bench {n:02}</display-name></channel>')
    for n in range(1, COUNT + 1):
        t, i = start, 0
        while t < end:
            nxt = t + dt.timedelta(minutes=30 if n % 3 else 60)
            root.append(
                f'<programme channel="Bench{n:02}.in" start="{t.strftime(fmt)}" stop="{nxt.strftime(fmt)}">'
                f"<title>{programme_title(n, i)}</title><desc>{programme_desc(n, i)}</desc></programme>")
            t, i = nxt, i + 1
    root.append("</tv>")
    return "\n".join(root).encode()


def make_handler(state, cfg, port_role):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *args):
            pass

        def send(self, status, body=b"", mime="application/octet-stream", extra=None):
            self.send_response(status)
            self.send_header("Content-Type", mime)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if self.command == "HEAD":
                return
            try:
                kbps = state.bandwidth_kbps
                if kbps and len(body) > 16_384:
                    chunk = max(4096, kbps * 128 // 10)  # ~100 ms of data per write
                    for i in range(0, len(body), chunk):
                        self.wfile.write(body[i:i + chunk])
                        time.sleep(len(body[i:i + chunk]) * 8 / (kbps * 1000))
                else:
                    self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def headers_ok(self):
            return self.headers.get("User-Agent") == BENCH_UA and self.headers.get("Referer") == BENCH_REFERER

        def do_HEAD(self):
            self.do_GET()

        def do_GET(self):
            url = urllib.parse.urlsplit(self.path)
            path, query = url.path, urllib.parse.parse_qs(url.query)
            status, note = self.route(path, query)
            state.log(port=port_role, path=path, status=status, note=note,
                      ua=(self.headers.get("User-Agent") or "")[:40], ref=bool(self.headers.get("Referer")))

        def route(self, path, query):
            if path.startswith("/control"):
                return self.control(path, query)
            if state.rtt_ms:
                time.sleep(state.rtt_ms / 1000)
            if path in ("/playlist.m3u", "/backup.m3u"):
                body = cfg["playlist" if path == "/playlist.m3u" else "backup"]
                etag = '"%s"' % hashlib.sha256(body).hexdigest()[:16]
                if self.headers.get("If-None-Match") == etag:
                    self.send(304, extra={"ETag": etag})
                    return 304, "not-modified"
                self.send(200, body, "audio/x-mpegurl", {"ETag": etag})
                return 200, ""
            if path in ("/epg.xml", "/epg-stale.xml"):
                body = build_epg(stale=path == "/epg-stale.xml")
                self.send(200, body, "application/xml")
                return 200, ""
            m = re.fullmatch(r"/logo/(\d+)\.png", path)
            if m:
                self.send(200, cfg["logos"][int(m.group(1)) % len(cfg["logos"])], "image/png")
                return 200, ""
            if path.startswith("/addon/"):
                return self.addon(path)
            m = re.fullmatch(r"/(live|backup|addonlive|b404|bhang|bseg403)/(\d+)/(master\.m3u8|index\.m3u8|\d+\.ts)", path)
            if not m:
                self.send(404)
                return 404, "route"
            kind, n, part = m.group(1), int(m.group(2)), m.group(3)
            if not 1 <= n <= COUNT:
                self.send(404)
                return 404, "range"
            return self.media(kind, n, part)

        def media(self, kind, n, part):
            if kind == "b404" or n in state.dead:
                self.send(404)
                return 404, "dead"
            if kind == "bhang":
                time.sleep(120)
                return 0, "hang"
            if (kind == "addonlive" or (kind == "live" and n in HEADER_CHANNELS and state.header_gate)) and not self.headers_ok():
                self.send(403, b"missing headers", "text/plain")
                return 403, "headers"
            if kind == "bseg403" and part.endswith(".ts"):
                self.send(403)
                return 403, "segment"
            with state.lock:
                if state.forbid.get(n, 0) > 0:
                    state.forbid[n] -= 1
                    forbid = True
                else:
                    forbid = False
                if state.drop.get(n, 0) > 0 and part.endswith(".ts"):
                    state.drop[n] -= 1
                    drop = True
                else:
                    drop = False
            if forbid:
                self.send(403)
                return 403, "fault"
            if drop:
                self.close_connection = True
                try:
                    self.connection.shutdown(2)
                except OSError:
                    pass
                return 0, "drop"
            if part == "master.m3u8":
                if port_role != "master":
                    self.send(404)
                    return 404, "role"
                size, fps, kbps = profile(n)
                body = (
                    "#EXTM3U\n#EXT-X-VERSION:3\n"
                    f'#EXT-X-STREAM-INF:BANDWIDTH={(kbps + 96) * 1000},RESOLUTION={size},FRAME-RATE={fps},CODECS="avc1.640028,mp4a.40.2"\n'
                    f"{cfg['media']}/{kind}/{n}/index.m3u8\n").encode()
                self.send(200, body, "application/vnd.apple.mpegurl")
                return 200, ""
            stalled = state.stall.get(n, 0) > time.monotonic()
            elapsed = time.monotonic() - state.begin
            live_edge = int(elapsed // SEGMENT_S) + WINDOW
            if part == "index.m3u8":
                if stalled:  # playlist stops advancing while stalled
                    live_edge = int((state.stall[n] - state.begin - 1) // SEGMENT_S)
                first = max(0, live_edge - WINDOW)
                lines = ["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{SEGMENT_S}",
                         f"#EXT-X-MEDIA-SEQUENCE:{first}",
                         f"#EXT-X-DISCONTINUITY-SEQUENCE:{first // LOOP_SEGMENTS}"]
                for i in range(first, live_edge):
                    if i > first and i % LOOP_SEGMENTS == 0:
                        lines.append("#EXT-X-DISCONTINUITY")
                    lines += [f"#EXTINF:{SEGMENT_S}.000,", f"{i}.ts"]
                self.send(200, ("\n".join(lines) + "\n").encode(), "application/vnd.apple.mpegurl")
                return 200, ""
            if stalled:
                time.sleep(max(0.0, state.stall[n] - time.monotonic()))
            seq = int(part[:-3])
            body = (MEDIA / f"ch{n:02}" / f"{seq % LOOP_SEGMENTS}.ts").read_bytes()
            self.send(200, body, "video/mp2t")
            return 200, "segment"

        def addon(self, path):
            if state.addon_down:
                self.close_connection = True
                try:
                    self.connection.shutdown(2)
                except OSError:
                    pass
                return 0, "addon-down"
            media = cfg["media"]
            if path == "/addon/manifest.json":
                body = {"id": "org.strix.bench", "version": "1.0.0", "name": "Bench live addon",
                        "description": "Local benchmark fixture", "resources": ["catalog", "meta", "stream"],
                        "types": ["tv"], "idPrefixes": ["bench:"],
                        "catalogs": [{"type": "tv", "id": "bench", "name": "Bench live", "extra": [{"name": "search"}]}]}
            elif re.fullmatch(r"/addon/catalog/tv/bench(/.*)?\.json", path):
                body = {"metas": [{"id": f"bench:{n}", "type": "tv", "name": f"Bench {n:02}",
                                   "poster": f"{cfg['master']}/logo/{n}.png"} for n in range(1, 6)]
                        + [{"id": "bench:dead", "type": "tv", "name": "Bench dead"}]}
            elif m := re.fullmatch(r"/addon/meta/tv/bench:(\w+)\.json", path):
                body = {"meta": {"id": f"bench:{m.group(1)}", "type": "tv", "name": f"Bench {m.group(1)}"}}
            elif m := re.fullmatch(r"/addon/stream/tv/bench:(\w+)\.json", path):
                key = m.group(1)
                if key == "dead":
                    body = {"streams": [{"name": "Dead", "url": f"{media}/b404/1/index.m3u8"}]}
                else:
                    n = int(key)
                    body = {"streams": [{
                        "name": "Bench", "title": f"Bench {n:02} addon",
                        "url": f"{media}/addonlive/{n}/index.m3u8",
                        "behaviorHints": {"notWebReady": True, "proxyHeaders": {
                            "request": {"User-Agent": BENCH_UA, "Referer": BENCH_REFERER}}},
                    }]}
            else:
                self.send(404)
                return 404, "addon-route"
            self.send(200, json.dumps(body).encode(), "application/json")
            return 200, "addon"

        def control(self, path, query):
            one = lambda k, d=None: query.get(k, [d])[0]
            if path == "/control/log":
                since = float(one("since", "0"))
                with state.lock:
                    body = [e for e in state.events if e["t"] >= since]
                self.send(200, json.dumps(body).encode(), "application/json")
                return 200, "log"
            with state.lock:
                if one("reset"):
                    state.reset()
                if one("rtt") is not None:
                    state.rtt_ms = int(one("rtt"))
                if one("bw") is not None:
                    state.bandwidth_kbps = int(one("bw"))
                ch = int(one("ch", "0") or 0)
                if one("stall") is not None:
                    state.stall[ch] = time.monotonic() + float(one("stall"))
                if one("forbid") is not None:
                    state.forbid[ch] = int(one("forbid"))
                if one("drop") is not None:
                    state.drop[ch] = int(one("drop"))
                if one("addon") is not None:
                    state.addon_down = one("addon") == "down"
                if one("gate") is not None:
                    state.header_gate = one("gate") == "1"
                if one("dead") is not None:
                    (state.dead.add if one("dead") == "1" else state.dead.discard)(ch)
                body = {"rtt": state.rtt_ms, "bw": state.bandwidth_kbps, "addon_down": state.addon_down,
                        "stall": {k: round(v - time.monotonic(), 1) for k, v in state.stall.items() if v > time.monotonic()},
                        "forbid": state.forbid, "drop": state.drop, "dead": sorted(state.dead), "gate": state.header_gate,
                        "clock": round(time.monotonic() - state.begin, 3)}
            self.send(200, json.dumps(body).encode(), "application/json")
            return 200, "control"

    return Handler


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--public", default="http://10.0.2.2", help="base the emulator uses to reach this host")
    ap.add_argument("--render-only", action="store_true")
    args = ap.parse_args()

    for n in range(1, COUNT + 1):
        render_media(n)
    if args.render_only:
        return
    master, media = f"{args.public}:{args.port}", f"{args.public}:{args.port + 1}"
    playlist, backup = build_playlists(master, media)
    logos = [png(512, tuple(int(color(n)[i:i + 2], 16) for i in (2, 4, 6)), (96, 176, 416, 336)) for n in range(1, 21)]
    cfg = {"master": master, "media": media, "playlist": playlist, "backup": backup, "logos": logos}
    state = State()
    servers = [ThreadingHTTPServer((args.host, args.port), make_handler(state, cfg, "master")),
               ThreadingHTTPServer((args.host, args.port + 1), make_handler(state, cfg, "media"))]
    for s in servers:
        s.daemon_threads = True
        threading.Thread(target=s.serve_forever, daemon=True).start()
    print(f"fixture ready: {master}/playlist.m3u {master}/backup.m3u {master}/epg.xml {master}/addon/manifest.json",
          flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
