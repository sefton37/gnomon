#!/usr/bin/env python3
"""Emulator end to end for Gnomon (headless AVD, software rendering).

    run_e2e.py run        drive the debug build on the emulator, write e2e/out/results.json and five screenshots
    run_e2e.py selftest   prove the judge catches five deliberately flipped observations

What is real: the home role is granted through the stock system prompt, the notification listener is granted through
the platform's own notification service and is bound by the system, and every notification is posted through the
platform's notification service. The app is driven only through adb and uiautomator, the way a person would.
By default nothing here touches a real phone. The one exception is a dev phone named in the environment (see
check_target): the target is GNOMON_DEVICE_SERIAL when it is set, else the emulator; a non-emulator target is accepted
only when it is also listed in GNOMON_DEVICE_ALLOW and its own model reads as GNOMON_DEVICE_MODEL (default Pixel 8 Pro).
The values live in the caller's shell and are never written to a file or printed. Pattern from an earlier project by the
same author (MIT).
"""
import copy
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poster  # noqa: E402  (a stand-in app that posts notifications with a category, a Person and a conversation shortcut)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "e2e", "out")
SDK = os.environ.get("SDK", os.path.expanduser("~/Android/Sdk"))
ADB_BIN = os.path.join(SDK, "platform-tools", "adb")
EMULATOR = os.path.join(SDK, "emulator", "emulator")
AVD = os.environ.get("E2E_AVD", "pixel_test")
# One emulator per lane: lanes run in parallel, and one shared port made a finishing run kill another run's emulator.
# Emulator ports are the even numbers 5554-5682; E2E_EMU_PORT overrides.
_LANE = os.environ.get("TK_LANE_ID", "")
PORT = int(os.environ.get("E2E_EMU_PORT") or (5554 + 2 * (int(_LANE) % 60) if _LANE.isdigit() else 5580))
SERIAL = "emulator-%d" % PORT
DEVICE_SERIAL_ENV = "GNOMON_DEVICE_SERIAL"
DEVICE_ALLOW_ENV = "GNOMON_DEVICE_ALLOW"
DEVICE_MODEL_ENV = "GNOMON_DEVICE_MODEL"
DEFAULT_DEVICE_MODEL = "Pixel 8 Pro"
DEVICE_MODE = False
PKG = "ai.talkingrock.gnomon"
LISTENER = PKG + "/" + PKG + ".GnomonListenerService"
HOME_ROLE = "android.app.role.HOME"
DEBUG_APK = os.path.join(ROOT, "app/build/outputs/apk/debug/app-debug.apk")
RES = os.path.join(ROOT, "app", "src", "main", "res")
SHOTS =[("01-onboarding.png", "home"), ("02-home-granted.png", "home"), ("03-needs-you.png", "home"),
         ("04-drawer.png", "drawer"), ("05-drawer-search.png", "drawer")]


# ---------------------------------------------------------------- the app's own copy
# The expected wording is read from the resource files the app ships, never written here a second time, so the e2e
# checks that the screen shows what the resources say, in whatever language folder it is asked to read.

def _unescape(raw):
    t = raw.strip()
    if len(t) >= 2 and t[0] == '"' and t[-1] == '"':
        t = t[1:-1]
    return re.sub(r"\\u([0-9a-fA-F]{4})|\\(.)", lambda m: chr(int(m.group(1), 16)) if m.group(1) else
                  {"n": "\n", "t": "\t"}.get(m.group(2), m.group(2)), t)


def load_values(folder="values"):
    """(strings, plurals) of one res/<folder>/strings.xml, escapes undone."""
    root = ET.parse(os.path.join(RES, folder, "strings.xml")).getroot()
    strings, plurals = {}, {}
    for e in root:
        if e.tag == "string":
            strings[e.get("name")] = _unescape("".join(e.itertext()))
        elif e.tag == "plurals":
            plurals[e.get("name")] = {i.get("quantity"): _unescape("".join(i.itertext())) for i in e.iter("item")}
    return strings, plurals


STR, PLU = load_values()


def fmt(text, *args):
    """Android's numbered placeholders (%1$s, %2$d) and plain %d, filled from args."""
    plain = iter(args)
    return re.sub(r"%%|%(\d+)\$[sd]|%d", lambda m: "%" if m.group(0) == "%%" else
                  str(args[int(m.group(1)) - 1]) if m.group(1) else str(next(plain)), text)


def S(name, *args):
    """The default-language string [name] with its arguments filled in."""
    return fmt(STR[name], *args)


def P(name, quantity, *args):
    """The default-language plural [name] for [quantity]; English has the forms one and other."""
    forms = PLU[name]
    return fmt(forms.get("one" if quantity == 1 else "other", forms["other"]), *args)


def greeting_for(hour):
    return S("greeting_morning" if 5 <= hour <= 11 else "greeting_afternoon" if 12 <= hour <= 17 else "greeting_evening")


def device_is_24h():
    """The phone's own 12/24 hour setting; unset means the locale's default, which is 12 hour for the English emulator."""
    return adb("shell", "settings", "get", "system", "time_12_24", check=False).strip() == "24"


def spoken_time(hour, minute, is24):
    """What the clock's description reads in English: 20:05 in 24 hour mode, 8:05 PM in 12 hour mode."""
    if is24:
        return "%d:%02d" % (hour, minute)
    return "%d:%02d %s" % (hour % 12 or 12, minute, "AM" if hour < 12 else "PM")


# ---------------------------------------------------------------- adb helpers

class GuardRefusal(RuntimeError):
    """The environment asked for a target this harness must not drive. The message never holds a serial."""


def check_target(env, read_model, emulator_serial):
    """The serial this run may drive and whether it is a real phone, or a GuardRefusal.

    GNOMON_DEVICE_SERIAL unset: the emulator. Set: it must be non-empty, listed exactly (comma separated, no wildcard, no
    empty entry) in GNOMON_DEVICE_ALLOW, and [read_model] of it must equal GNOMON_DEVICE_MODEL (default Pixel 8 Pro).
    The allow-list is checked before the device is asked anything, so an unlisted phone sees no adb call at all."""
    if DEVICE_SERIAL_ENV not in env:
        return emulator_serial, False
    wanted = env[DEVICE_SERIAL_ENV]
    if not wanted.strip():
        raise GuardRefusal("the device serial is empty")
    allow = env.get(DEVICE_ALLOW_ENV, "")
    if not allow.strip():
        raise GuardRefusal("the device allow-list is missing or empty")
    entries = allow.split(",")
    if any(not e.strip() or any(c in e for c in "*?[]") for e in entries):
        raise GuardRefusal("the device allow-list has an empty entry or a wildcard")
    if wanted not in [e.strip() for e in entries]:
        raise GuardRefusal("the device is not in the allow-list")
    expected = env.get(DEVICE_MODEL_ENV, DEFAULT_DEVICE_MODEL)
    if read_model(wanted) != expected:
        raise GuardRefusal("the device model is not the expected dev phone")
    return wanted, True


def _read_model(serial):
    p = subprocess.run([ADB_BIN, "-s", serial, "shell", "getprop", "ro.product.model"], capture_output=True, timeout=30)
    return p.stdout.decode(errors="replace").strip()


_target = {"done": False}


def ensure_target():
    """Resolve the target once, before the first adb call of the run."""
    global SERIAL, DEVICE_MODE
    if _target["done"]:
        return
    SERIAL, DEVICE_MODE = check_target(os.environ, _read_model, SERIAL)
    _target["done"] = True


# Verbs a run on a real phone never uses. adb itself and the shell are both checked.
DEVICE_DENIED_ADB = {"uninstall", "reboot", "kill-server", "emu", "root", "unroot", "remount", "sideload", "disable-verity"}
DEVICE_DENIED_SHELL = ("pm uninstall", "reboot", "recovery", "svc power", "su ", "su\t", "wipe", "settings put secure", "cmd role")


def device_command_allowed(args):
    """False for a command a run on a real phone must not send: the destructive verbs, clearing any package but Gnomon."""
    if args and args[0] in DEVICE_DENIED_ADB:
        return False
    if args and args[0] == "shell":
        line = " ".join(args[1:])
        if any(line.startswith(d) or (" " + d) in line for d in DEVICE_DENIED_SHELL):
            return False
        if line.startswith("pm clear") and line.split()[-1] != PKG:
            return False
    return True


def adb(*args, check=True, binary=False, timeout=90):
    # Every call is pinned to the one resolved target by serial. A phone that is not listed is never addressed.
    ensure_target()
    if not (DEVICE_MODE or SERIAL.startswith("emulator-")):
        raise GuardRefusal("refusing to run adb against a non-emulator target")
    if DEVICE_MODE and not device_command_allowed(args):
        raise GuardRefusal("refusing a command a real phone must not receive: " + (args[0] if args else ""))
    p = subprocess.run([ADB_BIN, "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    if check and p.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (" ".join(args), p.stderr.decode(errors="replace")))
    return p.stdout if binary else p.stdout.decode(errors="replace")


def sh(cmd, check=True):
    """Run one shell command string on the device, so quoting is the device shell's."""
    return adb("shell", cmd, check=check)


ANIM_KEYS = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
ANIM_SAVED = {}


def restore_animation_scales():
    """Give the emulator's animation settings the values they had before this run turned them off."""
    for key, value in ANIM_SAVED.items():
        if value in ("", "null"):
            adb("shell", "settings", "delete", "global", key, check=False)
        else:
            adb("shell", "settings", "put", "global", key, value, check=False)
    ANIM_SAVED.clear()


def start_emulator():
    """Boot the emulator (or reuse the running one) and turn the animations off. On a listed dev phone nothing is booted:
    the animation scales are saved, turned off, and put back by restore_animation_scales."""
    ensure_target()
    devices = subprocess.run([ADB_BIN, "devices"], capture_output=True, text=True).stdout
    proc = None
    if DEVICE_MODE:
        subprocess.run([ADB_BIN, "-s", SERIAL, "wait-for-device"], timeout=60)
    elif SERIAL not in devices:
        log = open(os.path.join(OUT, "emulator.log"), "w")
        proc = subprocess.Popen(
            [EMULATOR, "-avd", AVD, "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim",
             "-gpu", "swiftshader_indirect", "-read-only", "-port", str(PORT)],
            stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    if not DEVICE_MODE:
        subprocess.run([ADB_BIN, "-s", SERIAL, "wait-for-device"], timeout=300)
    deadline = time.time() + 360
    while time.time() < deadline:
        if adb("shell", "getprop", "sys.boot_completed", check=False).strip() == "1":
            break
        time.sleep(3)
    else:
        raise RuntimeError("emulator did not finish booting")
    for key in ANIM_KEYS:
        # Saved before the first change, so the run can put the emulator's own values back (restore_animation_scales).
        ANIM_SAVED.setdefault(key, adb("shell", "settings", "get", "global", key, check=False).strip())
        adb("shell", "settings", "put", "global", key, "0")
    if not DEVICE_MODE:
        adb("shell", "input", "keyevent", "82", check=False)
    return proc


NIGHT_LOCAL_HOUR = 1  # the sky is night from 21:00 to 05:00, so a run that starts at 01:00 stays in it for hours


def night_zone_for(utc_hour):
    """A fixed-offset zone that makes the local hour NIGHT_LOCAL_HOUR when the UTC hour is [utc_hour].
    Etc/GMT zones carry the opposite sign: Etc/GMT-3 is UTC+3."""
    offset = (NIGHT_LOCAL_HOUR - utc_hour) % 24
    if offset > 12:
        offset -= 24
    return "Etc/GMT" if offset == 0 else "Etc/GMT%+d" % (-offset)


def save_timezone():
    """The emulator's zone and automatic-zone setting as they are now. Call this BEFORE anything is changed, so that
    every later path, including a failed pin, can restore them."""
    before = adb("shell", "getprop", "persist.sys.timezone", check=False).strip()
    auto = adb("shell", "settings", "get", "global", "auto_time_zone", check=False).strip()
    return before, auto


def pin_night_timezone():
    """Put the emulator's local clock in the night band, so the home screenshots show a night sky whatever the real
    time of day is. Raises when the clock did not land in the band; the caller restores through run_pinned."""
    utc_hour = int(adb("shell", "date", "-u", "+%H").strip())
    zone = night_zone_for(utc_hour)
    adb("shell", "settings", "put", "global", "auto_time_zone", "0", check=False)
    adb("shell", "cmd", "alarm", "set-timezone", zone, check=False)
    time.sleep(1)
    local_hour = int(adb("shell", "date", "+%H").strip())
    if not (local_hour >= 21 or local_hour < 5):
        raise RuntimeError("could not pin the emulator to a night hour (zone %s, local hour %d)" % (zone, local_hour))
    return zone


def run_pinned(body):
    """Run [body] with the emulator in the night band. The original state is saved first and restored on every path:
    a failed pin, a failed body, or success."""
    saved = save_timezone()
    try:
        pin_night_timezone()
        return body()
    finally:
        restore_timezone(saved)


def restore_timezone(saved):
    """Give the emulator its original zone and automatic-zone setting back."""
    before, auto = saved
    if before:
        adb("shell", "cmd", "alarm", "set-timezone", before, check=False)
    if auto in ("0", "1"):
        adb("shell", "settings", "put", "global", "auto_time_zone", auto, check=False)


def stop_emulator(proc):
    """Stop only an emulator this run started."""
    if proc is None or DEVICE_MODE:
        return
    subprocess.run([ADB_BIN, "-s", SERIAL, "emu", "kill"], capture_output=True, timeout=60)
    try:
        proc.wait(timeout=60)
    except subprocess.TimeoutExpired:
        proc.kill()


# ---------------------------------------------------------------- ui helpers

def dump():
    adb("shell", "uiautomator", "dump", "--compressed", "/sdcard/ui.xml", check=False)
    raw = adb("shell", "cat", "/sdcard/ui.xml", check=False)
    start, end = raw.find("<?xml"), raw.rfind("</hierarchy>")
    if start < 0 or end < 0:
        return []
    nodes = []
    for n in ET.fromstring(raw[start:end + len("</hierarchy>")]).iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            nodes.append({"text": n.get("text", ""), "rid": n.get("resource-id", ""), "desc": n.get("content-desc", ""),
                          "x1": x1, "y1": y1, "x2": x2, "y2": y2, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2})
    return nodes


def wait_for(pred, timeout=25, step=1.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        nodes = dump()
        if pred(nodes):
            return nodes
        time.sleep(step)
    return None


def rid(name):
    return lambda nodes: any(n["rid"] == name for n in nodes)


def text(s):
    return lambda nodes: any(n["text"] == s for n in nodes)


def tap(node):
    adb("shell", "input", "tap", str(node["cx"]), str(node["cy"]))


def tap_rid(name, timeout=20):
    nodes = wait_for(rid(name), timeout)
    if not nodes:
        raise RuntimeError("no node with id %s; on screen: %s" % (name, sorted({n["rid"] for n in dump() if n["rid"]})))
    tap(next(n for n in nodes if n["rid"] == name))


def open_knows():
    """From the chat screen to What Gnomon knows. Spec K1 replaced its button with THE PLAY: the saved chats and the old facts list
    are one tap further, on the Play's NOW tab. Returns True when the knows screen is up."""
    tap_rid("btn_open_play")
    if not wait_for(rid("play_screen"), 20):
        return False
    tap_rid("play_tab_now")
    tap_rid("btn_play_chats")
    return bool(wait_for(rid("knows_screen"), 20))


def close_knows():
    """Leaves What Gnomon knows and THE PLAY under it, back on the chat screen."""
    tap_rid("btn_close_knows")
    tap_rid("btn_close_play")


def resumed():
    out = adb("shell", "dumpsys", "activity", "activities", check=False)
    m = re.search(r"topResumedActivity=ActivityRecord\{\S+ \S+ (\S+)", out)
    return m.group(1) if m else ""


def holders():
    return adb("shell", "cmd", "role", "get-role-holders", "--user", "0", HOME_ROLE, check=False).strip()


def screenshot(name):
    path = os.path.join(OUT, name)
    with open(path, "wb") as fh:
        fh.write(adb("exec-out", "screencap", "-p", binary=True))
    return os.path.getsize(path)


def launch():
    adb("shell", "am", "start", "-n", PKG + "/.MainActivity")
    time.sleep(2.5)


def inside(outer, inner):
    return outer["x1"] <= inner["x1"] and outer["y1"] <= inner["y1"] and outer["x2"] >= inner["x2"] and outer["y2"] >= inner["y2"]


def need_rows(nodes):
    """The text inside each need_row, in screen order."""
    rows = [n for n in nodes if n["rid"] == "need_row"]
    rows.sort(key=lambda n: n["y1"])
    return [" | ".join(c["text"] for c in nodes if c["text"] and inside(r, c)) for r in rows]


def desc_of(nodes, prefix):
    return next((n["desc"] for n in nodes if n["desc"].startswith(prefix)), "")


def expected_line(hour, needs, held):
    """The calm line for a state with access and at least one need, from the plural resources."""
    hello = greeting_for(hour)
    if held > 0:
        return P("line_needs_you_held", needs, hello, needs, held)
    return P("line_needs_you", needs, hello, needs)


def pane_text(nodes, tag):
    """The natural-case description of the pane with test tag [tag]: the description node inside its bounds.
    Returns "" when the pane or its title is missing."""
    pane = next((n for n in nodes if n["rid"] == tag), None)
    if pane is None:
        return ""
    inner = [n for n in nodes if n is not pane and n["desc"] and inside(pane, n)]
    inner.sort(key=lambda n: (n["y1"], n["x1"]))
    return inner[0]["desc"] if inner else ""


def status_icons_light(path):
    """The status bar strip holds light (near white) icon pixels: legible on the dark sky."""
    from PIL import Image
    im = Image.open(path).convert("L")
    w, h = im.size
    strip = im.crop((int(w * 0.04), int(h * 0.012), int(w * 0.30), int(h * 0.035)))
    return sum(1 for v in strip.get_flattened_data() if v >= 200) >= 30 if hasattr(strip, "get_flattened_data") \
        else sum(1 for v in strip.getdata() if v >= 200) >= 30


# ---------------------------------------------------------------- the run

def drive():
    obs = {}
    shots = []
    seen = []  # every text and description read off the screen, to look for banned wording

    def shot(i):
        name, kind = SHOTS[i]
        shots.append({"file": name, "kind": kind, "bytes": screenshot(name)})

    adb("uninstall", PKG, check=False)
    original_home = holders()
    is24 = device_is_24h()
    adb("install", "-r", DEBUG_APK)
    adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    # Posts from an earlier run belong to the shell package; stopping it cancels them, so every run starts clean.
    adb("shell", "am", "force-stop", "com.android.shell", check=False)
    launch()

    # 1. Onboarding: both steps missing, nothing in the list.
    nodes = wait_for(rid("setup_pane"))
    seen += [n["text"] + n["desc"] for n in nodes or []]
    obs["onboarding_shows_both_steps"] = bool(nodes) and any(n["rid"] == "btn_set_home" for n in nodes) \
        and any(n["rid"] == "btn_allow_notifications" for n in nodes) and pane_text(nodes, "setup_pane") == P("setup_title", 2, 2)
    # Without notification access nothing may claim that nothing needs you or that nothing is waiting.
    alltext = " ".join(n["text"] + " " + n["desc"] for n in nodes or []).lower()
    line0 = next((n["text"] for n in nodes or [] if n["rid"] == "gnomon_line"), "")
    obs["onboarding_claims_nothing"] = bool(nodes) and line0 in {S("line_no_access", greeting_for(h)) for h in device_hours()} \
        and not any(w in alltext for w in ("nothing needs", "nothing else", "none held back", "waiting", "all clear"))
    shot(0)
    obs["status_icons_light"] = status_icons_light(os.path.join(OUT, SHOTS[0][0]))

    # 2. The real home role prompt: pick Gnomon, accept.
    tap_rid("btn_set_home")
    prompt = wait_for(text("Set Gnomon as your default home app?"))
    obs["role_prompt_is_the_stock_dialog"] = bool(prompt) and any(n["rid"] == "android:id/button1" for n in prompt)
    if prompt:
        pick = next((n for n in prompt if n["text"] == "Gnomon"), None)
        if pick:
            tap(pick)
            time.sleep(1)
        tap_rid("android:id/button1")
    time.sleep(2)
    obs["home_role_held_by_gnomon"] = holders() == PKG

    # 3. The notification access link opens the system screen, then the listener is granted.
    launch()
    tap_rid("btn_allow_notifications")
    time.sleep(2)
    obs["listener_link_opens_system_screen"] = "NotificationAccessSettings" in resumed()
    adb("shell", "input", "keyevent", "4")
    time.sleep(1)
    adb("shell", "cmd", "notification", "allow_listener", LISTENER)
    time.sleep(2)
    live = adb("shell", "dumpsys", "notification", check=False)
    obs["listener_bound_by_the_system"] = re.search(r"Live notification listeners.*?ComponentInfo\{" + re.escape(LISTENER), live, re.S) is not None

    # 4. The Home key now opens Gnomon: it really is the home app. Setup pane is gone.
    adb("shell", "input", "keyevent", "3")
    time.sleep(2.5)
    obs["home_key_opens_gnomon"] = resumed().startswith(PKG)
    nodes = wait_for(rid("gnomon_line")) or []
    obs["setup_gone_after_grants"] = bool(nodes) and not any(n["rid"] == "setup_pane" for n in nodes)
    now = adb("shell", "date", "+%H:%M").strip()
    obs["led_clock_matches_device"] = bool(nodes) and desc_of_rid(nodes, "led_clock") in clock_window(now, is24)
    seen += [n["text"] + n["desc"] for n in nodes]
    before = need_rows(nodes)
    line1 = next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "")
    # With access and an empty list the line is a timed answer; the emulator image may hold a notification of its own.
    mh = re.match(plural_regex("held_back_title"), pane_text(nodes, "held_back_pane"))
    held0 = int(mh.group(1)) if mh else 0
    timed = {S("line_all_clear", greeting_for(h), spoken_time(hh, mm, is24)) for h in device_hours() for hh, mm in minute_pair(now)}
    if held0 > 0:
        # The emulator image may hold a low-importance notification of its own, which is now counted as held back.
        timed = {P("line_all_clear_held", held0, greeting_for(h), spoken_time(hh, mm, is24), held0) for h in device_hours() for hh, mm in minute_pair(now)}
    obs["empty_list_gives_timed_answer"] = bool(before) or line1 in timed
    obs["no_conversation_before_posting"] = len(before) < 5 and not any("Ada" in r for r in before)
    shot(1)

    # 5. Real notifications through the platform service. The shell posts what an unknown app would: six plain notifications
    # (the control: they start held back) and one media notification. A stand-in app posts what Gnomon surfaces cold, by
    # structure alone: a call, an alarm, two reminders and, last, a conversation the system itself flags.
    work = tempfile.mkdtemp(prefix="gnomon-poster.")
    try:
        adb("install", "-r", poster.build(work))
    finally:
        shutil.rmtree(work, ignore_errors=True)
    adb("shell", "pm", "grant", poster.PKG, "android.permission.POST_NOTIFICATIONS")
    for i in range(1, 7):
        sh("cmd notification post -t 'Plain %d' gnplain%d 'Plain body %d'" % (i, i, i))
    sh("cmd notification post -S media -t 'MEDIA-SENTINEL' gnmedia 'Artist'")
    sh(poster.post_command("call", channel="calls", category="call", title="Dialer", text="Missed call"))
    sh(poster.post_command("alarm", channel="alarms", category="alarm", title="Clock", text="Wake up"))
    sh(poster.post_command("rem1", channel="agenda", category="reminder", title="Dentist", text="Tomorrow at three"))
    sh(poster.post_command("rem2", channel="agenda", category="reminder", title="Rent", text="Due on the first"))
    time.sleep(1.5)
    sh(poster.post_command("ada", channel="chat", person="Ada", conv=True, title="Ada", text="Lunch at noon?"))
    nodes = wait_for(lambda ns: len(need_rows(ns)) >= 5 and pane_text(ns, "needs_pane") == P("needs_you_title", 5, 5), 30) or []
    rows = need_rows(nodes)
    obs["needs_you_has_five_rows"] = len(rows) == 5
    # The control: the six plain notifications were posted too, and none of them is on the list.
    obs["plain_control_is_held"] = bool(rows) and not any("Plain" in r for r in rows)
    obs["conversation_ranked_first"] = bool(rows) and "Ada" in rows[0] and "Lunch at noon?" in rows[0]
    seen += [n["text"] + n["desc"] for n in nodes]
    m = re.match(plural_regex("held_back_title"), pane_text(nodes, "held_back_pane"))
    held_n = int(m.group(1)) if m else -1
    # The six plain notifications start held back; an emulator image may hold more of its own, so at least six are held back.
    obs["held_back_counts_the_rest"] = held_n >= 6
    hour = int(now.split(":")[0])
    line = next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "")
    obs["gnomon_line_is_the_template"] = bool(m) and line == expected_line(hour, 5, held_n)
    obs["media_never_listed"] = bool(nodes) and not any("MEDIA-SENTINEL" in n["text"] for n in nodes)
    shot(2)

    # 6. Drawer: every launchable app but Gnomon, sorted; search narrows by label substring.
    tap_rid("prompt_bar")
    nodes = wait_for(rid("drawer")) or []
    labels = [n["text"] for n in sorted((x for x in nodes if x["rid"] == "app_row"), key=lambda x: x["y1"])]
    obs["drawer_lists_apps_sorted"] = len(labels) >= 5 and labels == sorted(labels, key=str.lower)
    seen += [n["text"] + n["desc"] for n in nodes]
    obs["no_handled_word_on_screen"] = bool(seen) and not any("handled" in t.lower() for t in seen)
    shot(3)
    tap_rid("drawer_search")
    time.sleep(0.5)
    adb("shell", "input", "text", "gnom")
    time.sleep(1.2)
    nodes = dump()
    obs["drawer_excludes_gnomon"] = any(n["rid"] == "drawer" for n in nodes) and not any(n["rid"] == "app_row" for n in nodes)
    for _ in range(4):
        adb("shell", "input", "keyevent", "67")
    adb("shell", "input", "text", "set")
    time.sleep(1.2)
    nodes = dump()
    found = [n["text"] for n in nodes if n["rid"] == "app_row"]
    obs["search_narrows_by_substring"] = 1 <= len(found) < len(labels) and all("set" in f.lower() for f in found)
    shot(4)

    # 7. Launch an app from the drawer, then Home returns to Gnomon.
    target = next((n for n in nodes if n["rid"] == "app_row" and n["text"] == "Settings"), None)
    if target:
        tap(target)
        time.sleep(2.5)
    obs["drawer_launches_an_app"] = target is not None and resumed().startswith("com.android.settings")
    adb("shell", "input", "keyevent", "3")
    time.sleep(2)
    obs["home_returns_after_launch"] = resumed().startswith(PKG)

    # 7b. Reach, with usage access denied and then granted.
    obs.update(reach_checks())

    # 8. Leave cleanly, as Settings, Default apps, Home app does: give the role back to the earlier launcher. Home no
    # longer opens Gnomon and the app uninstalls.
    if original_home and original_home != PKG:
        adb("shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, original_home, check=False)
    time.sleep(1.5)
    adb("shell", "input", "keyevent", "3")
    time.sleep(2)
    obs["leaves_cleanly"] = bool(original_home) and original_home != PKG and holders() == original_home \
        and not resumed().startswith(PKG)
    adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    adb("uninstall", poster.PKG, check=False)
    adb("uninstall", PKG, check=False)
    return obs, shots


def open_security():
    """Home, then the drawer, then the Security screen, scrolled until the Reach switch is on screen."""
    # A usage-access change can restart the app's process, and a tap that lands while the home screen is still coming
    # back is lost; so the drawer is asked for up to three times, each after Home and a wait for the prompt bar.
    for _ in range(3):
        adb("shell", "input", "keyevent", "3")
        time.sleep(1.5)
        tap_rid("prompt_bar")
        if wait_for(rid("drawer"), 8):
            break
    tap_rid("drawer_security_button")
    if not wait_for(rid("security_screen")):
        return []
    for _ in range(4):
        nodes = dump()
        if any(n["rid"] in ("btn_reach_on", "btn_reach_off") for n in nodes):
            return nodes
        adb("shell", "input", "swipe", "540", "1500", "540", "700")
        time.sleep(0.6)
    return dump()


def reach_files():
    """The reach files in the app's no-backup folder (debug build, so run-as can list it)."""
    out = adb("shell", "run-as", PKG, "ls", "no_backup", check=False)
    return [f for f in out.split() if f.startswith("reach_")]


def reach_checks():
    """Reach is opt-in: off by default, nothing counted while usage access is denied, counted once it is granted, and turning
    it off deletes the counts."""
    obs = {}
    adb("shell", "cmd", "appops", "set", PKG, "GET_USAGE_STATS", "deny", check=False)
    nodes = open_security()
    obs["reach_off_by_default"] = any(n["rid"] == "btn_reach_on" for n in nodes) and not any(n["rid"] == "reach_line" for n in nodes) \
        and not reach_files()
    tap_rid("btn_reach_off" if any(n["rid"] == "btn_reach_off" for n in nodes) else "btn_reach_on")
    nodes = wait_for(rid("reach_needs_access"), 10) or []
    obs["reach_denied_counts_nothing"] = bool(nodes) and not any(n["rid"] == "reach_line" for n in nodes)
    # Granted: a visit to another app, then back, twice, so the first is long over when Gnomon next reads usage.
    adb("shell", "cmd", "appops", "set", PKG, "GET_USAGE_STATS", "allow", check=False)
    for _ in range(2):
        adb("shell", "am", "start", "-n", "com.android.settings/.Settings", check=False)
        time.sleep(2.5)
        adb("shell", "input", "keyevent", "3")
        time.sleep(2.5)
    nodes = open_security()
    obs["reach_granted_shows_counts"] = any(n["rid"] == "btn_reach_off" for n in nodes) and not any(n["rid"] == "reach_needs_access" for n in nodes) \
        and any(n["rid"] == "reach_line" and "visit" in n["text"] for n in nodes) and bool(reach_files())
    tap_rid("btn_reach_off")
    nodes = wait_for(rid("btn_reach_on"), 10) or []
    obs["reach_off_deletes_counts"] = bool(nodes) and not any(n["rid"] == "reach_line" for n in nodes) and not reach_files()
    adb("shell", "input", "keyevent", "3")
    time.sleep(1.5)
    return obs


def desc_of_rid(nodes, name):
    return next((n["desc"] for n in nodes if n["rid"] == name), "")


def minute_pair(hhmm):
    """The device minute just read and the one before it, as (hour, minute): the clock redraws every 15 seconds."""
    h, m = map(int, hhmm.split(":"))
    prev = (h * 60 + m - 1) % 1440
    return [(h, m), (prev // 60, prev % 60)]


def clock_window(hhmm, is24):
    """What the clock's description may read: the device minute just read, or the one before it."""
    return {spoken_time(h, m, is24) for h, m in minute_pair(hhmm)}


def device_hours():
    """The hour the device shows and the one before it, in case the hour turned during the run."""
    h = int(adb("shell", "date", "+%H").strip())
    return (h, (h - 1) % 24)


def plural_regex(name):
    """A regex for the 'other' form of plural [name] with the count captured: 'Held back 3' gives (\\d+) for the 3."""
    return "^" + re.escape(PLU[name]["other"]).replace(re.escape("%d"), r"(\d+)") + "$"


# ---------------------------------------------------------------- the judge

def evaluate(obs):
    """{check: ok}. Every observation must be exactly True; a missing one fails."""
    wanted = [
        "onboarding_shows_both_steps", "onboarding_claims_nothing", "status_icons_light", "empty_list_gives_timed_answer", "no_handled_word_on_screen", "role_prompt_is_the_stock_dialog",
        "home_role_held_by_gnomon", "listener_link_opens_system_screen", "listener_bound_by_the_system",
        "home_key_opens_gnomon", "setup_gone_after_grants", "no_conversation_before_posting", "led_clock_matches_device", "needs_you_has_five_rows",
        "conversation_ranked_first", "plain_control_is_held", "held_back_counts_the_rest", "gnomon_line_is_the_template", "media_never_listed",
        "drawer_lists_apps_sorted", "drawer_excludes_gnomon", "search_narrows_by_substring", "drawer_launches_an_app",
        "home_returns_after_launch", "reach_off_by_default", "reach_denied_counts_nothing", "reach_granted_shows_counts",
        "reach_off_deletes_counts", "leaves_cleanly",
    ]
    return {k: obs.get(k) is True for k in wanted}


def run():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = start_emulator()
    try:
        obs, shots = run_pinned(drive)
    finally:
        restore_animation_scales()
        stop_emulator(proc)
    checks = evaluate(obs)
    fails = [k for k, ok in checks.items() if not ok]
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "observations": obs, "checks": checks, "shots": shots}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("E2E_RESULT pass=%d fails=%d" % (1 if not fails else 0, len(fails)))
    return 0 if not fails else 1


def selftest():
    good = {k: True for k in evaluate({})}
    assert not [k for k, ok in evaluate(good).items() if not ok], "the all-true control must pass"
    flips = ["home_role_held_by_gnomon", "listener_bound_by_the_system", "conversation_ranked_first",
             "media_never_listed", "drawer_excludes_gnomon"]
    caught = 0
    for k in flips:
        bad = copy.deepcopy(good)
        bad[k] = False
        caught += 1 if not all(evaluate(bad).values()) else 0
    bad = copy.deepcopy(good)
    del bad["needs_you_has_five_rows"]
    missing_caught = not all(evaluate(bad).values())
    zone_ok = zone_restore_selftest()
    print("E2E_SELFTEST caught=%d of %d missing_observation_caught=%s zone_restored_on_failed_pin=%s" % (
        caught, len(flips), missing_caught, zone_ok))
    return 0 if caught == len(flips) and missing_caught and zone_ok else 1


def zone_restore_selftest():
    """The failure path of the time-zone pin, against a fake adb: the clock never reaches the night band, the pin
    raises, and the original zone and automatic-zone setting must still be put back (and a second case: the body
    fails after a good pin). No device is touched."""
    global adb
    real = adb

    def run_case(local_hour, body):
        global adb
        log = []

        def fake(*args, check=True, binary=False, timeout=90):
            log.append(args)
            if args[:3] == ("shell", "getprop", "persist.sys.timezone"):
                return "America/Chicago\n"
            if args[:4] == ("shell", "settings", "get", "global"):
                return "1\n"
            if args[:3] == ("shell", "date", "-u"):
                return "17\n"
            if args[:2] == ("shell", "date"):
                return "%02d\n" % local_hour
            return ""
        adb = fake
        raised = False
        try:
            run_pinned(body)
        except RuntimeError:
            raised = True
        finally:
            adb = real
        return raised, log

    def boom():
        raise RuntimeError("body failed")

    try:
        raised, log = run_case(12, lambda: None)  # the clock stays at midday: the pin must fail
        failed_pin = raised and ("shell", "cmd", "alarm", "set-timezone", "America/Chicago") in log \
            and ("shell", "settings", "put", "global", "auto_time_zone", "1") in log
        raised, log = run_case(1, boom)  # the pin works, the body fails
        failed_body = raised and ("shell", "cmd", "alarm", "set-timezone", "America/Chicago") in log \
            and ("shell", "settings", "put", "global", "auto_time_zone", "1") in log
        raised, log = run_case(1, lambda: None)  # success restores too
        ok_path = (not raised) and ("shell", "settings", "put", "global", "auto_time_zone", "1") in log
        return bool(failed_pin and failed_body and ok_path)
    finally:
        adb = real


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
