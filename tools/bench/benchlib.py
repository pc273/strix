"""Shared helpers for Strix emulator benchmarks: adb, UI lookup, StrixPerf marks, fixture control."""

import json
import os
import re
import subprocess
import time
import urllib.request
import xml.etree.ElementTree as ET

SERIAL = os.environ.get("STRIX_BENCH_SERIAL", "emulator-5580")
PKG = "dev.strix"
ACTIVITY = f"{PKG}/.MainActivity"
FIXTURE = os.environ.get("STRIX_BENCH_FIXTURE", "http://127.0.0.1:8765")
PUBLIC = "http://10.0.2.2:8765"


def adb(*args, timeout=60, check=True, text=True):
    p = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    if check and p.returncode:
        raise RuntimeError(f"adb {args[:3]}: {p.stderr.decode(errors='replace')[-500:]}")
    return p.stdout.decode(errors="replace") if text else p.stdout


def sh(cmd, **kw):
    return adb("shell", cmd, **kw)


def key(*codes, pause=0.0):
    sh("input keyevent " + " ".join(str(c) for c in codes))
    if pause:
        time.sleep(pause)


def uptime_ms():
    # Same clock as KeyEvent.eventTime and the StrixPerf marks.
    return int(float(sh("cat /proc/uptime").split()[0]) * 1000)


def control(**params):
    q = "&".join(f"{k}={v}" for k, v in params.items())
    with urllib.request.urlopen(f"{FIXTURE}/control?{q}", timeout=5) as r:
        return json.load(r)


def fixture_log(since=0.0):
    with urllib.request.urlopen(f"{FIXTURE}/control/log?since={since}", timeout=10) as r:
        return json.load(r)


# --- UI -----------------------------------------------------------------------------------

def dump():
    sh("uiautomator dump /sdcard/strix-ui.xml >/dev/null 2>&1", timeout=30, check=False)
    raw = sh("cat /sdcard/strix-ui.xml", check=False)
    try:
        return ET.fromstring(raw[raw.index("<?xml"):]) if "<?xml" in raw else ET.fromstring(raw)
    except (ET.ParseError, ValueError):
        return ET.fromstring("<hierarchy/>")


def label(node):
    return (node.get("text") or node.get("content-desc") or "").strip()


def find(pattern, seconds=15, root=None):
    deadline = time.monotonic() + seconds
    while True:
        tree = root if root is not None else dump()
        for n in tree.iter("node"):
            if label(n) and re.search(pattern, label(n), re.I):
                return n
        if root is not None or time.monotonic() > deadline:
            raise LookupError(f"UI label not found: {pattern}")
        time.sleep(0.5)


def exists(pattern):
    try:
        find(pattern, root=dump())
        return True
    except LookupError:
        return False


def center(node):
    x0, y0, x1, y1 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    return (x0 + x1) // 2, (y0 + y1) // 2


def tap(node, pause=0.6):
    x, y = center(node)
    sh(f"input tap {x} {y}")
    time.sleep(pause)


def type_text(value):
    # `input text` needs spaces escaped; URLs here never contain shell metacharacters besides & and |.
    escaped = value.replace(" ", "%s").replace("&", "\\&").replace("|", "\\|")
    sh(f"input text {escaped}")


def hide_keyboard():
    if "mInputShown=true" in sh("dumpsys input_method"):
        key("KEYCODE_BACK", pause=0.6)


# --- App lifecycle ------------------------------------------------------------------------

def stop_app():
    sh(f"am force-stop {PKG}")


def launch(wait=True):
    out = sh(f"am start {'-W ' if wait else ''}-n {ACTIVITY}")
    m = re.search(r"TotalTime:\s*(\d+)", out)
    return int(m.group(1)) if m else None


def pid():
    out = sh(f"pidof {PKG}", check=False).strip()
    return int(out.split()[0]) if out else None


def pss_kb():
    out = sh(f"dumpsys meminfo {PKG}", check=False)
    m = re.search(r"TOTAL PSS:\s*(\d+)", out) or re.search(r"^\s*TOTAL\s+(\d+)", out, re.M)
    return int(m.group(1)) if m else None


def cpu_ticks(p, attempts=3):
    """utime+stime of the app process (clock ticks, 100 Hz on the emulator); None if unreadable."""
    for _ in range(attempts):
        fields = sh(f"cat /proc/{p}/stat", check=False).rsplit(")", 1)[-1].split()
        if len(fields) > 12:
            return int(fields[11]) + int(fields[12])
        time.sleep(0.5)
    return None


def setup_sources(playlists, addons=(), import_wait=20):
    """Clean app data, then import fixture sources through the TV's direct setup (remote keys)."""
    sh(f"pm clear {PKG}")
    launch()
    find(r"^Enter links on TV$", 30)
    key("KEYCODE_DPAD_CENTER", pause=1.2)
    find(r"IPTV playlist URLs")
    key("KEYCODE_DPAD_CENTER", pause=0.8)
    for i, url in enumerate(playlists):
        if i:
            key("KEYCODE_ENTER")
        type_text(url)
    time.sleep(0.5)
    hide_keyboard()
    if addons:
        key("KEYCODE_DPAD_DOWN", pause=0.6)
        key("KEYCODE_DPAD_CENTER", pause=0.8)
        for i, url in enumerate(addons):
            if i:
                key("KEYCODE_ENTER")
            type_text(url)
        time.sleep(0.5)
        hide_keyboard()
    key("KEYCODE_DPAD_DOWN", pause=0.6)
    key("KEYCODE_DPAD_CENTER")
    time.sleep(import_wait)


FIXTURE_PLAYLISTS = [f"{PUBLIC}/playlist.m3u", f"{PUBLIC}/backup.m3u"]
FIXTURE_ADDONS = [f"{PUBLIC}/addon/manifest.json"]


# --- StrixPerf marks ----------------------------------------------------------------------

MARK = re.compile(r"StrixPerf[^:]*:\s*(\d+)\s+(\w+)\s*(.*)$")


def clear_marks():
    adb("logcat", "-c", check=False)


def read_marks():
    out = adb("logcat", "-d", "-v", "brief", "-s", "StrixPerf:I", check=False)
    marks = []
    for line in out.splitlines():
        m = MARK.search(line)
        if m:
            marks.append((int(m.group(1)), m.group(2), m.group(3).strip()))
    return marks


def wait_mark(event, after_ms, seconds=20, detail=None):
    """First mark named `event` at or after uptime `after_ms`."""
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        for t, e, d in read_marks():
            if e == event and t >= after_ms and (detail is None or d.startswith(detail)):
                return t
        time.sleep(0.2)
    return None


def key_time(code, after_ms):
    """Device eventTime of the first key-down with `code` after uptime `after_ms`."""
    for t, e, d in read_marks():
        if e == "key":
            parts = d.split()
            if len(parts) == 2 and int(parts[0]) == code and int(parts[1]) >= after_ms:
                return int(parts[1])
    return None


def ensure_network(seconds=60):
    """Emulator Wi-Fi occasionally drops its address; heal it outside any timed window."""
    if "1 received" in sh("ping -c1 -W2 10.0.2.2", check=False):
        return True
    print("network down on emulator; toggling Wi-Fi", flush=True)
    sh("svc wifi disable; sleep 1; svc wifi enable", check=False)
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if "1 received" in sh("ping -c1 -W2 10.0.2.2", check=False):
            time.sleep(2)
            return True
        time.sleep(2)
    raise RuntimeError("emulator network did not recover")


def set_guide_url(url, max_steps=24):
    """From the channel list: Menu > Settings > Guide URL field, type `url`, save. Returns True on success."""
    key("KEYCODE_DPAD_RIGHT", pause=1.5)  # menu (first row focused on 2.5+ builds)
    for _ in range(4):
        key("KEYCODE_DPAD_DOWN", pause=0.4)  # TV guide > Discover > Library > Channel options > Settings
    key("KEYCODE_DPAD_CENTER", pause=1.5)
    for _ in range(max_steps):
        field = next((n for n in dump().iter("node") if n.get("class", "").endswith("EditText")), None)
        if field is not None and field.get("focused") == "true":
            key("KEYCODE_DPAD_CENTER", pause=0.8)
            sh("input keyevent --longpress KEYCODE_DEL")
            type_text(url)
            time.sleep(0.5)
            hide_keyboard()
            key("KEYCODE_DPAD_DOWN", pause=0.6)  # "Save guide URL"
            key("KEYCODE_DPAD_CENTER", pause=1.0)
            key("KEYCODE_BACK", pause=1.0)
            key("KEYCODE_BACK", pause=1.0)
            return True
        key("KEYCODE_DPAD_DOWN", pause=0.4)
    return False
