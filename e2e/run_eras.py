#!/usr/bin/env python3
"""Emulator end to end for the era picker (headless AVD, software rendering).

    run_eras.py run        pick each of the four eras through the real picker, check the choice persists across a
                           force stop and relaunch, check the home screen keeps working and its words do not change,
                           and write e2e/out/eras/results.json with screenshots for the era judge
    run_eras.py perf       cold-start time of the app in each era (median of three `am start -W` runs)
    run_eras.py selftest   prove the verdict of this run catches flipped observations

Era switching goes through the screen a person uses: the drawer, the ERA button, the era row. Nothing here sets the
era by an intent extra or a debug hook. The listener is granted through the platform's own notification service and
every notification is posted through it. Nothing here touches a real phone. Pattern from an earlier project by the
same author (MIT); the adb and uiautomator helpers come from e2e/run_e2e.py.
"""
import copy
import json
import os
import re
import statistics
import sys
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poster  # noqa: E402
import run_e2e as base  # noqa: E402  (helpers only; its own run is guarded by __main__)

ROOT = base.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "eras")
PKG = base.PKG
LISTENER = base.LISTENER
# Era names and the no-access copy come from the resource files the app ships; the picker rows are read from the screen.
ERAS = [(era, base.S("era_%s_label" % era)) for era in ("phosphor70", "home4", "console8", "field16")]
DEFAULT_ERA = "field16"
COLD_BUDGET_MS = 1500
COLD_DELTA_MS = 250
NO_ACCESS_NEEDS = base.S("needs_you_empty_no_access")
NO_ACCESS_HELD = base.S("held_back_body_no_access")
WANTED = ["picked_shows_its_name", "picked_row_present", "no_access_copy_exact", "home_pieces_present",
          "clock_reads_as_time", "drawer_lists_apps", "persists_across_relaunch", "needs_you_rows_show",
          "gnomon_line_is_the_template", "words_identical_noaccess", "words_identical_access", "no_handled_word"]


# ---------------------------------------------------------------- ui helpers

def dump_app():
    """Every node of the app's own window, with text, description, id and bounds."""
    base.adb("shell", "uiautomator", "dump", "--compressed", "/sdcard/ui.xml", check=False)
    raw = base.adb("shell", "cat", "/sdcard/ui.xml", check=False)
    start, end = raw.find("<?xml"), raw.rfind("</hierarchy>")
    if start < 0 or end < 0:
        return []
    nodes = []
    for n in ET.fromstring(raw[start:end + len("</hierarchy>")]).iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m and n.get("package") == PKG:
            x1, y1, x2, y2 = map(int, m.groups())
            nodes.append({"text": n.get("text", ""), "rid": n.get("resource-id", ""), "desc": n.get("content-desc", ""),
                          "x1": x1, "y1": y1, "x2": x2, "y2": y2, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2})
    return nodes


def wait_app(pred, timeout=25, step=1.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        nodes = dump_app()
        if pred(nodes):
            return nodes
        time.sleep(step)
    return None


def tap_id(name, timeout=20):
    nodes = wait_app(base.rid(name), timeout)
    if not nodes:
        raise RuntimeError("no node with id " + name)
    base.tap(next(n for n in nodes if n["rid"] == name))


def desc_of(nodes, name):
    return next((n["desc"] for n in nodes if n["rid"] == name), None)


def open_picker():
    """Drawer, then ERA: the way a person reaches it."""
    tap_id("prompt_bar")
    if not wait_app(base.rid("drawer")):
        raise RuntimeError("the drawer did not open")
    tap_id("drawer_era_button")
    nodes = wait_app(base.rid("era_screen"))
    if not nodes:
        raise RuntimeError("the picker did not open")
    return nodes


def close_picker():
    tap_id("btn_close_era")
    wait_app(lambda ns: not any(n["rid"] == "era_screen" for n in ns))
    tap_id("btn_close_drawer")
    wait_app(base.rid("prompt_bar"))


def pick(era_id, label):
    """From the home screen: open the picker, tap the era row, return the picker nodes once it shows the new era."""
    open_picker()
    tap_id("era_option_" + era_id)
    return wait_app(lambda ns: desc_of(ns, "era_current") == label, 15) or []


def shot(name):
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, name)
    with open(path, "wb") as fh:
        fh.write(base.adb("exec-out", "screencap", "-p", binary=True))
    return os.path.getsize(path)


def home_words(nodes):
    """Every word the home screen shows, minus the clock (which moves with the time)."""
    return sorted((n["text"] or n["desc"]) for n in nodes if (n["text"] or n["desc"]) and n["rid"] != "led_clock")


def all_home_words():
    """home_words over the whole scrolling column: an era with taller type pushes the last controls below the fold."""
    seen = set(home_words(dump_app()))
    base.adb("shell", "input", "swipe", "540", "1700", "540", "500", "400")
    time.sleep(0.8)
    seen |= set(home_words(dump_app()))
    base.adb("shell", "input", "swipe", "540", "500", "540", "1700", "400")
    time.sleep(0.8)
    return sorted(seen)


def greeting(hour):
    return base.greeting_for(hour)


def device_hours():
    h = int(base.adb("shell", "date", "+%H").strip())
    return (h, (h - 1) % 24)


# ---------------------------------------------------------------- the run

def drive():
    """The whole run with the home role held by Gnomon, and the earlier holder given back on every path. The role is a run
    condition, not part of what is judged: with it held the setup pane shows only the missing listener step, and the five
    need rows plus the held-back pane then fit the screen in all four eras. Without it the pane carries a second step and
    the held-back pane scrolls out of view in the taller eras, so the word lists differ for layout reasons. An earlier
    run used to leave the role held and this one passed by that accident."""
    original = base.holders()
    try:
        return _drive_body()
    finally:
        if original and original != PKG:
            base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", base.HOME_ROLE, original, check=False)


def _drive_body():
    obs = {era: {} for era, _ in ERAS}
    shots = []
    words = {"noaccess": {}, "access": {}}
    fresh = {}

    def keep(name, era, kind):
        shots.append({"file": name, "era": era, "kind": kind, "bytes": shot(name)})

    base.adb("uninstall", PKG, check=False)
    base.adb("install", "-r", base.DEBUG_APK)
    base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", base.HOME_ROLE, PKG, check=False)
    base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    base.launch()
    wait_app(base.rid("prompt_bar"))

    # A fresh install is in the default era.
    nodes = open_picker()
    fresh["default_is_field16"] = desc_of(nodes, "era_current") == dict(ERAS)[DEFAULT_ERA]
    close_picker()

    # Phase A: no notification access. Pick, look, relaunch, look again.
    for era, label in ERAS:
        o = obs[era]
        nodes = pick(era, label)
        o["picked_shows_its_name"] = desc_of(nodes, "era_current") == label
        o["picked_row_present"] = any(n["rid"] == "era_option_" + era for n in nodes)
        keep(era + "-picker.png", era, "picker")
        close_picker()
        time.sleep(1.0)
        home = dump_app()
        line = next((n["text"] for n in home if n["rid"] == "gnomon_line"), "")
        o["no_access_copy_exact"] = any(n["text"] == NO_ACCESS_NEEDS for n in home) \
            and any(n["text"] == NO_ACCESS_HELD for n in home) \
            and any(line == base.S("line_no_access", greeting(h)) for h in device_hours())
        o["home_pieces_present"] = all(any(n["rid"] == r for n in home) for r in
                                       ("led_clock", "gnomon_line", "prompt_bar", "needs_pane", "held_back_pane", "setup_pane"))
        o["clock_reads_as_time"] = re.fullmatch(r"\d{1,2}:\d\d( [AP]M)?", desc_of(home, "led_clock") or "") is not None
        words["noaccess"][era] = all_home_words()
        keep(era + "-home-noaccess.png", era, "home_noaccess")
        tap_id("prompt_bar")
        drawer = wait_app(base.rid("drawer")) or []
        labels = [n["text"] for n in sorted((x for x in drawer if x["rid"] == "app_row"), key=lambda x: x["y1"])]
        o["drawer_lists_apps"] = len(labels) >= 5 and labels == sorted(labels, key=str.lower)
        keep(era + "-drawer.png", era, "drawer")
        tap_id("btn_close_drawer")
        wait_app(base.rid("prompt_bar"))
        base.adb("shell", "am", "force-stop", PKG)
        time.sleep(1)
        base.launch()
        wait_app(base.rid("prompt_bar"))
        nodes = open_picker()
        o["persists_across_relaunch"] = desc_of(nodes, "era_current") == label
        close_picker()

    # Phase B: grant the listener, post real notifications, walk the eras again with the app open, so these shots
    # are taken right after the switch with no restart.
    base.adb("shell", "cmd", "notification", "allow_listener", LISTENER)
    time.sleep(2)
    # The app reads access state when it comes back to the front, as after the system Notification access screen.
    base.adb("shell", "input", "keyevent", "3")
    time.sleep(1.5)
    base.launch()
    wait_app(base.rid("prompt_bar"))
    # Six plain notifications are a control (they start held back); a stand-in app posts the five that surface cold.
    poster.install(base.adb)
    for i in range(1, 7):
        base.sh("cmd notification post -t 'Plain %d' gnplain%d 'Plain body %d'" % (i, i, i))
    poster.post_surfacing(base.sh)
    wait_app(lambda ns: sum(1 for n in ns if n["rid"] == "need_row") >= 5, 30)
    for era, label in ERAS:
        o = obs[era]
        pick(era, label)
        close_picker()
        time.sleep(1.0)
        home = dump_app()
        o["needs_you_rows_show"] = sum(1 for n in home if n["rid"] == "need_row") == 5 \
            and any(n["desc"] == base.P("needs_you_title", 5, 5) for n in home)
        line = next((n["text"] for n in home if n["rid"] == "gnomon_line"), "")
        # The line may end with the held-back clause, so the check is the start of the five-things sentence.
        o["gnomon_line_is_the_template"] = any(
            line.startswith(base.P("line_needs_you", 5, greeting(h), 5).rstrip(".")) for h in device_hours())
        words["access"][era] = all_home_words()

    # The era judge looks at the clear sky below the panes, and five need rows (each with its reason and its teaching
    # buttons) now fill that part of the screen. So the shots are taken once the rows are gone: the stand-in app's
    # notifications and the shell's are cancelled, and each era is looked at again with an empty list.
    poster.uninstall(base.adb)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    wait_app(lambda ns: not any(n["rid"] == "need_row" for n in ns), 30)
    for era, label in ERAS:
        pick(era, label)
        close_picker()
        time.sleep(1.0)
        keep(era + "-home.png", era, "home")

    for state in ("noaccess", "access"):
        same = all(words[state][era] == words[state][ERAS[0][0]] for era, _ in ERAS)
        for era, _ in ERAS:
            obs[era]["words_identical_" + state] = same and len(words[state][era]) > 0
    seen = [w for st in words.values() for ws in st.values() for w in ws]
    for era, _ in ERAS:
        obs[era]["no_handled_word"] = bool(seen) and not any("handled" in w.lower() for w in seen)

    base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    poster.uninstall(base.adb)
    base.adb("uninstall", PKG, check=False)
    return obs, fresh, shots


def evaluate(obs, fresh):
    """(eras that passed, failing check names). Every observation must be exactly True; a missing one fails."""
    fails, passed = [], 0
    for era, _ in ERAS:
        bad = [era + ":" + k for k in WANTED if obs.get(era, {}).get(k) is not True]
        fails += bad
        passed += 0 if bad else 1
    if fresh.get("default_is_field16") is not True:
        fails.append("fresh_install:default_is_field16")
    return passed, fails


def run():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = base.start_emulator()
    try:
        # The home screenshots are taken in the night band whatever the real time of day is.
        obs, fresh, shots = base.run_pinned(drive)
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = evaluate(obs, fresh)
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "observations": obs, "fresh": fresh, "shots": shots}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("ERAS_E2E_RESULT eras=%d pass=%d fails=%d" % (len(ERAS), passed, len(fails)))
    return 0 if not fails else 1


# ---------------------------------------------------------------- cold start

def cold_start_ms():
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1.5)
    out = base.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    m = re.search(r"TotalTime:\s*(\d+)", out)
    if not m:
        raise RuntimeError("no TotalTime in: " + out)
    return int(m.group(1))


def perf_drive():
    base.adb("uninstall", PKG, check=False)
    base.adb("install", "-r", base.DEBUG_APK)
    base.launch()
    wait_app(base.rid("prompt_bar"))
    medians = {}
    for era, label in ERAS:
        nodes = pick(era, label)
        if desc_of(nodes, "era_current") != label:
            raise RuntimeError("could not pick " + era)
        # One discarded cold start first: the earliest launches after an install run before the system has finished
        # its own background compile of the app, and that cost lands on whichever era happens to be measured first.
        cold_start_ms()
        runs = [cold_start_ms() for _ in range(3)]
        medians[era] = int(statistics.median(runs))
        print("COLD_START era=%s median_ms=%d runs=3" % (era, medians[era]))
        print("  runs: %s" % runs, file=sys.stderr)
        wait_app(base.rid("prompt_bar"))
    base.adb("uninstall", PKG, check=False)
    return medians


def perf():
    os.makedirs(OUT, exist_ok=True)
    proc = base.start_emulator()
    try:
        medians = perf_drive()
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    ref = medians[DEFAULT_ERA]
    if all(m <= COLD_BUDGET_MS and m - ref <= COLD_DELTA_MS for m in medians.values()):
        print("ERAS_PERF_OK budget_ms=%d delta_ms=%d" % (COLD_BUDGET_MS, COLD_DELTA_MS))
        return 0
    print("ERAS_PERF_FAIL budget_ms=%d delta_ms=%d medians=%s" % (COLD_BUDGET_MS, COLD_DELTA_MS, medians))
    return 1


# ---------------------------------------------------------------- the verdict of this run

def selftest():
    good = {era: {k: True for k in WANTED} for era, _ in ERAS}
    ok_fresh = {"default_is_field16": True}
    passed, fails = evaluate(good, ok_fresh)
    assert passed == len(ERAS) and not fails, "the all-true control must pass"
    flips = [("phosphor70", "persists_across_relaunch"), ("home4", "no_access_copy_exact"),
             ("console8", "words_identical_access"), ("field16", "needs_you_rows_show")]
    caught = 0
    for era, k in flips:
        bad = copy.deepcopy(good)
        bad[era][k] = False
        caught += 1 if evaluate(bad, ok_fresh)[1] else 0
    bad = copy.deepcopy(good)
    del bad["home4"]["drawer_lists_apps"]
    missing = bool(evaluate(bad, ok_fresh)[1])
    default_flip = bool(evaluate(good, {"default_is_field16": False})[1])
    print("ERAS_E2E_SELFTEST caught=%d of %d missing_observation_caught=%s default_flip_caught=%s" % (
        caught, len(flips), missing, default_flip))
    return 0 if caught == len(flips) and missing and default_flip else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else perf() if cmd == ["perf"] else selftest() if cmd == ["selftest"] else 2)
