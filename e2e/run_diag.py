#!/usr/bin/env python3
"""Emulator end to end for diagnostics (headless AVD, software rendering).

    run_diag.py run        force a real crash on the debug build and read what Gnomon recorded; prints DIAG_E2E_RESULT
    run_diag.py selftest   prove the judge catches seven deliberately flipped observations

What is real: the listener is granted through the platform's notification service and bound by the system, the home role is
held by Gnomon, a notification carrying a run-time canary is posted through the platform, a memory fact carrying a second
run-time canary is added through What Gnomon knows, and the crash is a real uncaught exception thrown on the main thread by the
debug-only receiver, whose message carries BOTH canaries (so the planted text IS the exception message). The app is driven only
through adb and uiautomator. After the crash the process must be gone, the relaunched app must show the crash on its health
screen, the report must hold the trace and neither canary, the share button must open the system chooser, and every file under
the app's data directory is read with run-as (debug build) for the notification canary; the diagnostics folder is read for the
memory canary too (the encrypted chat store holds that one on purpose, so only the diagnostics folder is held to it).
Pattern from run_e2e.py in this folder.
"""
import copy
import os
import random
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import run_e2e as e  # noqa: E402  (the shared emulator, adb and uiautomator helpers)

ROOT = e.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "diag")
PKG = e.PKG
RECEIVER = PKG + "/.debug.CrashNowReceiver"
MAX_EVENTS_BYTES = 24 * 1024
MAX_EVENTS = 300
MAX_CRASH_BYTES = 8 * 1024

# What a passing run reads, in the order the result line prints them.
EXPECTED = [
    ("crash_died", 1), ("relaunch_ok", 1), ("health_before", "nocrash"), ("health_after", "crash"), ("exit_event", 1),
    ("trace_in_report", 1), ("canary_in_report", 0), ("canary_in_files", 0), ("memory_canary_added", 1),
    ("memory_canary_in_report", 0), ("memory_canary_in_diag", 0), ("canary_posted", 1), ("chooser", 1), ("caps_ok", 1),
]
# Observations that gate the run but are not part of the printed line: the file scan must be able to see a known string.
CONTROLS = [("scan_control", 1)]


def evaluate(obs):
    """{check: ok}: every observation must equal what a good run reads, and a missing one fails."""
    return {k: obs.get(k) == want for k, want in EXPECTED + CONTROLS}


def result_line(obs, fails):
    parts = ["%s=%s" % (k, obs.get(k, "missing")) for k, _ in EXPECTED]
    return "DIAG_E2E_RESULT " + " ".join(parts) + " pass=%d" % (0 if fails else 1)


# ---------------------------------------------------------------- device helpers

def node_text(tag, scroll=0):
    """The text of the node with test tag [tag], swiping up to [scroll] times to bring it on screen; "" when absent."""
    for _ in range(scroll + 1):
        nodes = e.dump()
        for n in nodes:
            if n["rid"] == tag:
                return n["text"]
        if scroll:
            e.sh("input swipe 540 1700 540 700 300")
            time.sleep(0.8)
    return ""


def pid():
    return e.sh("pidof %s" % PKG, check=False).strip()


def close_keyboard():
    for _ in range(3):
        if "mInputShown=true" not in e.sh("dumpsys input_method", check=False):
            return
        e.sh("input keyevent 4")
        time.sleep(1.2)


def dismiss_crash_dialog():
    """The system's 'keeps stopping' dialog, when it is up."""
    nodes = e.dump()
    for n in nodes:
        if n["rid"] == "android:id/aerr_close" or n["text"] == "Close app":
            e.tap(n)
            time.sleep(1)
            return True
    return False


def run_as(cmd):
    return e.sh("run-as %s sh -c \"%s\"" % (PKG, cmd), check=False)


def open_health():
    """Home, drawer, Health. Returns True when the health screen is up."""
    e.tap_rid("prompt_bar")
    if not e.wait_for(e.rid("drawer"), 20):
        return False
    e.tap_rid("drawer_health_button")
    return bool(e.wait_for(e.rid("health_screen"), 20))


def add_memory_fact(canary):
    """Add a fact carrying [canary] through What Gnomon knows; True when it is listed afterwards."""
    e.tap_rid("chat_button")
    if not e.wait_for(e.rid("chat_screen"), 30):
        return False
    e.tap_rid("btn_open_knows")
    if not e.wait_for(e.rid("knows_screen"), 20):
        return False
    e.tap_rid("knows_add_input")
    time.sleep(0.5)
    e.sh("input text 'note%s%s'" % ("%s", canary))
    time.sleep(0.5)
    e.tap_rid("btn_add_fact")
    nodes = e.wait_for(lambda ns: any(n["rid"] == "knows_fact_text" and canary in n["text"] for n in ns), 20)
    close_keyboard()
    e.tap_rid("btn_close_knows")
    time.sleep(0.8)
    e.tap_rid("btn_done_chat")
    time.sleep(0.8)
    return bool(nodes)


# ---------------------------------------------------------------- the run

def drive():
    obs = {}
    rnd = random.Random()
    canary = "NOTIFCANARY%06d" % rnd.randrange(10 ** 6)
    memory_canary = "MEMCANARY%06d" % rnd.randrange(10 ** 6)
    original_home = e.holders()
    e.adb("uninstall", PKG, check=False)
    e.adb("install", "-r", e.DEBUG_APK)
    e.adb("shell", "cmd", "notification", "disallow_listener", e.LISTENER, check=False)
    e.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    e.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", e.HOME_ROLE, PKG, check=False)
    e.adb("shell", "cmd", "notification", "allow_listener", e.LISTENER, check=False)
    e.launch()
    if not e.wait_for(e.rid("chat_button"), 40):
        raise RuntimeError("the home screen did not come up")

    # 1. A memory fact whose text is the second canary, through the real store.
    obs["memory_canary_added"] = 1 if add_memory_fact(memory_canary) else 0

    # 2. The notification canary, posted through the platform; the listener sees it.
    e.sh("cmd notification post -t 'Canary title' gncanary '%s meet at the side door'" % canary)
    time.sleep(2)
    live = e.adb("shell", "dumpsys", "notification", "--noredact", check=False)
    obs["canary_posted"] = 1 if canary in live else 0

    # 3. Health before any crash.
    open_ok = open_health()
    before = node_text("health_last_crash") if open_ok else ""
    obs["health_before"] = "nocrash" if before == e.STR["health_no_crash"] else "other"
    e.screenshot("01-health-before.png")
    e.tap_rid("btn_close_health")
    time.sleep(0.8)

    # 4. The forced crash: the exception message carries both canaries.
    old_pid = pid()
    e.sh("am broadcast -n %s --es msg '%s-%s'" % (RECEIVER, canary, memory_canary))
    died = False
    end = time.time() + 25
    while time.time() < end:
        now = pid()
        if old_pid and now != old_pid:
            died = True
            break
        time.sleep(1)
    obs["crash_died"] = 1 if died else 0
    time.sleep(3)
    dismiss_crash_dialog()

    # 5. Relaunch and read the health screen again.
    e.launch()
    up = e.wait_for(e.rid("prompt_bar"), 40)
    obs["relaunch_ok"] = 1 if up else 0
    time.sleep(3)  # the exit history is read on a background thread after start
    health_ok = open_health() if up else False
    crash_text = node_text("health_last_crash") if health_ok else ""
    obs["health_after"] = "crash" if "java.lang.IllegalStateException" in crash_text and "CrashNowReceiver" in crash_text else "other"
    events = node_text("health_events", scroll=3) if health_ok else ""
    obs["exit_event"] = 1 if "System recorded an exit: crash" in events else 0
    e.screenshot("02-health-after.png")

    # 6. The report: the trace is in it, neither canary is.
    report = ""
    if health_ok:
        e.tap_rid("btn_report")
        if e.wait_for(e.rid("report_text"), 20):
            report = node_text("report_text")
    e.screenshot("03-report.png")
    obs["trace_in_report"] = 1 if "IllegalStateException" in report and "CrashNowReceiver" in report else 0
    obs["canary_in_report"] = 1 if canary in report else 0
    obs["memory_canary_in_report"] = 1 if memory_canary in report else 0

    # 7. Share opens the system chooser.
    chooser = 0
    if report:
        e.tap_rid("btn_share")
        end = time.time() + 15
        while time.time() < end:
            if "Chooser" in e.resumed():
                chooser = 1
                break
            time.sleep(1)
        e.screenshot("04-chooser.png")
        e.sh("input keyevent 4")
        time.sleep(1)
    obs["chooser"] = chooser

    # 8. The files on the phone, read with run-as (debug build).
    listing = run_as("find . -type f")
    obs["canary_in_files"] = 1 if run_as("grep -rlF %s . 2>/dev/null; true" % canary).strip() else 0
    obs["memory_canary_in_diag"] = 1 if run_as("grep -rlF %s no_backup/diag 2>/dev/null; true" % memory_canary).strip() else 0
    # The control: the same scan must find a string that is known to be in the crash record.
    obs["scan_control"] = 1 if "no_backup/diag/crash.txt" in run_as("grep -rlF IllegalStateException . 2>/dev/null; true") else 0
    diag_files = [l.strip() for l in listing.splitlines() if l.strip().endswith(("events.log", "crash.txt"))]
    events_bytes = int((run_as("wc -c < no_backup/diag/events.log").strip() or "0").split()[0] or 0)
    events_lines = int((run_as("wc -l < no_backup/diag/events.log").strip() or "0").split()[0] or 0)
    crash_bytes = int((run_as("wc -c < no_backup/diag/crash.txt").strip() or "0").split()[0] or 0)
    obs["caps_ok"] = 1 if (
        diag_files and all(f.startswith("./no_backup/diag/") for f in diag_files)
        and 0 < events_bytes <= MAX_EVENTS_BYTES and 0 < events_lines <= MAX_EVENTS and 0 < crash_bytes <= MAX_CRASH_BYTES
    ) else 0
    print("  files: %s events=%dB/%d lines crash=%dB" % (sorted(diag_files), events_bytes, events_lines, crash_bytes), file=sys.stderr, flush=True)

    # 9. Leave cleanly.
    if original_home and original_home != PKG:
        e.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", e.HOME_ROLE, original_home, check=False)
    e.adb("shell", "cmd", "notification", "disallow_listener", e.LISTENER, check=False)
    e.adb("shell", "input", "keyevent", "3", check=False)
    e.adb("uninstall", PKG, check=False)
    return obs


def run():
    os.makedirs(OUT, exist_ok=True)
    e.OUT = OUT
    proc = e.start_emulator()
    try:
        obs = drive()
    finally:
        e.restore_animation_scales()
        e.stop_emulator(proc)
    checks = evaluate(obs)
    fails = [k for k, ok in checks.items() if not ok]
    for k in fails:
        print("FAIL", k, "=", obs.get(k, "missing"), file=sys.stderr)
    print(result_line(obs, fails))
    return 0 if not fails else 1


def selftest():
    good = {k: v for k, v in EXPECTED + CONTROLS}
    if [k for k, ok in evaluate(good).items() if not ok]:
        print("the all-good control must pass", file=sys.stderr)
        return 1
    flips = [("canary_in_report", 1), ("trace_in_report", 0), ("health_after", "nocrash"), ("chooser", 0), ("caps_ok", 0),
             ("memory_canary_in_report", 1), ("memory_canary_in_diag", 1)]
    caught = 0
    for key, bad_value in flips:
        bad = copy.deepcopy(good)
        bad[key] = bad_value
        caught += 1 if not all(evaluate(bad).values()) else 0
    missing = copy.deepcopy(good)
    del missing["relaunch_ok"]
    if all(evaluate(missing).values()):
        print("a missing observation must fail", file=sys.stderr)
        return 1
    if caught != len(flips):
        print("DIAG_SELFTEST_FAILED caught=%d of %d" % (caught, len(flips)))
        return 1
    print("DIAG_SELFTEST_OK caught=%d of %d" % (caught, len(flips)))
    return 0


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
