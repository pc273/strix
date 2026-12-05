#!/usr/bin/env python3
"""Strix A/B benchmark harness for the Strix-TV-Bench emulator.

  python3 -I tools/bench/ab.py run --apk A.apk --label base --suites S1,S2 --samples 12
  python3 -I tools/bench/ab.py ab --a A.apk --b B.apk --suites S2,S3 --samples 12   # ABBA blocks
  python3 -I tools/bench/ab.py report bench-results/<file>.jsonl

Needs the fixture server (tools/bench/fixture_server.py) and sources already imported
(benchlib.setup_sources). Installing with `install -r` keeps app data between builds.
Results go to bench-results/ (gitignored) as JSONL plus a Markdown table.
"""

import argparse
import datetime as dt
import json
import pathlib
import random
import re
import statistics
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import benchlib as b  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
RESULTS = ROOT / "bench-results"
CH_UP, CH_DOWN, BACK, OK, HOME, MENU, GUIDE = 166, 167, 4, 23, 3, 82, 172
DOWN, UP, RIGHT = 20, 19, 22


def log(*a):
    print(*a, flush=True)


# --- Common states ------------------------------------------------------------------------

def cold_fullscreen(timeout=25):
    """Force-stop, launch, wait for the startup channel's first frame. Returns (launch_up, frame_up)."""
    b.ensure_network()
    b.stop_app()
    time.sleep(1.0)
    b.clear_marks()
    out = b.sh(f"cat /proc/uptime; am start -n {b.ACTIVITY}")
    started = int(float(out.split()[0]) * 1000)
    frame = b.wait_mark("first_frame", started, timeout)
    return started, frame


def settle(seconds):
    time.sleep(seconds)


def marks_between(event, start, end=None):
    return [t for t, e, _ in b.read_marks() if e == event and t >= start and (end is None or t <= end)]


def key_latency(code, event="first_frame", timeout=20):
    """Press `code`, return ms from its eventTime to the next `event` mark."""
    before = b.uptime_ms()
    b.key(code)
    pressed = None
    deadline = time.monotonic() + 3
    while pressed is None and time.monotonic() < deadline:
        pressed = b.key_time(code, before - 50)
        if pressed is None:
            time.sleep(0.1)
    if pressed is None:
        return None, None
    t = b.wait_mark(event, pressed, timeout)
    return pressed, (t - pressed if t else None)


def stable_after(frame, window_ms=2000):
    """True if no rebuffer/recover started within window after the first frame."""
    time.sleep(window_ms / 1000 + 0.3)
    return not any(e in ("rebuffer_start", "recover", "unavailable") and frame <= t <= frame + window_ms
                   for t, e, _ in b.read_marks())


# --- Suites ---------------------------------------------------------------------------------

def s1(n):
    for _ in range(n):
        started, frame = cold_fullscreen()
        yield {"first_frame_ms": frame - started if frame else None,
               "stable_2s": stable_after(frame) if frame else False}


def s2(n):
    cold_fullscreen()
    settle(4)
    for i in range(n):
        b.clear_marks()
        _, ms = key_latency(CH_UP if i % 2 == 0 else CH_DOWN)
        yield {"key_to_frame_ms": ms}
        settle(2.5)


def s3(n):
    cold_fullscreen()
    settle(4)
    for _ in range(n):
        b.clear_marks()
        start = b.uptime_ms()
        # Four presses ~120 ms apart (each `input` process starts in parallel).
        b.sh("input keyevent 166 & sleep 0.12; input keyevent 166 & sleep 0.12; "
             "input keyevent 166 & sleep 0.12; input keyevent 166; wait")
        time.sleep(0.5)
        keys = [int(d.split()[1]) for t, e, d in b.read_marks() if e == "key" and d.startswith("166 ")]
        keys = [k for k in keys if k >= start - 50]
        if len(keys) < 4:
            yield {"final_frame_ms": None, "tunes": None, "presses": len(keys)}
            continue
        time.sleep(8)
        tunes = marks_between("tune", min(keys))
        last_tune = max(tunes, default=None)
        frames = [f for f in marks_between("first_frame", last_tune or 0)] if last_tune else []
        yield {"final_frame_ms": min(frames) - min(keys) if frames else None, "tunes": len(tunes), "presses": len(keys)}
        settle(3)


def s4(n):
    cold_fullscreen()
    settle(4)
    for i in range(n):
        b.clear_marks()
        digits = random.Random(i).choice(["12", "21", "15", "31", "24", "33"])
        b.key(7 + int(digits[0]))
        before = b.uptime_ms()
        b.key(7 + int(digits[1]))
        second = None
        for _ in range(30):
            second = b.key_time(7 + int(digits[1]), before - 50)
            if second:
                break
            time.sleep(0.1)
        frame = b.wait_mark("first_frame", second or before, 15)
        yield {"key_to_frame_ms": frame - second if frame and second else None, "channel": digits}
        settle(3)


def s5(n):
    for i in range(n):
        before_warmup = i % 2 == 0
        started, frame = cold_fullscreen()
        # The banner shows for 4 s on entering fullscreen and the first Back only hides it.
        settle(5.5 if before_warmup else 20)
        b.clear_marks()
        _, ms = key_latency(BACK, "row_focus", 10)
        yield {"phase": "before" if before_warmup else "after", "back_to_focus_ms": ms}


def gfx_reset():
    b.sh(f"dumpsys gfxinfo {b.PKG} reset", check=False)


def gfx_stats():
    out = b.sh(f"dumpsys gfxinfo {b.PKG}", check=False)
    grab = lambda pat: (lambda m: float(m.group(1)) if m else None)(re.search(pat, out))
    return {"frames": grab(r"Total frames rendered:\s*(\d+)"),
            "jank_pct": grab(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)"),
            "p90_ms": grab(r"90th percentile:\s*(\d+)ms"),
            "p95_ms": grab(r"95th percentile:\s*(\d+)ms")}


def s6(n):
    for i in range(n):
        interval = 0.2 if i % 2 == 0 else 0.45
        cold_fullscreen()
        settle(3)
        b.key(BACK)
        settle(4)
        b.clear_marks()
        gfx_reset()
        start = b.uptime_ms()
        for _ in range(40):
            b.sh(f"input keyevent {DOWN}")
            time.sleep(max(0.0, interval - 0.12))
        settle(1.5)
        stats = gfx_stats()
        stats.update(interval_ms=int(interval * 1000), preview_tunes=len(marks_between("tune", start)))
        yield stats


def s7(n, minutes=5, jitter=False):
    for _ in range(n):
        if jitter:
            b.control(rtt=180)
        cold_fullscreen()
        settle(5)
        b.clear_marks()
        p = b.pid()
        t0, c0, start = time.monotonic(), b.cpu_ticks(p), b.uptime_ms()
        pss = []
        while time.monotonic() - t0 < minutes * 60:
            time.sleep(30)
            pss.append(b.pss_kb())
        c1 = b.cpu_ticks(p)
        # A failed /proc read or a restarted process leaves CPU unknown instead of aborting the run.
        cpu = (c1 - c0) / (time.monotonic() - t0) if c0 is not None and c1 is not None and b.pid() == p else None  # % of one core
        marks = b.read_marks()
        dropped = sum(int(d or 0) for t, e, d in marks if e == "dropped_frames" and t >= start)
        rebuffers = sum(1 for t, e, _ in marks if e == "rebuffer_start" and t >= start)
        if jitter:
            b.control(rtt=0)
        yield {"cpu_pct_one_core": round(cpu, 1) if cpu is not None else None, "pss_mib": round(statistics.median(pss) / 1024, 1),
               "dropped_frames": dropped, "rebuffers": rebuffers, "jitter": jitter}


def current_channel_from_log(since):
    paths = [e["path"] for e in b.fixture_log(since) if e["path"].endswith(".ts") and e["status"] == 200]
    m = re.match(r"/\w+/(\d+)/", paths[-1]) if paths else None
    return int(m.group(1)) if m else None


def s8(n):
    for i in range(n):
        kind = ["stall", "forbid", "double"][i % 3]
        b.control(reset=1, gate=0)
        cold_fullscreen()
        settle(12)
        clock = b.control()["clock"]
        ch = current_channel_from_log(clock - 10)
        b.clear_marks()
        start = b.uptime_ms()
        if kind == "stall":
            b.control(ch=ch, stall=20)
        else:
            b.control(ch=ch, forbid=8)
        if kind == "double":
            settle(60)
            b.control(ch=ch, forbid=8)
        settle(45)
        marks = b.read_marks()
        hidden = 0
        down = None
        # Builds with the video_hidden mark (1.3+) keep the picture through rebuffers; older
        # builds hid video on every rebuffer, recovery and re-tune.
        explicit = any(e == "video_hidden" for _, e, _ in marks)
        hide_events = ("video_hidden", "unavailable") if explicit else ("rebuffer_start", "recover", "tune", "unavailable")
        show_events = ("first_frame",) if explicit else ("first_frame", "rebuffer_end")
        for t, e, _ in marks:
            if t < start:
                continue
            if e in hide_events and down is None:
                down = t
            if e in show_events and down is not None:
                hidden += t - down
                down = None
        yield {"fault": kind, "channel": ch, "video_hidden_ms": hidden + ((b.uptime_ms() - down) if down else 0),
               "recoveries": sum(1 for t, e, _ in marks if e == "recover" and t >= start),
               "ended_unavailable": any(e == "unavailable" for t, e, _ in marks if t >= start)
               and not any(e == "first_frame" and t > max(tt for tt, ee, _ in marks if ee == "unavailable")
                           for t, e, _ in marks)}
        b.control(reset=1, gate=0)


def s9(n):
    for _ in range(n):
        cold_fullscreen()
        settle(5)
        b.key(HOME)
        settle(30)
        b.clear_marks()
        out = b.sh(f"cat /proc/uptime; am start -n {b.ACTIVITY}")
        started = int(float(out.split()[0]) * 1000)
        t = None
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline and t is None:
            cands = [tt for tt, e, _ in b.read_marks() if e in ("first_frame", "rebuffer_end") and tt >= started]
            t = min(cands) if cands else None
            time.sleep(0.2)
        yield {"return_to_frame_ms": t - started if t else None}


# Keys from an open menu (focus on its default target) to the "TV guide" row. Step 2.5
# moves initial focus onto the first row, which makes this empty.
GUIDE_FROM_MENU = [DOWN]


def s10(n):
    for i in range(n):
        cold_fullscreen()
        settle(4)
        b.key(BACK)
        settle(4)
        b.clear_marks()
        _, ms = key_latency(RIGHT, "menu_focus", 8)
        if i % 2 == 0:
            yield {"screen": "menu", "open_to_focus_ms": ms}
        else:
            settle(1.5)
            # Builds with first-row menu focus report "Menu row"; older ones focus Back.
            on_row = any(e == "menu_focus" and d.endswith(" row") for _, e, d in b.read_marks())
            for k in ([] if on_row else GUIDE_FROM_MENU):
                b.key(k, pause=0.5)
            b.clear_marks()
            _, ms = key_latency(OK, "guide_focus", 10)
            yield {"screen": "guide", "open_to_focus_ms": ms}


def s11(n):
    cold_fullscreen()
    settle(8)
    for _ in range(n):
        gfx_reset()
        b.clear_marks()
        _, ms = key_latency(OK, "banner", 5)
        settle(6)  # banner auto-hide
        stats = gfx_stats()
        stats["ok_to_banner_ms"] = ms
        yield stats


def f1(n):
    """Header-gated channels 6-10 must play (fixture returns 403 without playlist headers)."""
    b.control(reset=1, gate=1)
    cold_fullscreen()
    settle(5)
    for _ in range(n):
        for ch in range(6, 11):
            b.clear_marks()
            clock = b.control()["clock"]
            before = b.uptime_ms()
            b.key(7 + ch % 10 if ch < 10 else 8)
            if ch == 10:
                b.key(7)
            b.key(OK)
            frame = b.wait_mark("first_frame", before, 15)
            log = b.fixture_log(clock)
            ok_segments = sum(1 for e in log if e["path"].startswith(f"/live/{ch}/") and e["path"].endswith(".ts")
                              and e["status"] == 200)
            forbidden = sum(1 for e in log if e["path"].startswith(f"/live/{ch}/") and e["status"] == 403)
            yield {"channel": ch, "played": bool(frame) and ok_segments > 0, "forbidden": forbidden,
                   "key_to_frame_ms": frame - before if frame else None}
            settle(3)
    b.control(reset=1, gate=0)


def tune_number(number):
    for d in str(number):
        b.key(7 + int(d))
    b.key(OK)


def s13(n):
    """Startup channel dead at launch (no backups): picture must return on its own."""
    ch = 20
    for i in range(n):
        permanent = i % 2 == 1
        b.control(reset=1, gate=0)
        cold_fullscreen()
        settle(3)
        tune_number(ch)
        settle(6)
        b.stop_app()
        b.control(ch=ch, dead=1)
        b.clear_marks()
        started, _ = cold_fullscreen(timeout=3)
        p = None
        if permanent:
            settle(5)
            p = b.pid()
            c0, t0 = b.cpu_ticks(p), time.monotonic()
            settle(175)
            cpu = (b.cpu_ticks(p) - c0) / (time.monotonic() - t0)
            retries = sum(1 for _, e, _ in b.read_marks() if e == "auto_retry")
            yield {"case": "dead", "auto_retries_3min": retries, "cpu_pct_one_core": round(cpu, 1),
                   "picture_without_input": False}
        else:
            settle(20)
            b.control(ch=ch, dead=0)
            revived = b.uptime_ms()
            frame = b.wait_mark("first_frame", revived, 60)
            yield {"case": "revived", "picture_without_input": bool(frame),
                   "revive_to_frame_ms": frame - revived if frame else None,
                   "auto_retries": sum(1 for _, e, _ in b.read_marks() if e == "auto_retry")}
        b.control(ch=ch, dead=0)
        b.control(reset=1, gate=0)


def preview_channel(since_clock, wait=4):
    """Channel whose segments the preview fetched most recently after `since_clock`."""
    time.sleep(wait)
    return current_channel_from_log(since_clock)


def s12(n):
    """Toggling a favourite from a row's channel options keeps the list position."""
    for _ in range(n):
        cold_fullscreen()
        settle(4)
        b.key(BACK, pause=2.5)
        for _ in range(5):
            b.key(DOWN, pause=0.6)
        clock = b.control()["clock"]
        before = preview_channel(clock)
        b.clear_marks()
        b.sh("input keyevent --longpress 23")
        settle(1.5)
        on_row = any(e == "menu_focus" and d.endswith(" row") for _, e, d in b.read_marks())
        # Channel page rows: Play, Sources, Favourite. Older builds start on Back.
        for _ in range(2 if on_row else 3):
            b.key(DOWN, pause=0.5)
        b.key(OK, pause=1.0)
        b.key(BACK, pause=2.5)
        clock = b.control()["clock"]
        b.key(DOWN)
        after = preview_channel(clock)
        yield {"before": before, "after_down": after,
               "kept_position": bool(before and after and after == before + 1)}


SUITES = {"S1": s1, "S2": s2, "S3": s3, "S4": s4, "S5": s5, "S6": s6, "S7": s7, "S8": s8, "S9": s9,
          "S10": s10, "S11": s11, "S12": s12, "S13": s13, "F1": f1}
DEFAULT_SAMPLES = {"S1": 12, "S2": 24, "S3": 10, "S4": 12, "S5": 10, "S6": 4, "S7": 1, "S8": 3, "S9": 6,
                   "S10": 10, "S11": 6, "S12": 3, "S13": 2, "F1": 1}


# --- Running and reporting ----------------------------------------------------------------

def install(apk, fresh=True):
    """Install a build. Fresh (default) clears data and re-imports the fixture, so builds with
    different database versions can alternate and every block starts from the same state."""
    log(f"install {apk}")
    if fresh:
        # Data is re-imported anyway; uninstalling first also lets builds with any versionCode alternate.
        b.adb("uninstall", b.PKG, check=False)
    b.adb("install", "-r", str(apk), timeout=180)
    if fresh:
        b.ensure_network()
        b.setup_sources(b.FIXTURE_PLAYLISTS, b.FIXTURE_ADDONS)
        cold_fullscreen()
        time.sleep(25)  # let the guide ingest and list warm-up finish once


def run_suites(label, suites, samples, out, block=0, per_block=None):
    b.control(reset=1, gate=0)
    with out.open("a") as f:
        for name in suites:
            n = samples if samples > 0 else DEFAULT_SAMPLES[name] if samples == 0 else max(1, DEFAULT_SAMPLES[name] // 2)
            if per_block and name in per_block:
                n = per_block[name]
            log(f"[{label}] {name} x{n}")
            for i, row in enumerate(SUITES[name](n)):
                row.update(suite=name, label=label, block=block, i=i)
                f.write(json.dumps(row) + "\n")
                f.flush()
                log("   ", row)


def bootstrap_ci(a, b_, iters=2000, seed=1):
    rng = random.Random(seed)
    diffs = sorted(statistics.median(rng.choices(b_, k=len(b_))) - statistics.median(rng.choices(a, k=len(a)))
                   for _ in range(iters))
    return diffs[int(iters * 0.025)], diffs[int(iters * 0.975)]


def report(path):
    rows = [json.loads(l) for l in pathlib.Path(path).read_text().splitlines() if l.strip()]
    labels = list(dict.fromkeys(r["label"] for r in rows))
    lines = [f"# Strix bench: {pathlib.Path(path).name}", "",
             "| Suite | Metric | Group | " + " | ".join(f"{l} median (p90, range, n)" for l in labels)
             + (" | B−A median [95% CI]" if len(labels) == 2 else "") + " |",
             "| --- | --- | --- | " + " | ".join("---" for _ in labels) + (" | ---" if len(labels) == 2 else "") + " |"]
    for suite in dict.fromkeys(r["suite"] for r in rows):
        srows = [r for r in rows if r["suite"] == suite]
        group_key = next((k for k in ("phase", "screen", "fault", "interval_ms", "jitter", "case") if k in srows[0]), None)
        for group in dict.fromkeys(r.get(group_key) for r in srows):
            grows = [r for r in srows if r.get(group_key) == group]
            meta = {"suite", "label", "block", "i", group_key, "channel"}
            metrics = [k for k in dict.fromkeys(k for r in grows for k in r)
                       if k not in meta and all(r.get(k) is None or isinstance(r.get(k), (int, float, bool)) for r in grows)]
            for m in metrics:
                cells, series = [], []
                for l in labels:
                    vals = [float(r[m]) for r in grows if r["label"] == l and isinstance(r.get(m), (int, float, bool))]
                    missing = sum(1 for r in grows if r["label"] == l and r.get(m) is None)
                    series.append(vals)
                    if not vals:
                        cells.append(f"– (missing {missing})" if missing else "–")
                        continue
                    q = sorted(vals)
                    p90 = q[min(len(q) - 1, int(round(0.9 * (len(q) - 1))))]
                    cells.append(f"{statistics.median(q):.1f} ({p90:.1f}, {q[0]:.0f}–{q[-1]:.0f}, {len(q)})"
                                 + (f" ⚠{missing} missing" if missing else ""))
                extra = ""
                if len(labels) == 2:
                    if all(len(s) >= 3 for s in series):
                        lo, hi = bootstrap_ci(*series)
                        d = statistics.median(series[1]) - statistics.median(series[0])
                        extra = f" | {d:+.1f} [{lo:+.1f}, {hi:+.1f}]"
                    else:
                        extra = " | –"
                lines.append(f"| {suite} | {m} | {group if group is not None else ''} | " + " | ".join(cells) + extra + " |")
    md = "\n".join(lines) + "\n"
    pathlib.Path(path).with_suffix(".md").write_text(md)
    print(md)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--apk")
    r.add_argument("--label", required=True)
    r.add_argument("--suites", default="S1,S2,S3,S4,S5")
    r.add_argument("--samples", type=int, default=0)
    r.add_argument("--out")
    a = sub.add_parser("ab")
    a.add_argument("--a", required=True)
    a.add_argument("--b", required=True)
    a.add_argument("--labels", default="A,B")
    a.add_argument("--suites", default="S1,S2,S3,S4,S5")
    a.add_argument("--samples", type=int, default=0, help="per build, split across 2 blocks each")
    a.add_argument("--per-block", default="", help="per-suite samples in each block, e.g. S1:6,S7:1")
    a.add_argument("--out")
    p = sub.add_parser("report")
    p.add_argument("path")
    args = ap.parse_args()

    RESULTS.mkdir(exist_ok=True)
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    if args.cmd == "report":
        report(args.path)
        return
    suites = args.suites.split(",")
    if args.cmd == "run":
        out = pathlib.Path(args.out or RESULTS / f"{stamp}-{args.label}.jsonl")
        if args.apk:
            install(args.apk)
        run_suites(args.label, suites, args.samples, out)
        report(out)
        return
    la, lb = args.labels.split(",")
    out = pathlib.Path(args.out or RESULTS / f"{stamp}-{la}-vs-{lb}.jsonl")
    half = max(1, args.samples // 2) if args.samples else -1
    for block, (apk, label) in enumerate([(args.a, la), (args.b, lb), (args.b, lb), (args.a, la)]):
        install(apk)
        per_block = dict((k, int(v)) for k, v in (x.split(":") for x in args.per_block.split(",") if x))
        run_suites(label, suites, half, out, block, per_block)
    report(out)


if __name__ == "__main__":
    main()
