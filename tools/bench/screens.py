#!/usr/bin/env python3
"""Capture the main TV screens on the fixture for visual review.

  python3 -I tools/bench/screens.py --apk build.apk --label after
Writes bench-results/screens/<label>/*.png (fixture content only).
"""
import argparse
import pathlib
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ab  # noqa: E402
import benchlib as b  # noqa: E402


def shot(out, name):
    (out / f"{name}.png").write_bytes(b.adb("exec-out", "screencap", "-p", text=False, timeout=30))
    print("saved", name, flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk")
    ap.add_argument("--label", required=True)
    ap.add_argument("--guide", action="store_true", help="set the fixture guide URL first")
    args = ap.parse_args()
    out = ab.RESULTS / "screens" / args.label
    out.mkdir(parents=True, exist_ok=True)
    b.control(reset=1, gate=0)
    if args.apk:
        ab.install(args.apk)
    if args.guide:
        # The emulator has no internet: point the guide at the fixture, then let it ingest.
        ab.cold_fullscreen()
        time.sleep(5)
        b.key(ab.BACK, pause=3)
        print("guide url set:", b.set_guide_url(f"{b.PUBLIC}/epg.xml"), flush=True)
        time.sleep(30)
    ab.cold_fullscreen()
    time.sleep(1.5)
    shot(out, "1-fullscreen-banner")
    time.sleep(5)
    b.key(ab.BACK, pause=3)
    shot(out, "2-list")
    for _ in range(3):
        b.key(ab.DOWN, pause=0.6)
    time.sleep(2.5)
    shot(out, "3-list-focus-preview")
    b.clear_marks()
    b.key(ab.RIGHT, pause=1.5)
    shot(out, "4-menu")
    on_row = any(e == "menu_focus" and d.endswith(" row") for _, e, d in b.read_marks())
    if not on_row:
        b.key(ab.DOWN, pause=0.5)
    b.key(ab.OK, pause=3.5)
    shot(out, "5-guide")
    b.key(ab.BACK, pause=2)
    b.key(ab.OK, pause=3)
    b.key(8)  # "1" on the keypad
    time.sleep(0.4)
    shot(out, "6-keypad")
    b.key(ab.BACK, pause=1)
    b.control(ch=20, dead=1)
    ab.tune_number(20)
    time.sleep(20)
    shot(out, "7-unavailable")
    b.control(reset=1, gate=0)


if __name__ == "__main__":
    main()
