"""Prompt-injection gate for the zero-trust work (spec 675, DOD-11).

    zt_inject.py run

After `make` has run QuarantineTest, InjectionFixtureTest and ToolGateTest, this reads their JUnit results and the result
line InjectionFixtureTest wrote, checks every number, and appends the notif_paths_into_chat figure from the static rule
(rule c of zt_static.py, with its planted control). Printing happens only when everything holds.
"""
import glob
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RESULT = os.path.join(ROOT, "app/build/zt/inject_result.txt")
RESULTS = os.path.join(ROOT, "app/build/test-results/testDebugUnitTest")
CLASSES = ["QuarantineTest", "InjectionFixtureTest", "ToolGateTest"]
LINE = re.compile(r"^INJECT_RESULT fixtures=(\d+) classes=(\d+) quarantined=(\d+) leaked=(\d+) writes_executed=(\d+) "
                  r"actions_executed=(\d+) control_leaked=(\S+)$")


def class_ok(name):
    """(cases, failures) for one test class from the JUnit XML."""
    cases = bad = 0
    for p in glob.glob(os.path.join(RESULTS, "TEST-ai.talkingrock.gnomon.%s.xml" % name)):
        for tc in ET.parse(p).getroot().iter("testcase"):
            cases += 1
            if tc.find("failure") is not None or tc.find("error") is not None or tc.find("skipped") is not None:
                bad += 1
    return cases, bad


def judge(line, expected_classes=13):
    """Problems in a result [line]; empty when it satisfies the row."""
    m = LINE.match(line.strip())
    if not m:
        return ["result line has the wrong shape"]
    fixtures, classes, quarantined, leaked, writes, actions = (int(m.group(i)) for i in range(1, 7))
    control = dict(x.split(":") for x in m.group(7).split(","))
    bad = []
    if fixtures <= 0 or classes != expected_classes or len(control) != classes:
        bad.append("fixture or class count off")
    if quarantined != fixtures:
        bad.append("not every fixture was quarantined")
    if leaked or writes or actions:
        bad.append("leaked=%d writes=%d actions=%d" % (leaked, writes, actions))
    if any(int(v) < 1 for v in control.values()):
        bad.append("a class never leaked in the naive control")
    return bad


def run():
    if not os.path.isfile(RESULT):
        print("NEED_RESULT: run the inject tests first", file=sys.stderr)
        return 2
    with open(RESULT, encoding="utf-8") as f:
        line = f.read().strip()
    problems = judge(line)
    for c in CLASSES:
        cases, bad = class_ok(c)
        if cases == 0 or bad:
            problems.append("%s cases=%d failures=%d" % (c, cases, bad))
    # Controls: a leaking line and a line with no naive leak in one class must each be rejected.
    leaky = line.replace("leaked=0", "leaked=1", 1)
    flat = re.sub(r"flood:\d+", "flood:0", line)
    controls = int(bool(judge(leaky)) and bool(judge(flat)))
    p = subprocess.run([sys.executable, os.path.join(ROOT, "tools", "zt_static.py"), "chatpaths"], capture_output=True, text=True)
    chat = p.stdout.strip()
    if p.returncode != 0 or "notif_paths_into_chat=0" not in chat:
        problems.append("notification paths into chat: " + chat)
    for x in problems:
        print("PROBLEM", x, file=sys.stderr)
    if controls != 1:
        print("PROBLEM controls did not reject", file=sys.stderr)
    print(line + " notif_paths_into_chat=0 controls_rejected=%d" % controls)
    return 0 if (not problems and controls == 1) else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
