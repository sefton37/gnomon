"""Mutation check for the global foundations (spec 659): break the app seven ways in a scratch copy; the unit tests
must fail every time.

An unmodified copy is run first and must pass, so a failure is never just a broken build. A mutant only counts as
killed when Gradle reports failing tests; a compile error is reported as BROKEN and counts as survived, because it
proves nothing about the tests. Each mutant must apply exactly once.

The seven: the 12 and 24 hour setting is ignored; the native digit systems lose their glyphs (a blank clock); the word
segmenter stops cutting words; normalisation is skipped; the glyph check passes partial coverage; the all-clear line
loses its time; a no-access string says that something was dealt with.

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
VALUES = os.path.join("app", "src", "main", "res", "values", "strings.xml")
MUTANTS = [
    ("the 12 and 24 hour setting is ignored", D + "TimeText.kt",
     "val ascii = if (is24Hour) {", "val ascii = if (true) {"),
    ("the native digits lose their glyphs", D + "PixelFont.kt",
     "digits('" + chr(0x0660) + "', *arabicIndic.toTypedArray())", "// native digits removed"),
    ("the segmenter cuts sentences, not words", D + "Segmenter.kt",
     "BreakIterator.getWordInstance(locale)", "BreakIterator.getSentenceInstance(locale)"),
    ("normalisation is skipped", D + "TextNorm.kt",
     "fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)",
     "fun nfc(text: String): String = text"),
    ("partial glyph coverage counts as drawable", D + "PixelFont.kt",
     "text.all { glyph(it) != null }", "text.any { glyph(it) != null }"),
    ("the all-clear line loses its time", VALUES,
     'as of <xliff:g id="time" example="8:31">%2$s</xliff:g>.</string>', "as of 12:00.</string>"),
    ("a no-access string says something was dealt with", VALUES,
     "Unknown until Gnomon has notification access.", "All handled until Gnomon has notification access."),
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
    work = tempfile.mkdtemp(prefix="gnomon-i18n-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("I18N_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, rel, old, new in MUTANTS:
            target = os.path.join(proj, rel)
            with open(target, encoding="utf-8") as fh:
                original = fh.read()
            if original.count(old) != 1:
                raise SystemExit("mutant '%s' does not apply exactly once (%d)" % (label, original.count(old)))
            with open(target, "w", encoding="utf-8") as fh:
                fh.write(original.replace(old, new))
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                with open(target, "w", encoding="utf-8") as fh:
                    fh.write(original)
            dead = rc != 0 and failing and not compile_error
            killed += dead
            state = "killed" if dead else ("BROKEN (compile error)" if compile_error else "SURVIVED")
            print("  %s: %s" % (label, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("I18N_MUTANTS killed=%d survived=%d" % (killed, len(MUTANTS) - killed))
    return 0 if killed == len(MUTANTS) else 1


if __name__ == "__main__":
    sys.exit(main())
