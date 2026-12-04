"""Mutation check for the real sky: break the sun, moon, place and cache code seven ways in a scratch copy; the unit
tests must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as
killed when Gradle reports failing tests; a compile error is reported as BROKEN and counts as survived, because it
proves nothing about the tests.

The scratch copy lives under TMPDIR (the system default when unset) and is removed at the end.
Same shape as tools/era_mutants.py.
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
    ("sun azimuth mirrored", D + "Astro.kt",
     "return norm360(az) to el", "return norm360(360.0 - az) to el"),
    ("refraction constant dropped", D + "Astro.kt",
     "const val HORIZON = -0.833", "const val HORIZON = 0.0"),
    ("moon bright limb not mirrored in the south", D + "Astro.kt",
     "var direction = q - chi", "var direction = (if (lat < 0.0) -1.0 else 1.0) * (q - chi)"),
    ("band thresholds shifted", D + "SkyReal.kt",
     "sunElevation < -6.0 -> NAUTICAL", "sunElevation < -5.0 -> NAUTICAL"),
    ("a picked place ignored in favour of the zone", D + "Place.kt",
     "if (picked != null) return picked", "if (picked != null && zones.find(zoneId) == null) return picked"),
    ("moon drawn below the horizon", D + "SkyReal.kt",
     "fun moonVisible(moon: Astro.MoonState): Boolean = moon.elevation > VISIBLE_BELOW",
     "fun moonVisible(moon: Astro.MoonState): Boolean = true"),
    ("cache key without the date", D + "Era.kt",
     "val key = Key(era.id, width, height, step, place.key, moment.localDay)",
     "val key = Key(era.id, width, height, step, place.key, 0L)"),
]


def copy_project(dst):
    # bakeoff/ is 2.7 GB of experiment data the Gradle build never reads; copying it overflows the sandbox's scratch space.
    skip = {".gradle", "build", ".git", "out", "__pycache__", ".idea", "bakeoff"}
    shutil.copytree(ROOT, dst, ignore=lambda d, names: [n for n in names if n in skip], symlinks=True)


def run_tests(proj):
    p = subprocess.run(["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "testDebugUnitTest"],
                       cwd=proj, capture_output=True, text=True, timeout=1500)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="gnomon-sky-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("SKY_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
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
    print("SKY_MUTANTS killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
