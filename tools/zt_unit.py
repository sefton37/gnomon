"""Named unit tests of the zero-trust work (spec 675, DOD-9).

    zt_unit.py run BASE

Reads the JUnit results `make test-run` just produced. Every name in tools/zt_unit_names.txt (at least forty) must exist
and have passed, and the whole suite must be at least the BASE test count plus the number of names. The BASE count is
computed from the commit, never typed. A name that is missing and a name that failed are both planted as controls.
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import test_report  # noqa: E402

NAMES = os.path.join(ROOT, "tools", "zt_unit_names.txt")
MIN_NAMES = 40


def read_names():
    with open(NAMES, encoding="utf-8") as f:
        return [x.strip() for x in f if x.strip() and not x.startswith("#")]


def base_count(base):
    """Number of @Test annotations in the unit-test sources at the BASE commit."""
    r = subprocess.run(["git", "-C", ROOT, "grep", "-h", "-e", "@Test", base, "--", "app/src/test"], capture_output=True, text=True)
    if r.returncode not in (0, 1):
        raise RuntimeError("git grep failed: " + r.stderr.strip())
    return len([x for x in r.stdout.splitlines() if x.strip().startswith("@Test")])


def judge(names, cases, base):
    """(present, passed, total, floor) for [names] against [cases] (name, qualified, passed) and a BASE count."""
    by = {}
    for n, q, ok in cases:
        by[q] = ok
        by.setdefault(n, ok)
    present = [w for w in names if w in by]
    passed = [w for w in present if by[w]]
    return len(present), len(passed), len(cases), base + len(names)


def run(base):
    names = read_names()
    cases = test_report.load()
    if not cases:
        print("NEED_RESULTS: run make test-run first", file=sys.stderr)
        return 2
    b = base_count(base)
    present, passed, total, floor = judge(names, cases, b)
    # Controls: a name that does not exist and a case that failed must both be seen as not passing.
    c_present, c_passed, _, _ = judge(["NoSuchTest.nothing"], cases, b)
    f_present, f_passed, _, _ = judge(["X.y"], [("y", "X.y", False)], b)
    controls_ok = int(c_present == 0 and f_present == 1 and f_passed == 0)
    failed = [q for _, q, ok in cases if not ok]
    ok = (len(names) >= MIN_NAMES and present == len(names) == passed and total >= floor and not failed and controls_ok == 1)
    for w in names:
        if w not in {q for _, q, _ in cases}:
            print("MISSING", w, file=sys.stderr)
    print("ZT_UNIT names=%d present=%d passed=%d base=%d total=%d floor=%d failed=%d controls_ok=%d"
          % (len(names), present, passed, b, total, floor, len(failed), controls_ok))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(run(sys.argv[2]) if sys.argv[1:2] == ["run"] and len(sys.argv) > 2 else 2)
