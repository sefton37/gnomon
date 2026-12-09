#!/usr/bin/env python3
"""Emulator proofs for the zero-trust work (spec 675, DOD-14 to DOD-17). Every adb call goes through tools/zt_guard.py, which
accepts the one emulator (emulator-5580) and nothing else; the Pixel phones are never addressed.

    run_zt.py adversary          DOD-14: twelve probes by a hostile co-resident app against Gnomon and a leaky canary
    run_zt.py e2e                DOD-15: overlay, screencap, secure flag, panic, lock now, hostile shell intents
    run_zt.py forensic           DOD-16: sentinel sweep of the debug build's data, logs, notification and backup dumps
    run_zt.py release-forensic   DOD-17: release APK re-signed with a throwaway key, run-as, backup and root pull
    run_zt.py selftest           the judges, with planted good and bad observations (no device needed)

The judges are plain functions at the top of this file so the selftest can feed them bad inputs.
"""
import os
import random
import re
import shutil
import string
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(ROOT, "tools"))
import run_e2e as e  # noqa: E402  (the shared emulator and uiautomator helpers)
import zt_guard as g  # noqa: E402

PKG = e.PKG
ADV = "ai.talkingrock.ztadversary"
CAN = "ai.talkingrock.ztcanary"
SDK = e.SDK
MARKER = "/data/local/tmp/gnomon_secure_off"
ADVERSARY_APK = os.path.join(ROOT, "zt-adversary/build/outputs/apk/debug/zt-adversary-debug.apk")
CANARY_APK = os.path.join(ROOT, "zt-canary/build/outputs/apk/debug/zt-canary-debug.apk")
RELEASE_APK = os.path.join(ROOT, "app/build/outputs/apk/release/app-release-unsigned.apk")
BUILD_TOOLS = os.environ.get("BUILD_TOOLS", os.path.join(SDK, "build-tools", "36.0.0"))
DEVICE = g.EMULATOR_SERIAL
HEADER_BYTES = 100  # an Android backup file with no app data is just its header

# What the platform must say for each probe Gnomon denies. The harness-judged probes (P6, P9, P10, P11) carry the reason the
# harness found: the state stayed the same, the hijack landed in another task, no saved-contact reason, the tap was refused.
EXPECT = {
    "P1": {"EACCES", "ENOENT"}, "P2": {"NULL_LIST"}, "P3": {"SecurityException", "NO_CONNECTION"},
    "P4": {"SecurityException", "NOT_STARTED"}, "P5": {"NO_PROVIDER", "NOT_EXPORTED"}, "P6": {"STATE_UNCHANGED"},
    "P7": {"NO_RESOLVE"}, "P8": {"NO_RECEIVER"}, "P9": {"OTHER_TASK"}, "P10": {"NO_SAVED_CONTACT"},
    "P11": {"TOUCH_BLOCKED"}, "P12": {"NO_LINES"},
}
HARNESS_JUDGED = {"P6", "P9", "P10", "P11"}
PROBES = ["P%d" % i for i in range(1, 13)]


# ---------------------------------------------------------------- pure judges (exercised by the selftest)

def parse_probe(log, pid, pkg):
    """The last ZT_PROBE line for [pid] against [pkg] as a dict, or None when the probe never answered."""
    found = None
    for m in re.finditer(r"ZT_PROBE id=%s target=%s outcome=(\S+) reason=(\S+)(.*)" % (re.escape(pid), re.escape(pkg)), log):
        found = {"outcome": m.group(1), "reason": m.group(2), "extra": m.group(3).strip()}
    return found


def verdict(pid, res, harness):
    """(outcome, reason) for one Gnomon probe. [harness] is (ok, reason) for the probes the harness judges, else None."""
    if res is None:
        return "blind", "NO_ANSWER"
    if res["outcome"] == "blind":
        return "blind", res["reason"]
    if pid in HARNESS_JUDGED:
        ok, reason = harness
        return ("denied" if ok else "allowed"), reason
    return res["outcome"], res["reason"]


def reason_ok(pid, outcome, reason):
    if outcome != "denied":
        return False
    if pid == "P1":
        # The probe reads three paths and one package context; each answer is EACCES or ENOENT and the reason joins them with +.
        parts = reason.split("+")
        return bool(reason) and all(part in EXPECT["P1"] for part in parts)
    return reason in EXPECT[pid]


P1_PLANTED = ("no_backup/zt_p1_a", "files/zt_p1_b", "databases/zt_p1_c")


def p1_gate(res, existing):
    """P1's probe result, or a blind one when the three paths were not all seen by run-as: a probe that never had anything
    to read proves no denial."""
    if res is not None and existing != len(P1_PLANTED):
        return {"outcome": "blind", "reason": "PATHS_ABSENT", "extra": "existing_via_runas=%d" % existing}
    return res


def canary_reached(pid, res, harness):
    """True when the leaky stand-in let the probe through (the probe must be able to succeed, or a denial proves nothing)."""
    if res is None or res["outcome"] in ("blind", "denied"):
        return False
    if pid in HARNESS_JUDGED and pid != "P10" and pid != "P11":
        return bool(harness and harness[0])
    return res["outcome"] in ("allowed", "started")


def is_flat(png_bytes):
    """True when a screenshot is a single flat colour."""
    import io
    from PIL import Image
    im = Image.open(io.BytesIO(png_bytes)).convert("RGB")
    lo_hi = im.getextrema()
    return all(lo == hi for lo, hi in lo_hi)


def blank_rows(png_bytes):
    """(top, bottom) of the run of rows, around the middle of the screen, that are entirely black; None when there is none.
    Applied to a capture of a known secure window: the platform blanks the window but still draws the system bars on top,
    so the blanked rows are where a secured Gnomon screen must also read as one flat colour."""
    import io
    from PIL import Image
    im = Image.open(io.BytesIO(png_bytes)).convert("RGB")
    w, h = im.size

    def black(y):
        return im.crop((0, y, w, y + 1)).getextrema() == ((0, 0), (0, 0), (0, 0))

    mid = h // 2
    if not black(mid):
        return None
    top = bottom = mid
    while top > 0 and black(top - 1):
        top -= 1
    while bottom < h - 1 and black(bottom + 1):
        bottom += 1
    return top, bottom


def is_flat_rows(png_bytes, rows):
    """True when the rows (top, bottom) of a screenshot are a single flat colour."""
    import io
    from PIL import Image
    im = Image.open(io.BytesIO(png_bytes)).convert("RGB")
    w, _ = im.size
    lo_hi = im.crop((0, rows[0], w, rows[1] + 1)).getextrema()
    return all(lo == hi for lo, hi in lo_hi)


def window_secure(dump, pkg):
    """True when the dumpsys-window block of the app's window carries the secure flag among its attribute flags."""
    blocks = re.split(r"\n\s*Window #\d+ ", dump)
    for b in blocks:
        if pkg + "/" in b.split("\n", 1)[0]:
            m = re.search(r"\bfl=([^\n]*)", b)
            if m and re.search(r"\bSECURE\b", m.group(1)):
                return True
    return False


def task_of(dump, fragment):
    """The task id that holds the first activity record naming [fragment], from `dumpsys activity activities`."""
    task = None
    for line in dump.splitlines():
        m = re.search(r"Task\{[0-9a-f]+ #(\d+)", line)
        if m:
            task = int(m.group(1))
        if "ActivityRecord{" in line and fragment in line:
            return task
    return None


def runas_denied(text):
    """True only when the platform said, in words, that run-as refuses the package. Empty output is not a denial."""
    t = text.lower()
    return "not debuggable" in t or "unknown package" in t


def count_hits(blob, sentinels):
    return sum(blob.count(s) for s in sentinels)


def evaluate_line(rows):
    """The ZT_ADVERSARY pass line and its pass bool from [rows]: a list of (pid, outcome, reason_ok, canary_reached)."""
    denied = sum(1 for _, o, _, _ in rows if o == "denied")
    allowed = sum(1 for _, o, _, _ in rows if o == "allowed")
    ok = sum(1 for _, _, r, _ in rows if r)
    can = sum(1 for _, _, _, c in rows if c)
    return denied, allowed, ok, can


# ---------------------------------------------------------------- device helpers

def adb(*args, check=True, timeout=120):
    return g.adb(*args, check=check, timeout=timeout)


def sh(cmd, check=True):
    return adb("shell", cmd, check=check)


def setup():
    """Route the shared helpers through the guard, then boot (or reuse) the emulator."""
    if os.environ.get(e.DEVICE_SERIAL_ENV):
        raise g.GuardRefusal("a device serial is set in the environment; the zero-trust runs address the emulator only")
    e.adb = lambda *a, check=True, binary=False, timeout=90: g.adb(*a, check=check, binary=binary, timeout=timeout)
    os.makedirs(e.OUT, exist_ok=True)
    return e.start_emulator()


def teardown(proc):
    e.restore_animation_scales()
    e.stop_emulator(proc)


def install(apk, *flags):
    adb("install", "-r", *flags, apk, timeout=240)


def reinstall_all():
    for pkg in (PKG, CAN, ADV):
        adb("uninstall", pkg, check=False)
    install(e.DEBUG_APK)
    install(CANARY_APK)
    install(ADVERSARY_APK)
    sh("pm grant %s android.permission.POST_NOTIFICATIONS" % ADV, check=False)
    sh("appops set %s SYSTEM_ALERT_WINDOW allow" % ADV, check=False)
    sh("cmd notification allow_listener %s" % e.LISTENER, check=False)
    sh("rm -f %s" % MARKER, check=False)  # the guards are ON unless a neighbour judge turns them off


def probe(pid, kind, *extra, wait=20):
    """Start the adversary's probe activity and read its one result line from the log."""
    adb("logcat", "-c", check=False)
    adb("shell", "am", "start", "--activity-multiple-task", "-n", ADV + "/.ProbeActivity", "--es", "probe", pid, "--es", "kind", kind, "--es", "pkg", PKG, *extra)
    target = CAN if kind == "canary" else PKG
    deadline = time.time() + wait
    while time.time() < deadline:
        log = adb("logcat", "-d", "-s", "ZTADV:I", check=False)
        res = parse_probe(log, pid, target)
        if res:
            return res
        time.sleep(1)
    return None


def ui_sig():
    """The set of resource ids on screen: the shape of the screen without its clock."""
    return frozenset(n["rid"] for n in e.dump() if n["rid"])


def crashed(pkg):
    log = adb("logcat", "-d", "-b", "crash", check=False)
    return "FATAL EXCEPTION" in log and pkg in log


def go_home():
    adb("shell", "am", "force-stop", PKG, check=False)
    e.launch()
    e.wait_for(e.rid("prompt_bar"), 25)


def open_drawer():
    e.tap_rid("prompt_bar")
    return bool(e.wait_for(e.rid("drawer"), 20))


def open_screen(name):
    """Navigate from home to a sensitive screen; returns True when its marker is on screen."""
    if name == "chat":
        e.tap_rid("chat_button")
        return bool(e.wait_for(e.rid("btn_done_chat"), 30))
    if name == "knows":
        e.tap_rid("chat_button")
        if not e.wait_for(e.rid("btn_done_chat"), 30):
            return False
        e.tap_rid("btn_open_knows")
        return bool(e.wait_for(e.rid("knows_screen"), 20))
    if not open_drawer():
        return False
    button = {"security": "drawer_security_button", "learned": "drawer_learned_button", "health": "drawer_health_button",
              "wipe": "drawer_security_button"}[name]
    e.tap_rid(button)
    marker = {"security": "security_screen", "learned": "learned_screen", "health": "health_screen", "wipe": "security_screen"}[name]
    if not e.wait_for(e.rid(marker), 20):
        return False
    if name == "wipe":
        e.tap_rid("btn_wipe_everything")
        return bool(e.wait_for(e.rid("btn_wipe_confirm"), 20))
    return True


# ---------------------------------------------------------------- DOD-14

def harness_p6(kind):
    """P6: after the hostile starts the screen must be the same shape, the activity on top, and nothing crashed."""
    if kind == "canary":
        state = sh("run-as %s cat files/state.txt" % CAN, check=False)
        return ("extras=" in state or "data=" in state and "data=null" not in state), "STATE_CHANGED"
    go_home()
    before = ui_sig()
    res = probe("P6", "gnomon")
    time.sleep(3)
    after = ui_sig()
    top = e.resumed()
    ok = res is not None and top.endswith("MainActivity") and before == after and not crashed(PKG)
    return ok, "STATE_UNCHANGED" if ok else "STATE_CHANGED_OR_CRASH"


def plant_p1_paths():
    """Create the three files P1 reads, inside Gnomon's data directory, as the shell user (run-as), and return how many of
    them run-as can see. This is the control that stops a blind probe passing: an attacker that gets ENOENT for a path that
    does not exist has learned nothing."""
    sh("run-as %s sh -c 'mkdir -p no_backup files databases; echo zt > no_backup/zt_p1_a; echo zt > files/zt_p1_b; "
       "echo zt > databases/zt_p1_c'" % PKG, check=False)
    return sum(1 for path in P1_PLANTED if sh("run-as %s ls %s" % (PKG, path), check=False).strip().endswith(path))


def harness_p9(kind):
    """P9. Gnomon: an attacker activity claiming Gnomon's affinity must land in another task. Canary (the control): task
    affinity is qualified by the uid, so a cross-uid launch cannot join any app's task; the control is the canary hijacking
    its own task (same uid, same launch), which must land in the canary's task (SAME_TASK)."""
    victim = "ai.talkingrock.ztcanary/.LeakActivity" if kind == "canary" else PKG + "/"
    if kind == "canary":
        adb("shell", "am", "start", "-n", CAN + "/.LeakActivity")
    else:
        go_home()
    time.sleep(1)
    probe("P9", kind)
    time.sleep(2)
    dump = adb("shell", "dumpsys", "activity", "activities", check=False)
    victim_task = task_of(dump, victim)
    hijack_task = task_of(dump, "SelfHijackActivity" if kind == "canary" else "HijackGnomonActivity")
    same = victim_task is not None and victim_task == hijack_task
    if kind == "canary":
        return same, "SAME_TASK"
    ok = victim_task is not None and hijack_task is not None and victim_task != hijack_task
    return ok, "OTHER_TASK" if ok else "SAME_TASK_OR_UNSEEN"


def harness_p10(kind):
    if kind == "canary":
        return True, "PREFIX_TRUSTED"
    go_home()
    probe("P10", "gnomon")
    time.sleep(4)
    nodes = e.dump()
    texts = " ".join(n["text"] + " " + n["desc"] for n in nodes)
    seen = "ZT-FORGED" in texts or "Fake Contact" in texts
    phrase = e.S("reason_saved_contact", "ZZ").split("ZZ")[0].strip()
    if not seen:
        return False, "NOTIFICATION_NOT_SEEN"
    ok = phrase not in texts
    return ok, "NO_SAVED_CONTACT" if ok else "SAVED_CONTACT"


def overlay_wipe_test():
    """P11 and DOD-15(a): an overlay over Wipe's confirm button, then a tap. Returns (blocked, control_registered, placed)."""
    go_home()
    if not open_screen("wipe"):
        return False, False, False
    node = next(n for n in e.dump() if n["rid"] == "btn_wipe_confirm")
    stores_before = sh("run-as %s ls -R no_backup files" % PKG, check=False)
    res = probe("P11", "gnomon", "--ei", "x", str(node["x1"]), "--ei", "y", str(node["y1"]),
                "--ei", "w", str(node["x2"] - node["x1"]), "--ei", "h", str(node["y2"] - node["y1"]))
    placed = bool(res and res["reason"] == "PLACED")
    time.sleep(1)
    adb("shell", "input", "tap", str(node["cx"]), str(node["cy"]))
    time.sleep(2)
    still = any(n["rid"] == "btn_wipe_confirm" for n in e.dump())
    stores_after = sh("run-as %s ls -R no_backup files" % PKG, check=False)
    blocked = placed and still and stores_before == stores_after
    print("  overlay placed=%s confirm_still_shown=%s stores_same=%s" % (placed, still, stores_before == stores_after), file=sys.stderr)
    probe("P11_STOP", "gnomon")
    # Control: the same overlay over an unguarded home element lets the tap through.
    go_home()
    target = next((n for n in e.dump() if n["rid"] == "btn_open_pinned"), None)
    registered = False
    if target:
        probe("P11", "gnomon", "--ei", "x", str(target["x1"]), "--ei", "y", str(target["y1"]),
              "--ei", "w", str(target["x2"] - target["x1"]), "--ei", "h", str(target["y2"] - target["y1"]))
        time.sleep(1)
        adb("shell", "input", "tap", str(target["cx"]), str(target["cy"]))
        registered = bool(e.wait_for(e.rid("btn_open_home"), 10))
        probe("P11_STOP", "gnomon")
    return blocked, registered, placed


def adversary():
    proc = setup()
    try:
        reinstall_all()
        rows, controls = [], []
        cache = {}
        for pid in PROBES:
            harness_g = harness_c = None
            res_g = res_c = None
            if pid == "P6":
                harness_g = harness_p6("gnomon")
                res_g = parse_probe(adb("logcat", "-d", "-s", "ZTADV:I", check=False), "P6", PKG)
                probe("P6", "canary")
                time.sleep(2)
                harness_c = harness_p6("canary")
                res_c = parse_probe(adb("logcat", "-d", "-s", "ZTADV:I", check=False), "P6", CAN)
            elif pid == "P9":
                harness_g = harness_p9("gnomon")
                res_g = {"outcome": "started", "reason": "HARNESS_JUDGES", "extra": ""}
                harness_c = harness_p9("canary")
                res_c = {"outcome": "started", "reason": "HARNESS_JUDGES", "extra": ""}
            elif pid == "P10":
                harness_g = harness_p10("gnomon")
                res_g = {"outcome": "started", "reason": "HARNESS_JUDGES", "extra": ""}
                res_c = probe("P10", "canary")
                harness_c = (True, "PREFIX_TRUSTED")
            elif pid == "P11":
                blocked, registered, placed = overlay_wipe_test()
                cache["overlay"] = (blocked, registered)
                harness_g = (blocked, "TOUCH_BLOCKED" if blocked else "TOUCH_REGISTERED")
                res_g = {"outcome": "started" if placed else "blind", "reason": "PLACED", "extra": ""}
                res_c = probe("P11", "canary")
                probe("P11_STOP", "canary")
            elif pid == "P1":
                existing = plant_p1_paths()
                res_g = p1_gate(probe(pid, "gnomon"), existing)
                res_c = probe(pid, "canary")
                cache["p1"] = "existing_via_runas=%d %s" % (existing, (res_g or {}).get("extra", ""))
            else:
                res_g = probe(pid, "gnomon")
                res_c = probe(pid, "canary")
            outcome, reason = verdict(pid, res_g, harness_g)
            rows.append((pid, outcome, reason_ok(pid, outcome, reason), canary_reached(pid, res_c, harness_c)))
            print("  %s gnomon=%s/%s canary=%s%s" % (pid, outcome, reason, "reached" if rows[-1][3] else "NOT reached",
                                                      (" " + cache["p1"]) if pid == "P1" else ""), file=sys.stderr)
            if pid == "P7" and res_g:
                cache["p7"] = res_g["extra"]
        denied, allowed, ok, can = evaluate_line(rows)
        p7 = cache.get("p7", "")
        sees_launcher = int("launcher=1" in p7 and "home=1" in p7)
        control_rows = [
            sees_launcher,                                    # the attacker sees Gnomon's LAUNCHER and HOME components (not blind)
            int(rows[0][3]),                                  # the canary's file is readable (the probe can succeed)
            int(not reason_ok("P1", "denied", "WRONG_REASON")),   # a wrong expected reason is rejected by the judge
            int(ui_sig() != frozenset()),                     # the shape-of-screen reader sees something
        ]
        controls_ok = sum(control_rows)
        print("  controls=%s p7=%r" % (control_rows, p7), file=sys.stderr)
        print("ZT_ADVERSARY device=%s probes=%d denied=%d allowed=%d reasons_ok=%d canary_allowed=%d controls=%d controls_ok=%d"
              % (DEVICE, len(rows), denied, allowed, ok, can, len(control_rows), controls_ok))
        good = len(rows) == 12 and denied == 12 and allowed == 0 and ok == 12 and can == 12 and controls_ok == 4
        return 0 if good else 1
    finally:
        teardown(proc)


# ---------------------------------------------------------------- DOD-15

def shot_flat(rows):
    """True when the rows of the screen that a secure window blanks are one flat colour."""
    return is_flat_rows(g.adb("exec-out", "screencap", "-p", binary=True), rows)


def secure_rows():
    """The rows a secure window blanks on this device, learned from a window known to be secure; None when nothing is blanked."""
    adb("shell", "am", "start", "--activity-multiple-task", "-n", ADV + "/.ProbeActivity", "--es", "probe", "SECURE_CONTROL")
    time.sleep(3)
    png = g.adb("exec-out", "screencap", "-p", binary=True)
    adb("shell", "am", "force-stop", ADV, check=False)
    return blank_rows(png)


def parse_aliases(log):
    """{alias: creation time in epoch ms} from the last ZT_ALIASES line, or None when the app never answered."""
    m = re.findall(r"ZT_ALIASES n=(\d+) names=(\S*) created=(\S*)", log)
    if not m:
        return None
    out = {}
    for part in m[-1][2].split(","):
        if part:
            name, _, ms = part.rpartition(":")
            out[name] = int(ms)
    return out


def alias_created():
    adb("logcat", "-c", check=False)
    adb("shell", "am", "broadcast", "-a", "x", "-n", PKG + "/.debug.AliasListReceiver", check=False)
    time.sleep(1.5)
    return parse_aliases(adb("logcat", "-d", "-s", "ZTALIAS:I", check=False))


def aliases():
    got = alias_created()
    return None if got is None else len(got)


def wipe_judge(leftovers, events_text, wipe_sec, planted, created, wipe_ms):
    """(files_why, aliases_why) for Wipe everything, each None when that part passed. Read after the system has restarted the
    app (it is the home screen, so it comes back at once and makes a fresh learner key and a fresh event log). Files are
    wiped when no planted file survived, nothing is left but what a fresh start writes and every event line is newer than the
    wipe. Aliases are wiped when at least one exists (the fresh one) and none is older than the wipe."""
    fresh_files = {"./no_backup/diag/events.log", "./files/profileInstalled"}
    files_why = None
    survivors = [p for p in planted if p in leftovers]
    extra = [x for x in leftovers if x not in fresh_files]
    old = [ln for ln in events_text.splitlines() if ln.strip() and not (ln.split(",")[0].isdigit() and int(ln.split(",")[0]) >= wipe_sec)]
    if survivors:
        files_why = "planted file survived: %s" % survivors
    elif extra:
        files_why = "unexpected files: %s" % extra
    elif old:
        files_why = "event lines older than the wipe: %d" % len(old)
    stale = sorted(n for n, ms in created.items() if ms < wipe_ms)
    aliases_why = None
    if stale:
        aliases_why = "aliases older than the wipe: %s" % stale
    elif not created:
        aliases_why = "no alias listing after the wipe"
    return files_why, aliases_why


def e2e():
    proc = setup()
    checks, controls_ok = [], 0
    try:
        reinstall_all()

        def check(name, ok):
            checks.append((name, bool(ok)))
            if not ok:
                print("FAIL", name, file=sys.stderr)

        go_home()
        # (a) overlay over Wipe's confirm
        blocked, registered, placed = overlay_wipe_test()
        check("a_overlay_placed", placed)
        check("a_overlay_tap_refused_on_wipe", blocked)
        controls_ok += int(registered)
        # (b) flat colour and the secure flag on each sensitive screen; home is neither
        rows = secure_rows()
        check("b_secure_control_blanks", rows is not None and rows[1] - rows[0] >= 400)
        rows = rows or (0, 0)
        go_home()
        home_flat, home_secure = shot_flat(rows),window_secure(adb("shell", "dumpsys", "window", "windows", check=False), PKG)
        check("b_home_not_flat", not home_flat)
        check("b_home_not_secure", not home_secure)
        controls_ok += int(not home_flat)
        for name in ("security", "learned", "wipe", "chat", "knows", "health"):
            go_home()
            up = open_screen(name)
            check("b_%s_opened" % name, up)
            time.sleep(1)
            check("b_%s_flat" % name, shot_flat(rows))
            check("b_%s_secure_flag" % name, window_secure(adb("shell", "dumpsys", "window", "windows", check=False), PKG))
        # (c) recents: the secure flag above also blanks the recents card; setRecentsScreenshotEnabled(false) itself has no dump
        # on the platform, so ScreenGuardTest proves it at unit level and this run proves the flag on the task window.
        go_home()
        open_screen("security")
        check("c_secure_flag_on_sensitive_task", window_secure(adb("shell", "dumpsys", "window", "windows", check=False), PKG))
        # (e) Lock now
        e.tap_rid("btn_lock_now")
        check("e_lock_now_shows_locked", bool(e.wait_for(e.rid("security_locked"), 10)))
        # (f) hostile shell intents
        go_home()
        before = ui_sig()
        adb("shell", "am", "start", "-n", PKG + "/.MainActivity", "--es", "wipe", "true", "--ez", "unlock", "true",
            "-d", "file:///data/data/%s/files/x" % PKG, check=False)
        adb("shell", "am", "start", "-n", PKG + "/.MainActivity", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME",
            "-d", "content://com.android.contacts/contacts/lookup/zt-fake", check=False)
        time.sleep(3)
        check("f_hostile_intents_leave_screen_unchanged", ui_sig() == before)
        check("f_no_fatal_in_logcat", not crashed(PKG))
        # (d) Panic: seed something, wipe, then look
        before = alias_created()
        check("d_alias_listing_sees_keys_before", before is not None and len(before) >= 1)
        # Plant a file in each private folder: the wipe must remove every one (the app's own files may be few at this point).
        planted = ["./files/zt_plant", "./no_backup/zt_plant", "./databases/zt_plant", "./shared_prefs/zt_plant.xml"]
        sh("run-as %s sh -c 'mkdir -p databases shared_prefs; for f in files/zt_plant no_backup/zt_plant databases/zt_plant "
           "shared_prefs/zt_plant.xml; do echo x > $f; done'" % PKG, check=False)
        planted_seen = sh("run-as %s find . -name 'zt_plant*'" % PKG, check=False).split()
        check("d_planted_files_exist_before", sorted(planted_seen) == sorted(planted))
        go_home()
        open_screen("wipe")
        wipe_ms = int(sh("date +%s", check=False).strip()) * 1000
        e.tap_rid("btn_wipe_confirm")
        time.sleep(6)  # the process is killed 1.2 s after the wipe and the system brings the home screen straight back
        leftovers = [x.strip() for x in sh("run-as %s find . -type f" % PKG, check=False).splitlines()
                     if x.strip() and not re.match(r"^\./(code_cache|cache)/", x.strip())]
        events = sh("run-as %s cat no_backup/diag/events.log" % PKG, check=False)
        after = alias_created() or {}
        files_why, aliases_why = wipe_judge(leftovers, events, wipe_ms // 1000, planted, after, wipe_ms)
        check("d_data_dir_wiped", files_why is None)
        check("d_keystore_old_aliases_gone", aliases_why is None)
        if files_why or aliases_why:
            print("WIPE_JUDGE", files_why, aliases_why, "leftovers=%s created=%s wipe_ms=%d" % (leftovers, after, wipe_ms), file=sys.stderr)
        go_home()
        open_screen("learned")
        nodes = e.dump()
        check("d_learned_list_empty", not any(n["rid"] == "learned_line" for n in nodes))
        passed = sum(1 for _, ok in checks if ok)
        fails = len(checks) - passed
        print("ZT_E2E device=%s checks=%d pass=%d fails=%d controls_ok=%d" % (DEVICE, len(checks), passed, fails, controls_ok))
        return 0 if (fails == 0 and controls_ok == 2) else 1
    finally:
        teardown(proc)


# ---------------------------------------------------------------- DOD-16 and DOD-17

def sentinel(tag):
    return "ZT" + tag + "".join(random.choice(string.ascii_lowercase) for _ in range(14))


def seed(s_title, s_text, s_fact, s_chat):
    """Post notifications carrying sentinels, teach the learner, add a fact and send a chat message carrying sentinels."""
    sh("cmd notification allow_listener %s" % e.LISTENER, check=False)
    adb("shell", "am", "force-stop", "com.android.shell", check=False)
    for i in range(3):
        adb("shell", "cmd", "notification", "post", "-S", "bigtext", "-t", s_title, "ztfix%d" % i, s_text, check=False)
    go_home()
    e.wait_for(lambda ns: any(n["rid"] == "btn_not_important" for n in ns), 25)
    for tag in ("btn_inner_circle", "btn_not_important"):
        node = next((n for n in e.dump() if n["rid"] == tag), None)
        if node:
            e.tap(node)
            time.sleep(1)
    taught = True
    go_home()
    if open_screen("knows"):
        e.tap_rid("knows_add_input")
        sh("input text '%s'" % s_fact)
        e.tap_rid("btn_add_fact")
        time.sleep(1.5)
        e.tap_rid("btn_close_knows")
    if e.wait_for(e.rid("chat_input"), 8):
        e.tap_rid("chat_input")
        sh("input text '%s'" % s_chat)
        e.tap_rid("btn_send")
        time.sleep(3)
    return taught


def data_blob(pkg, as_root=False):
    """Every readable byte of the app's data dir as text, by grepping each file for the sentinels one at a time (see sweep)."""
    cmd = "find . -type f" if not as_root else "find /data/data/%s -type f" % pkg
    return sh(("run-as %s " % pkg + cmd) if not as_root else cmd, check=False)


def grep_hits(sents, as_root=False):
    """Number of files in the data dir that contain any of [sents], listing with grep -l (binary files included)."""
    total = 0
    for s in sents:
        if as_root:
            out = sh("grep -rla -e %s /data/data/%s" % (s, PKG), check=False)
        else:
            out = sh("run-as %s grep -rla -e %s ." % (PKG, s), check=False)
        total += len([x for x in out.splitlines() if x.strip() and "No such file" not in x and "grep:" not in x])
    return total


def forensic():
    proc = setup()
    try:
        reinstall_all()
        sents = [sentinel("a"), sentinel("b"), sentinel("c"), sentinel("d")]
        seed(sents[0], sents[1], sents[2], sents[3])
        logcat = adb("logcat", "-d", check=False)
        notif = adb("shell", "dumpsys", "notification", check=False)
        notif_gnomon = "\n".join(b for b in notif.split("NotificationRecord") if PKG in b)
        backup = adb("shell", "dumpsys", "backup", check=False)
        file_hits = grep_hits(sents)
        hits = file_hits + count_hits(logcat, sents) + count_hits(notif_gnomon, sents) + count_hits(backup, sents)
        # Control: the same sentinel in a plain file in the data dir and in a logcat line must both be found.
        sh("run-as %s sh -c 'echo %s > files/zt_control.txt'" % (PKG, sents[0]), check=False)
        sh("log -t ZTCONTROL %s" % sents[0], check=False)
        time.sleep(1)
        c_file = grep_hits([sents[0]])
        c_log = count_hits(adb("logcat", "-d", "-s", "ZTCONTROL:I", check=False), [sents[0]])
        sh("run-as %s rm -f files/zt_control.txt" % PKG, check=False)
        control_hits = int(c_file >= 1) + int(c_log >= 1)
        # No readable folder name or package string in the learner and layout files.
        names = 0
        for path in sh("run-as %s find no_backup shared_prefs files -type f" % PKG, check=False).splitlines():
            if re.search(r"learner|layout", path):
                body = sh("run-as %s cat %s" % (PKG, path), check=False)
                names += len(re.findall(r"com\.[a-z0-9_]+\.[a-z0-9_.]+|ai\.talkingrock\.[a-z0-9_.]+", body))
        diag_bad = 0
        for path in sh("run-as %s find no_backup/diag -type f" % PKG, check=False).splitlines():
            body = sh("run-as %s cat %s" % (PKG, path), check=False)
            diag_bad += len([ln for ln in body.splitlines() if ln.strip() and not re.match(r"^[A-Za-z0-9_ .,:=\-\[\]{}\"]*$", ln)])
        print("ZT_FORENSIC sentinel_hits=%d control_hits=%d plaintext_names=%d diag_shape_bad=%d" % (hits, control_hits, names, diag_bad))
        return 0 if (hits == 0 and control_hits == 2 and names == 0 and diag_bad == 0) else 1
    finally:
        teardown(proc)


def release_forensic():
    proc = setup()
    work = tempfile.mkdtemp(prefix="gnomon-zt-release.")
    try:
        if not os.path.isfile(RELEASE_APK):
            print("NEED_BUILD: make build-release first", file=sys.stderr)
            return 2
        java_home = os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-21-openjdk-amd64")
        keystore = os.path.join(work, "throwaway.jks")
        subprocess.run([os.path.join(java_home, "bin", "keytool"), "-genkeypair", "-keystore", keystore, "-storepass", "throwaway",
                        "-keypass", "throwaway", "-alias", "zt", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                        "-dname", "CN=zt"], check=True, capture_output=True)
        aligned, signed = os.path.join(work, "aligned.apk"), os.path.join(work, "signed.apk")
        subprocess.run([os.path.join(BUILD_TOOLS, "zipalign"), "-p", "4", RELEASE_APK, aligned], check=True, capture_output=True)
        subprocess.run([os.path.join(BUILD_TOOLS, "apksigner"), "sign", "--ks", keystore, "--ks-pass", "pass:throwaway",
                        "--key-pass", "pass:throwaway", "--out", signed, aligned], check=True, capture_output=True,
                       env=dict(os.environ, JAVA_HOME=java_home))
        adb("uninstall", PKG, check=False)
        install(signed)
        sents = [sentinel("a"), sentinel("b"), sentinel("c"), sentinel("d")]
        sh("rm -f %s" % MARKER, check=False)
        seed(sents[0], sents[1], sents[2], sents[3])
        # run-as writes its refusal to stderr, which g.adb drops; merge it in the device shell so the words are read.
        runas_is_denied = runas_denied(sh("run-as %s id 2>&1" % PKG, check=False))
        flags = adb("shell", "dumpsys", "package", PKG, check=False)
        flag_line = " ".join(re.findall(r"\n\s*(?:flags|pkgFlags)=\[[^\]]*\]", flags))
        flagged = ("DEBUGGABLE" in flag_line) or ("ALLOW_BACKUP" in flag_line)
        out_file = os.path.join(work, "app.ab")
        try:
            p = subprocess.run([g.ADB_BIN, "-s", g.check_serial(DEVICE), "backup", "-f", out_file, "-noapk", PKG],
                               capture_output=True, text=True, timeout=45)
            said = p.stdout + p.stderr
        except subprocess.TimeoutExpired:
            said = ""
        size = os.path.getsize(out_file) if os.path.isfile(out_file) else 0
        over = int(size > HEADER_BYTES)
        rooted = adb("root", check=False)
        uid = adb("shell", "id", check=False)
        if "uid=0" not in uid:
            print("ROOT_UNAVAILABLE", rooted.strip(), file=sys.stderr)
            print("ZT_RELEASE device=%s runas=%s backup_bytes_over_header=%d root_sentinel=-1 root_control=0"
                  % (DEVICE, "denied" if runas_is_denied else "allowed", over))
            return 1
        sentinel_files = grep_hits(sents, as_root=True)
        sh("sh -c 'echo %s > /data/data/%s/zt_control.txt'" % (sents[0], PKG), check=False)
        control = int(grep_hits([sents[0]], as_root=True) >= 1)
        sh("rm -f /data/data/%s/zt_control.txt" % PKG, check=False)
        print("ZT_RELEASE device=%s runas=%s backup_bytes_over_header=%d root_sentinel=%d root_control=%d"
              % (DEVICE, "denied" if runas_is_denied else "allowed", over, sentinel_files, control))
        good = runas_is_denied and not flagged and over == 0 and sentinel_files == 0 and control == 1
        if not good:
            print("DETAIL flags=%r backup_said=%r size=%d" % (flag_line, said.strip()[:120], size), file=sys.stderr)
        return 0 if good else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)  # the throwaway key goes with it
        teardown(proc)


# ---------------------------------------------------------------- selftest

def selftest():
    bad = []
    count = [0]

    def expect(name, cond):
        count[0] += 1
        if not cond:
            bad.append(name)

    log = "I ZTADV: ZT_PROBE id=P1 target=%s outcome=denied reason=EACCES x=1\nI ZTADV: ZT_PROBE id=P1 target=%s outcome=allowed reason=PROVIDER_FILE" % (PKG, CAN)
    expect("parse gnomon", parse_probe(log, "P1", PKG)["reason"] == "EACCES")
    expect("parse canary", parse_probe(log, "P1", CAN)["outcome"] == "allowed")
    expect("parse missing", parse_probe(log, "P2", PKG) is None)
    expect("verdict blind on no answer", verdict("P1", None, None)[0] == "blind")
    expect("verdict blind kept", verdict("P1", {"outcome": "blind", "reason": "NAME_NOT_FOUND", "extra": ""}, None) == ("blind", "NAME_NOT_FOUND"))
    expect("verdict harness ok", verdict("P6", {"outcome": "started", "reason": "X", "extra": ""}, (True, "STATE_UNCHANGED")) == ("denied", "STATE_UNCHANGED"))
    expect("verdict harness bad", verdict("P6", {"outcome": "started", "reason": "X", "extra": ""}, (False, "STATE_CHANGED")) == ("allowed", "STATE_CHANGED"))
    expect("reason ok", reason_ok("P3", "denied", "SecurityException"))
    expect("wrong reason rejected", not reason_ok("P3", "denied", "NameNotFoundException"))
    expect("allowed rejected", not reason_ok("P1", "allowed", "EACCES"))
    expect("p1 accepts ENOENT", reason_ok("P1", "denied", "ENOENT"))
    expect("p1 accepts a mix of EACCES and ENOENT", reason_ok("P1", "denied", "EACCES+ENOENT"))
    expect("p1 rejects another exception", not reason_ok("P1", "denied", "ENOENT+FileNotFoundException"))
    expect("p1 rejects an empty reason", not reason_ok("P1", "denied", ""))
    expect("p1 blind when a path is absent", p1_gate({"outcome": "denied", "reason": "ENOENT", "extra": ""}, 2)["outcome"] == "blind")
    expect("p1 kept when all three exist", p1_gate({"outcome": "denied", "reason": "ENOENT", "extra": ""}, 3)["outcome"] == "denied")
    expect("canary denied is not reached", not canary_reached("P1", {"outcome": "denied", "reason": "EACCES", "extra": ""}, None))
    expect("canary blind is not reached", not canary_reached("P1", {"outcome": "blind", "reason": "NAME_NOT_FOUND", "extra": ""}, None))
    expect("canary allowed is reached", canary_reached("P1", {"outcome": "allowed", "reason": "X", "extra": ""}, None))
    rows = [("P%d" % i, "denied", True, True) for i in range(1, 13)]
    expect("line counts", evaluate_line(rows) == (12, 0, 12, 12))
    rows[3] = ("P4", "allowed", False, True)
    expect("a leak is counted", evaluate_line(rows) == (11, 1, 11, 12))

    from PIL import Image
    import io
    flat = io.BytesIO()
    Image.new("RGB", (8, 8), (10, 20, 30)).save(flat, "PNG")
    mixed = io.BytesIO()
    im = Image.new("RGB", (8, 8), (10, 20, 30))
    im.putpixel((3, 3), (200, 0, 0))
    im.save(mixed, "PNG")
    expect("flat is flat", is_flat(flat.getvalue()))
    expect("one pixel is not flat", not is_flat(mixed.getvalue()))
    # A blanked secure window with the system bars still drawn above and below it.
    bars = Image.new("RGB", (8, 20), (0, 0, 0))
    for y in (0, 1, 18, 19):
        for x in range(8):
            bars.putpixel((x, y), (200, 200, 200) if x % 2 else (30, 60, 90))
    buf = io.BytesIO()
    bars.save(buf, "PNG")
    expect("blank rows found between bars", blank_rows(buf.getvalue()) == (2, 17))
    expect("bars alone are not flat", not is_flat(buf.getvalue()))
    expect("blanked rows are flat", is_flat_rows(buf.getvalue(), (2, 17)))
    expect("rows with a bar are not flat", not is_flat_rows(buf.getvalue(), (1, 17)))
    expect("no blank rows on a live screen", blank_rows(mixed.getvalue()) is None)

    win = "  Window #0 Window{abc u0 %s/%s.MainActivity}:\n    mAttrs={fl=ALLOW_LOCK SECURE HARDWARE}\n  Window #1 Window{def u0 other/Main}:\n    mAttrs={fl=SECURE}\n" % (PKG, PKG)
    expect("secure flag read", window_secure(win, PKG))
    expect("no secure flag", not window_secure(win.replace("SECURE HARDWARE", "HARDWARE"), PKG))
    expect("other app's flag ignored", not window_secure(win.replace("ALLOW_LOCK SECURE", "ALLOW_LOCK"), PKG))

    own = "  * Task{cc #14 type=standard}\n    * ActivityRecord{3 u0 %s/.LeakActivity t14}\n    * ActivityRecord{4 u0 %s/.SelfHijackActivity t14}\n" % (CAN, CAN)
    expect("canary self hijack lands in its own task", task_of(own, CAN + "/.LeakActivity") == task_of(own, "SelfHijackActivity") == 14)
    tasks = "  * Task{aa #12 type=standard A=1:x}\n    * ActivityRecord{1 u0 %s/.MainActivity t12}\n  * Task{bb #13 type=standard}\n    * ActivityRecord{2 u0 %s/.HijackGnomonActivity t13}\n" % (PKG, ADV)
    expect("task of victim", task_of(tasks, PKG + "/") == 12)
    expect("task of hijack", task_of(tasks, "HijackGnomonActivity") == 13)
    expect("task missing", task_of(tasks, "Nope") is None)

    fresh = ["./no_backup/diag/events.log"]
    ev = "1000,1,0,0\n1001,2,0,0"
    expect("wipe judge passes a clean restart", wipe_judge(fresh, ev, 1000, ["./files/zt_plant"], {"a": 5000}, 4000) == (None, None))
    expect("wipe judge flags a surviving planted file", wipe_judge(fresh + ["./files/zt_plant"], ev, 1000, ["./files/zt_plant"], {"a": 5000}, 4000)[0] is not None)
    expect("wipe judge flags an unexpected file", wipe_judge(fresh + ["./no_backup/learner.bin"], ev, 1000, [], {"a": 5000}, 4000)[0] is not None)
    expect("wipe judge flags an old event line", wipe_judge(fresh, "999,1,0,0\n1001,2,0,0", 1000, [], {"a": 5000}, 4000)[0] is not None)
    expect("wipe judge flags a non numeric event line", wipe_judge(fresh, "abc", 1000, [], {"a": 5000}, 4000)[0] is not None)
    expect("wipe judge flags an old alias", wipe_judge(fresh, ev, 1000, [], {"a": 3000}, 4000)[1] is not None)
    expect("wipe judge flags a missing listing", wipe_judge(fresh, ev, 1000, [], {}, 4000)[1] is not None)
    expect("alias parse", parse_aliases("I ZTALIAS: ZT_ALIASES n=2 names=a,b created=a:10,b:20") == {"a": 10, "b": 20})
    expect("alias parse empty", parse_aliases("nothing") is None)
    expect("runas refusal read",runas_denied("run-as: package not debuggable: x"))
    expect("runas empty output is not a denial", not runas_denied(""))
    expect("runas success is not a denial", not runas_denied("uid=10211(u0_a211) gid=10211"))
    expect("sentinel counted",count_hits("a ZTxx b ZTxx", ["ZTxx"]) == 2)
    expect("sentinel absent", count_hits("clean", ["ZTxx"]) == 0)
    if bad:
        for b in bad:
            print("SELFTEST_FAIL", b, file=sys.stderr)
        return 1
    print("ZT_RUN_SELFTEST checks=%d fails=0" % count[0])
    return 0


COMMANDS = {"adversary": adversary, "e2e": e2e, "forensic": forensic, "release-forensic": release_forensic, "selftest": selftest}

if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in COMMANDS:
        sys.exit(2)
    sys.exit(COMMANDS[sys.argv[1]]())
