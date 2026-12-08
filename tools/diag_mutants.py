"""Mutation check for diagnostics (spec 657): break the code six ways in a scratch copy; the Diag unit tests must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as
killed when Gradle reports failing tests; a compile error is reported as BROKEN and counts as survived, because it
proves nothing about the tests.

The scratch copy holds only what Gradle needs (the app, the guard module, an empty asset pack, the build files); it lives
under TMPDIR (the system default when unset) and is removed at the end.
Pattern from tools/mutants.py in this folder.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "gnomon") + os.sep
KEEP = ["app", "guard", "modelpack", "gradle", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat"]
SKIP = {".gradle", "build", ".git", "out", "__pycache__", ".idea", ".cxx"}
FILTER = "ai.talkingrock.gnomon.Diag*"

MUTANTS = [
    ("the redactor emits the message again", D + "DiagReport.kt",
     """.append(if (classKept(name)) name else "[class removed]").append('\\n')""",
     """.append(if (classKept(name)) name else "[class removed]").append(": ").append(cur.message).append('\\n')"""),
    ("the event cap is removed", D + "Diag.kt",
     "var keep = if (events.size > maxEvents) events.subList(events.size - maxEvents, events.size) else events",
     "var keep = events"),
    ("expiry is disabled", D + "Diag.kt",
     ".filter { it.epochSeconds >= oldest }", ".filter { true }"),
    ("the crash handler stops chaining to the previous handler", D + "Diag.kt",
     "        previous?.uncaughtException(t, e)\n", "        if (previous == null) return\n"),
    ("the link length cap is removed", D + "DiagReport.kt",
     "if (used + cost > budget) break", "if (cost < 0) break"),
    ("the report omits the crash trace", D + "DiagReport.kt",
     "val trace = capBytes(i.trace, MAX_REPORT_TRACE_BYTES).trimEnd('\\n')", "val trace = \"\""),
]


def copy_project(dst):
    def ignore(d, names):
        out = [n for n in names if n in SKIP]
        # The install-time model pack holds a large model file; the unit tests never read it.
        if os.path.basename(d) == "main" and os.path.basename(os.path.dirname(d)) == "src" and \
                os.path.basename(os.path.dirname(os.path.dirname(d))) == "modelpack":
            out += [n for n in names if n == "assets"]
        return out
    os.makedirs(dst)
    for name in KEEP:
        src = os.path.join(ROOT, name)
        if os.path.isdir(src):
            shutil.copytree(src, os.path.join(dst, name), ignore=ignore, symlinks=True)
        else:
            shutil.copy2(src, os.path.join(dst, name))
    os.makedirs(os.path.join(dst, "modelpack", "src", "main", "assets"), exist_ok=True)


def run_tests(proj):
    cmd = ["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "testDebugUnitTest", "--tests", FILTER]
    p = subprocess.run(cmd, cwd=proj, capture_output=True, text=True, timeout=2400)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="gnomon-diag-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("DIAG_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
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
    print("DIAG_MUTANTS killed=%d of=%d survivors=%d" % (killed, len(MUTANTS), len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
