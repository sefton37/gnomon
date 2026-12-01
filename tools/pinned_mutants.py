"""Mutation check for the home pages (spec 662): break the app eight ways in a scratch copy; the unit tests must fail
every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. Every edit of a mutant must
apply exactly once (otherwise the run stops), and a mutant only counts as killed when Gradle reports failing tests; a
compile error is reported as BROKEN and counts as survived, because it proves nothing about the tests.

The eight: pin ignores the 24 entry cap; a folder does not dissolve at one app; reconcile runs on a list without Gnomon's
own entry; move loses the entry it moves; the codec drops folder names; an unknown version throws instead of loading
empty; the icon cache key is the package only; the icon load runs on the caller's thread.

The scratch copy lives under TMPDIR (the system default when unset) and is removed at the end.
Pattern from tools/mutants.py in this repository (MIT).
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "gnomon") + os.sep
# (label, [(file, old, new), ...]): every edit must match exactly once.
MUTANTS = [
    ("pin ignores the cap", [(D + "HomeLayout.kt",
        "if (contains(key) || isFull) this else HomeLayout(slots + Slot.App(key))",
        "if (contains(key)) this else HomeLayout(slots + Slot.App(key))")]),
    ("a folder does not dissolve at one app", [(D + "HomeLayout.kt",
        "1 -> Slot.App(folder.keys[0])", "1 -> folder")]),
    ("reconcile runs on a list without Gnomon's own entry", [(D + "HomeLayout.kt",
        "if (installed.none { it.packageName == ownPackage }) return this", "if (false) return this")]),
    ("move loses the entry it moves", [(D + "HomeLayout.kt",
        "list.add(target, list.removeAt(from))", "list.removeAt(from)")]),
    ("the codec drops folder names", [(D + "LayoutCodec.kt",
        "out.append('F').append(FIELD).append(escape(slot.name))", "out.append('F').append(FIELD).append(escape(\"\"))")]),
    ("an unknown version throws instead of loading empty", [
        (D + "LayoutCodec.kt",
         "fun decode(text: String?): HomeLayout = try {\n        parse(text)\n    } catch (_: RuntimeException) {\n        HomeLayout()\n    }",
         "fun decode(text: String?): HomeLayout = parse(text)"),
        (D + "LayoutCodec.kt",
         "if (lines[0] != VERSION_LINE) return HomeLayout()", "if (lines[0] != VERSION_LINE) error(\"unknown version\")")]),
    ("the icon cache key is the package only", [(D + "AppIcons.kt",
        "data class IconKey(val packageName: String, val activityClass: String, val updatedAt: Long, val density: Int)",
        "data class IconKey(val packageName: String, val activityClass: String, val updatedAt: Long, val density: Int) {\n"
        "    override fun equals(other: Any?) = other is IconKey && other.packageName == packageName\n"
        "    override fun hashCode() = packageName.hashCode()\n}")]),
    ("the icon load runs on the caller's thread", [(D + "AppIcons.kt", "executor.execute {", "run {")]),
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
    work = tempfile.mkdtemp(prefix="gnomon-pinned-mutants.")
    killed = applied = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("PINNED_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, edits in MUTANTS:
            originals = {}
            for rel, old, new in edits:
                target = os.path.join(proj, rel)
                text = originals.setdefault(rel, open(target).read())
                current = open(target).read()
                if current.count(old) != 1:
                    raise SystemExit("mutant '%s' does not apply exactly once (%d)" % (label, current.count(old)))
                open(target, "w").write(current.replace(old, new))
            applied += 1
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                for rel, text in originals.items():
                    open(os.path.join(proj, rel), "w").write(text)
            dead = rc != 0 and failing and not compile_error
            killed += dead
            state = "killed" if dead else ("BROKEN (compile error)" if compile_error else "SURVIVED")
            print("  %s: %s" % (label, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("PINNED_MUTANTS applied=%d killed=%d of %d" % (applied, killed, len(MUTANTS)))
    return 0 if killed == len(MUTANTS) == applied else 1


if __name__ == "__main__":
    sys.exit(main())
