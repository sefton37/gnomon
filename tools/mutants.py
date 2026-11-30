"""Mutation check: break the app six ways in a scratch copy; the unit tests must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as
killed when Gradle reports failing tests; a compile error is reported as BROKEN and counts as survived, because it
proves nothing about the tests.

The scratch copy lives under TMPDIR (the system default when unset) and is removed at the end.
Pattern from an earlier project by the same author (MIT).
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "gnomon") + os.sep
MUTANTS = [
    ("ongoing notifications become eligible", D + "Features.kt",
     "    n.ongoing || n.media || n.progress || n.groupSummary || n.category in STRUCTURAL_CATEGORIES",
     "    n.media || n.progress || n.groupSummary || n.category in STRUCTURAL_CATEGORIES"),
    ("needs-you cap raised from five to six", D + "Ranking.kt",
     "const val MAX_NEEDS_YOU = 5", "const val MAX_NEEDS_YOU = 6"),
    ("messaging bonus removed", D + "Features.kt",
     "f.conversation -> if (f.contactLinked) 0.90 else 0.85", "f.conversation -> if (f.contactLinked) 0.90 else 0.40"),
    ("late evening no longer night", D + "Sky.kt",
     "minuteOfDay < 5 * 60 || minuteOfDay >= 21 * 60 -> SkyPhase.NIGHT", "minuteOfDay < 5 * 60 -> SkyPhase.NIGHT"),
    ("drawer lists Gnomon itself", D + "AppList.kt",
     ".filter { it.packageName != ownPackage }", ".filter { true }"),
    ("clock hour loses its zero padding", D + "LedClock.kt",
     '"%02d:%02d".format(Locale.ROOT, hour, minute)', '"%d:%02d".format(Locale.ROOT, hour, minute)'),
]


def copy_project(dst):
    skip = {".gradle", "build", ".git", "out", "__pycache__", ".idea"}
    shutil.copytree(ROOT, dst, ignore=lambda d, names: [n for n in names if n in skip], symlinks=True)


def run_tests(proj):
    p = subprocess.run(["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "testDebugUnitTest"], cwd=proj, capture_output=True, text=True, timeout=1500)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="gnomon-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, rel, old, new in MUTANTS:
            target = os.path.join(proj, rel)
            original = open(target).read()
            if original.count(old) != 1:
                raise SystemExit("mutant '%s' does not apply exactly once (%d)" % (label, original.count(old)))
            open(target, "w").write(original.replace(old, new))
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                open(target, "w").write(original)
            dead = rc != 0 and failing and not compile_error
            killed += dead
            state = "killed" if dead else ("BROKEN (compile error)" if compile_error else "SURVIVED")
            print("  %s: %s" % (label, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("MUTANTS killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
