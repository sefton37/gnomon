"""Mutation check for the guard engine: break it eight ways in a scratch copy; the engine tests must fail every time.

An unmodified copy runs first and must pass, so a failure is never just a broken build. A mutant counts as killed only
when Gradle reports failing tests. A compile error, or a snippet that is no longer in the source, is reported as
BROKEN and counts as survived (it proves nothing about the tests). Same method as tools/mutants.py (MIT, same author).

The scratch copy is a stand-alone Gradle project holding only the guard module, so no Android SDK is involved.
Output: GUARD_MUTANTS killed=<n> survived=<n> broken=<n>
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
G = os.path.join("guard", "src", "main", "kotlin", "ai", "talkingrock", "guard") + os.sep
# (label, file, exact text in the shipping source, replacement)
MUTANTS = [
    ("an unknown sender alone warns", G + "Guard.kt",
     "val unknown = if (saved == false) 1 else 0", "val unknown = if (saved == false) 5 else 0"),
    ("the saved-contact suppression is removed", G + "Guard.kt",
     "if (saved == true) scores.remove(Family.PAYMENT)", "if (false) scores.remove(Family.PAYMENT)"),
    ("the OTP-sharing signal is off", G + "Guard.kt",
     "found.filter { it.family != Family.PROMO }", "found.filter { it.family != Family.PROMO && it.family != Family.OTP_SHARE }"),
    ("the lookalike comparison is off", G + "Links.kt",
     "if (hit) return LinkClass.LOOKALIKE_STRONG", "if (false) return LinkClass.LOOKALIKE_STRONG"),
    ("the input cap is removed", G + "Guard.kt",
     "val body = input.text.take(MAX_INPUT_CHARS)", "val body = input.text"),
    ("a corrupt pack is accepted", G + "Pack.kt",
     'if (schema !is Long || schema.toInt() != SCHEMA) return PackLoad.Rejected("schema")',
     'if (schema !is Long) return PackLoad.Rejected("schema")'),
    ("the classifier may replace a rules warning", G + "Guard.kt",
     "if (rules.warning != null) return rules.warning", "if (rules.warning != null && classifier == null) return rules.warning"),
    ("Unicode normalisation is off", G + "Normalise.kt",
     "return Normalizer.normalize(sb, Normalizer.Form.NFKC).lowercase()", "return sb.toString().lowercase()"),
]
SETTINGS = 'rootProject.name = "guardmut"\ninclude(":guard")\n' + """pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
"""


def make_project(dst):
    """A scratch project: the guard module, the version catalogue, the root plugin declarations and the wrapper."""
    os.makedirs(dst)
    skip = {"build", ".gradle", "__pycache__"}
    shutil.copytree(os.path.join(ROOT, "guard"), os.path.join(dst, "guard"), ignore=lambda d, n: [x for x in n if x in skip])
    shutil.copytree(os.path.join(ROOT, "gradle"), os.path.join(dst, "gradle"))
    for f in ("gradlew", "gradle.properties", "build.gradle.kts"):
        shutil.copy(os.path.join(ROOT, f), os.path.join(dst, f))
    with open(os.path.join(dst, "settings.gradle.kts"), "w") as fh:
        fh.write(SETTINGS)


def run_tests(proj):
    flags = os.environ.get("GNOMON_GRADLE_FLAGS", "").split()
    p = subprocess.run(["./gradlew", *flags, ":guard:test"], cwd=proj, capture_output=True, text=True, timeout=1500,
                       env={**os.environ, "JAVA_HOME": os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-21-openjdk-amd64")})
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def main():
    work = tempfile.mkdtemp(prefix="guard-mutants.")
    killed = survived = broken = 0
    try:
        proj = os.path.join(work, "p")
        make_project(proj)
        rc, _, _ = run_tests(proj)
        if rc != 0:
            print("GUARD_MUTANTS baseline copy does not pass its own tests", file=sys.stderr)
            return 2
        for label, rel, old, new in MUTANTS:
            target = os.path.join(proj, rel)
            with open(target, encoding="utf-8") as fh:
                original = fh.read()
            if original.count(old) != 1:
                print("BROKEN   %s (snippet found %d times)" % (label, original.count(old)), file=sys.stderr)
                broken += 1
                continue
            with open(target, "w", encoding="utf-8") as fh:
                fh.write(original.replace(old, new))
            try:
                rc, failing, compile_error = run_tests(proj)
            finally:
                with open(target, "w", encoding="utf-8") as fh:
                    fh.write(original)
            if compile_error:
                print("BROKEN   %s (compile error)" % label, file=sys.stderr)
                broken += 1
            elif failing:
                print("KILLED   %s" % label, file=sys.stderr)
                killed += 1
            else:
                print("SURVIVED %s" % label, file=sys.stderr)
                survived += 1
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("GUARD_MUTANTS killed=%d survived=%d broken=%d" % (killed, survived, broken))
    return 0 if killed == len(MUTANTS) and survived == 0 and broken == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
