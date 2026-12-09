"""Neighbour checks for the zero-trust work (spec 675, DOD-21).

    zt_neighbours.py run        run the neighbours one at a time (needs the emulator, and no emulator already running)
    zt_neighbours.py selftest   the refusal, timeout and exact-set logic with no device

The guards (secure window flag, obscured-touch filtering) must not blank or block the screens the earlier judges capture. The
set of neighbours is computed from the Makefile, never typed: test-count, i18n-check, lint-i18n and every emulator end to end
target (the targets named e2e or e2e-*, minus the selftests, the real-device targets and the guard selftest). The judges
that screencap secured screens run with the debug-only switch OFF: the marker file the debug build reads is put on the
emulator before they run and taken off after, on every path. Every adb call goes through tools/zt_guard.py (emulator-5580 only).

Rules of the row:
  * It refuses to start (exit 2, ZT_NEIGHBOURS_REFUSED running=<serial>) when an emulator is already up: it never shares one
    and never kills one it did not start.
  * Every target has its own timeout (900 s; test-count and lint-i18n 1200 s; e2e-chat 2400 s, one answer is ~5 min on the emulator). A timeout kills the target's process group,
    stops the emulator that target started, prints TIMEOUT <target> and counts as that target's failure.
  * Two targets fail at the base commit for reasons this work does not touch (issue #1256). Each is compared with its exact
    known set and nothing else: i18n-check with exactly three literal hits, e2e-i18n with exactly four pseudo_accented
    scenarios. Any other failure, a fourth literal, another file:line, a fifth scenario or a different count is a new failure.
    A baseline target that passes is fine.
"""
import os
import re
import signal
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "e2e"))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import zt_guard as g  # noqa: E402

FIXED = ["test-count", "i18n-check", "lint-i18n"]
EXCLUDE_PARTS = ("selftest", "device", "guard")

DEFAULT_TIMEOUT = 900
LONG_TIMEOUT = 1200
CHAT_TIMEOUT = 2400  # e2e-chat measured 33m09s end to end on the emulator (lane-608-fix3), Spec 675 amendment 2026-12-09c
TIMEOUTS = {"test-count": LONG_TIMEOUT, "lint-i18n": LONG_TIMEOUT, "e2e-chat": CHAT_TIMEOUT}

# Failures identical at BASE 8b0c4bb (issue #1256), named exactly. The two source files are off the footprint and unchanged.
KNOWN_I18N_LITERALS = {"EraScreen.kt:65", "PlaceScreen.kt:93", "PlaceScreen.kt:120"}
KNOWN_I18N_E2E = {
    "pseudo_accented:resource_text_is_bracketed", "pseudo_accented:line_is_expanded",
    "pseudo_accented:nothing_runs_off_screen", "pseudo_accented:panes_hold_their_text",
}


def timeout_for(target):
    return TIMEOUTS.get(target, DEFAULT_TIMEOUT)


def e2e_targets(makefile_text):
    """Emulator end to end targets in [makefile_text], in file order."""
    names = re.findall(r"^(e2e(?:-[A-Za-z0-9]+)*):", makefile_text, re.M)
    out = []
    for n in names:
        if any(part in n for part in EXCLUDE_PARTS) or n in out:
            continue
        out.append(n)
    return out


def makefile_has(makefile_text, target):
    return re.search(r"^%s:" % re.escape(target), makefile_text, re.M) is not None


# ---- the exact-set judges (pure) -----------------------------------------------------------------------------------

def i18n_check_is_baseline(out):
    """True when i18n-check's output is exactly the three known literal hits and nothing else."""
    lines = re.findall(r"^LITERAL (\S+:\d+) ", out, re.M)
    m = re.search(r"^I18N_LITERALS hits=(\d+) ", out, re.M)
    return bool(m) and int(m.group(1)) == len(KNOWN_I18N_LITERALS) and len(lines) == len(KNOWN_I18N_LITERALS) \
        and set(lines) == KNOWN_I18N_LITERALS


def e2e_i18n_is_baseline(out):
    """True when e2e-i18n failed on exactly the four known pseudo_accented scenarios and on nothing else."""
    fails = re.findall(r"^FAIL (\S+)\s*$", out, re.M)
    m = re.search(r"^I18N_E2E_RESULT scenarios=(\d+) pass=(\d+) fails=(\d+)", out, re.M)
    return bool(m) and int(m.group(3)) == len(KNOWN_I18N_E2E) and len(fails) == len(KNOWN_I18N_E2E) \
        and set(fails) == KNOWN_I18N_E2E


BASELINE_JUDGES = {"i18n-check": i18n_check_is_baseline, "e2e-i18n": e2e_i18n_is_baseline}


def judge(target, rc, out, timed_out):
    """pass, known (identical to BASE, exact set), timeout or fail."""
    if timed_out:
        return "timeout"
    if rc == 0:
        return "pass"
    if target in BASELINE_JUDGES and BASELINE_JUDGES[target](out):
        return "known"
    return "fail"


def summarize(statuses):
    """(pass line, ok) for {target: status}."""
    n = len(statuses)
    vals = list(statuses.values())
    passed, known = vals.count("pass"), vals.count("known")
    fails, timeouts = vals.count("fail"), vals.count("timeout")
    line = "ZT_NEIGHBOURS targets=%d passed=%d known_baseline=%d new_failures=%d timeouts=%d skipped=0" % (n, passed, known, fails, timeouts)
    ok = n > 0 and fails == 0 and timeouts == 0 and passed + known == n
    return line, ok


# ---- running targets -----------------------------------------------------------------------------------------------

def running_emulators(devices_text):
    """Serials of emulators in an `adb devices` listing, in any state (an offline one is still a running emulator)."""
    return [ln.split()[0] for ln in devices_text.splitlines() if ln.startswith("emulator-")]


def devices_listing():
    return subprocess.run([g.ADB_BIN, "devices"], capture_output=True, text=True, timeout=60).stdout


def run_command(cmd, timeout):
    """Run [cmd] in its own process group. Returns (rc, output, timed_out); on a timeout the whole group is killed."""
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, start_new_session=True)
    try:
        out, _ = p.communicate(timeout=timeout)
        return p.returncode, out, False
    except subprocess.TimeoutExpired:
        try:
            os.killpg(p.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        out, _ = p.communicate()
        return -signal.SIGKILL, out or "", True


def wait_until_gone(seconds):
    """True once no emulator is in the device list (a stopped emulator lingers as offline for a few seconds)."""
    deadline = time.time() + seconds
    while time.time() < deadline:
        if not running_emulators(devices_listing()):
            return True
        time.sleep(2)
    return not running_emulators(devices_listing())


def stop_own_emulator(grace=0):
    """After a timeout the killed target may have left the emulator it booted. Nothing was running when the row started,
    so whatever is up now belongs to that target: ask it to stop and wait for it to leave the device list. [grace] first
    lets an emulator that is already stopping finish doing so."""
    if wait_until_gone(grace):
        return
    g.adb("emu", "kill", check=False, timeout=60)
    wait_until_gone(60)


def run_target(target):
    t0 = time.time()
    print("  running %s (timeout %d s)" % (target, timeout_for(target)), file=sys.stderr, flush=True)
    rc, out, timed_out = run_command(["make", "-s", "-C", ROOT, target], timeout_for(target))
    if timed_out:
        print("TIMEOUT %s" % target, file=sys.stderr, flush=True)
        stop_own_emulator()
    else:
        stop_own_emulator(grace=45)  # a target that returned without stopping the emulator it booted must not leak it on
    status = judge(target, rc, out, timed_out)
    print("  done %s rc=%d status=%s in %ds" % (target, rc, status, time.time() - t0), file=sys.stderr, flush=True)
    if status in ("fail", "timeout"):
        print("----- last output of %s -----\n%s\n-----" % (target, "\n".join(out.splitlines()[-25:])), file=sys.stderr, flush=True)
    return status


def with_marker(on):
    """Put the debug guard switch OFF (on=True) or remove the marker (on=False), on the emulator, through the guard."""
    import run_zt as rz
    proc = rz.setup()
    try:
        if on:
            rz.sh("touch %s" % rz.MARKER)
        else:
            rz.sh("rm -f %s" % rz.MARKER, check=False)
    finally:
        rz.teardown(proc)
    wait_until_gone(45)


def run():
    up = running_emulators(devices_listing())
    if up:
        print("ZT_NEIGHBOURS_REFUSED running=%s" % ",".join(up))
        return 2
    with open(os.path.join(ROOT, "Makefile"), encoding="utf-8") as f:
        text = f.read()
    missing = [t for t in FIXED if not makefile_has(text, t)]
    if missing:
        print("MISSING_TARGET", ",".join(missing), file=sys.stderr)
        return 1
    e2e = e2e_targets(text)
    statuses = {}
    for t in FIXED:
        statuses[t] = run_target(t)
    with_marker(True)
    try:
        for t in e2e:
            statuses[t] = run_target(t)
    finally:
        with_marker(False)
    for t, s in statuses.items():
        if s != "pass":
            print("%s %s" % (s.upper(), t), file=sys.stderr)
    line, ok = summarize(statuses)
    print(line)
    return 0 if (ok and e2e) else 1


# ---- selftest (no device) ------------------------------------------------------------------------------------------

def _i18n_out(extra=(), drop=()):
    hits = ["EraScreen.kt:65 'PLACE'", "PlaceScreen.kt:93 '>'", "PlaceScreen.kt:120 ', '"]
    hits = [h for h in hits if h.split()[0] not in drop] + list(extra)
    return "\n".join("LITERAL " + h for h in hits) + "\nI18N_LITERALS hits=%d allowed=11 control=1\n" % len(hits)


def _e2e_out(names, fails=None):
    return "".join("FAIL %s\n" % n for n in names) + "I18N_E2E_RESULT scenarios=6 pass=%d fails=%d\n" % (
        5 if len(names) == 4 else 4, len(names) if fails is None else fails)


def selftest():
    bad = []
    count = [0]

    def expect(name, cond):
        count[0] += 1
        if not cond:
            bad.append(name)

    sample = "e2e: build\ne2e-selftest:\ne2e-grid-device: b\ne2e-guard-selftest:\ne2e-new-thing: b\nfoo:\n"
    expect("selector", e2e_targets(sample) == ["e2e", "e2e-new-thing"])
    expect("selector sees a Makefile target", makefile_has(sample, "foo") and not makefile_has(sample, "bar"))

    known4 = sorted(KNOWN_I18N_E2E)
    # The exact baseline is recognised.
    expect("i18n-check baseline known", judge("i18n-check", 2, _i18n_out(), False) == "known")
    expect("e2e-i18n baseline known", judge("e2e-i18n", 2, _e2e_out(known4), False) == "known")
    # A baseline target that passes is fine.
    expect("i18n-check passing is pass", judge("i18n-check", 0, "I18N_LITERALS hits=0 allowed=11 control=1\n", False) == "pass")
    expect("e2e-i18n passing is pass", judge("e2e-i18n", 0, "I18N_E2E_RESULT scenarios=6 pass=6 fails=0\n", False) == "pass")
    # A planted fourth literal, another file:line, a missing one: each is a new failure.
    expect("fourth literal fails", judge("i18n-check", 2, _i18n_out(extra=["AppList.kt:9 'X'"]), False) == "fail")
    expect("another file:line fails", judge("i18n-check", 2, _i18n_out(drop=["PlaceScreen.kt:93"], extra=["PlaceScreen.kt:94 '>'"]), False) == "fail")
    expect("a different count fails", judge("i18n-check", 2, _i18n_out(drop=["PlaceScreen.kt:93"]), False) == "fail")
    expect("no result line fails", judge("i18n-check", 2, "LITERAL EraScreen.kt:65 'PLACE'\n", False) == "fail")
    # A planted fifth e2e-i18n failure (the 48 dp judge stays a hard failure), a swapped scenario, a count that disagrees.
    expect("fifth scenario fails", judge("e2e-i18n", 2, _e2e_out(known4 + ["targets_48dp:all_clickables_48dp_drawer"]), False) == "fail")
    expect("swapped scenario fails", judge("e2e-i18n", 2, _e2e_out(known4[:3] + ["pseudo_accented:something_else"]), False) == "fail")
    expect("three of four fails", judge("e2e-i18n", 2, _e2e_out(known4[:3]), False) == "fail")
    expect("count disagreeing fails", judge("e2e-i18n", 2, _e2e_out(known4, fails=5), False) == "fail")
    # An unrelated failing target is never baseline, even when its output holds the baseline text.
    expect("unrelated target fails", judge("e2e-chat", 1, _e2e_out(known4), False) == "fail")
    expect("unrelated target with the i18n literals fails", judge("e2e-grid", 2, _i18n_out(), False) == "fail")
    # A timeout is a failure of that target, baseline or not.
    expect("timeout of a baseline target is a timeout", judge("e2e-i18n", 2, _e2e_out(known4), True) == "timeout")
    expect("timeout of any target is a timeout", judge("e2e-chat", -9, "", True) == "timeout")
    # Timeouts: default 900 s, test-count and lint-i18n 1200 s, e2e-chat 2400 s.
    expect("default timeout", timeout_for("e2e-grid") == 900 and timeout_for("i18n-check") == 900)
    expect("chat timeout", timeout_for("e2e-chat") == 2400)
    expect("long timeouts", timeout_for("test-count") == 1200 and timeout_for("lint-i18n") == 1200)

    # The pass line.
    all_pass = {"a": "pass", "b": "pass", "c": "known", "d": "known"}
    expect("pass line", summarize(all_pass) == ("ZT_NEIGHBOURS targets=4 passed=2 known_baseline=2 new_failures=0 timeouts=0 skipped=0", True))
    expect("a new failure fails the row", summarize(dict(all_pass, e="fail"))[1] is False)
    expect("a timeout fails the row", summarize(dict(all_pass, e="timeout"))[1] is False)
    expect("an empty row fails", summarize({})[1] is False)

    # The refusal: any emulator in the listing, in any state; a phone alone is not one.
    listing = "List of devices attached\nemulator-5580\toffline\npixel-x.example:5555\tdevice\n"
    expect("refusal sees an offline emulator", running_emulators(listing) == ["emulator-5580"])
    expect("a phone is not an emulator", running_emulators("List of devices attached\npixel-x.example:5555\tdevice\n") == [])
    expect("another port is seen", running_emulators("emulator-5554\tdevice\n") == ["emulator-5554"])

    # The timeout kills the whole process group, children included, and keeps the output so far.
    t0 = time.time()
    rc, out, timed = run_command(["bash", "-c", "sleep 120 & echo child=$!; wait"], 2)
    elapsed = time.time() - t0
    m = re.search(r"child=(\d+)", out)
    expect("a hung command times out", timed and elapsed < 30)
    gone = False
    if m:
        for _ in range(20):
            try:
                os.kill(int(m.group(1)), 0)
            except ProcessLookupError:
                gone = True
                break
            time.sleep(0.25)
    expect("the child of a timed out command is dead", gone)
    rc, out, timed = run_command(["bash", "-c", "echo fine"], 30)
    expect("a quick command is not a timeout", rc == 0 and not timed and out.strip() == "fine")

    print("ZT_NEIGHBOURS_SELFTEST checks=%d fails=%d" % (count[0], len(bad)))
    for b in bad:
        print("SELFTEST_FAIL", b, file=sys.stderr)
    return 0 if not bad else 1


if __name__ == "__main__":
    if sys.argv[1:2] == ["selftest"]:
        sys.exit(selftest())
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
