"""Mutation check for the eras: break the era code six ways in a scratch copy; the unit tests must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as
killed when Gradle reports failing tests; a compile error is reported as BROKEN and counts as survived, because it
proves nothing about the tests.

The scratch copy lives under TMPDIR (the system default when unset) and is removed at the end.
Same shape as tools/mutants.py.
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
    ("resolve ignores the stored id", D + "Era.kt",
     "all.firstOrNull { it.id == storedId } ?: default", "all.first()"),
    ("default era is no longer the Field Terminal", D + "Era.kt",
     "val default: Era get() = EraField16", "val default: Era get() = EraPhosphor70"),
    ("cache key becomes every minute", D + "Era.kt",
     "minuteOfDay.coerceIn(0, 1439) / 10 * 10", "minuteOfDay.coerceIn(0, 1439)"),
    ("store writes the label, not the id", D + "EraStore.kt",
     "settings.write(KEY, era.id)", "settings.write(KEY, era.label)"),
    ("4-bit palette loses a standard colour", D + "EraHome4.kt",
     "argb(0xAA5500)", "argb(0xAA5501)"),
    ("16-bit sky drifts from the first phase", D + "EraField16.kt",
     "skyFrame(width, height, minuteOfDay)", "skyFrame(width, height, minuteOfDay + 1)"),
]


def copy_project(dst):
    skip = {".gradle", "build", ".git", "out", "__pycache__", ".idea"}
    shutil.copytree(ROOT, dst, ignore=lambda d, names: [n for n in names if n in skip], symlinks=True)


def run_tests(proj):
    p = subprocess.run(["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "testDebugUnitTest"],
                       cwd=proj, capture_output=True, text=True, timeout=1500)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="gnomon-era-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("ERA_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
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
    print("ERA_MUTANTS killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
