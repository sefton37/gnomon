"""Mutation check for the zero-trust work (spec 675, DOD-12).

    zt_mutants.py run

Fifteen deliberate breakages, each made in a scratch copy of the project and each required to be caught by a unit test, the
static rules or the manifest assertions. An unmodified copy is run first and must pass all three, so a catch is never
just a broken build. A compile error counts as BROKEN, which is not a catch. The scratch copy lives under TMPDIR and is
removed at the end. Pattern from tools/diag_mutants.py in this folder.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
D = os.path.join("app", "src", "main", "java", "ai", "talkingrock", "gnomon") + os.sep
MANIFEST = os.path.join("app", "src", "main", "AndroidManifest.xml")
KEEP = ["app", "guard", "modelpack", "gradle", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat"]
SKIP = {".gradle", "build", ".git", "out", "__pycache__", ".idea", ".cxx"}
TEST_CLASSES = ["KeyPolicyTest", "SecureStoreTest", "VaultLockTest", "ScreenGuardTest", "PanicWipeTest", "QuarantineTest",
                "InjectionFixtureTest", "ToolGateTest", "ContactClaimTest", "PostureTest", "A11yAdvisoryTest", "StorageInventoryTest",
                "KeyVaultMigrationTest", "MemoryLockTest", "ChatTaintBindingTest"]
MERGED = os.path.join("app", "build", "intermediates", "merged_manifests", "release", "processReleaseManifest", "AndroidManifest.xml")

# (label, file, old text, new text, occurrences, catcher) where catcher is unit, static or manifest.
MUTANTS = [
    ("remove FLAG_SECURE", D + "ScreenGuard.kt",
     "if (secureOn()) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)",
     "if (secureOn()) Unit", 1, "unit"),
    ("remove obscured-touch filtering", D + "ScreenGuard.kt",
     "window.decorView.filterTouchesWhenObscured = true", "window.decorView.filterTouchesWhenObscured = false", 1, "unit"),
    ("allowBackup true", MANIFEST, 'android:allowBackup="false"', 'android:allowBackup="true"', 1, "manifest"),
    ("export a provider", MANIFEST, "<!-- Libraries merge in a profile-install receiver",
     '<provider android:name="x.P" android:authorities="x.p" android:exported="true" />\n        <!-- Libraries merge in a profile-install receiver',
     1, "manifest"),
    ("neutralise the taint rule", D + "ToolGate.kt", "fun isTainted(): Boolean = tainted.get() == true", "fun isTainted(): Boolean = false", 1, "unit"),
    ("drop AAD", D + "SecureStore.kt", "cipher.updateAAD(aad())", "", 2, "unit"),
    ("stop escaping the nonce", D + "Quarantine.kt", 'out = out.replace(nonce, "[nonce]", ignoreCase = true)', "out = out", 1, "unit"),
    ("prefix-match the contacts URI again", D + "ContactClaim.kt",
     "if (!PersonKey.isContactUri(uri)) return false",
     "if (PersonKey.isContactUri(uri)) return true\n        if (!PersonKey.isContactUri(uri)) return false", 1, "unit"),
    ("log notification text", D + "GnomonListenerService.kt",
     "private val contacts: ContactResolver by lazy { ContactClaim.forContext(this) }",
     'private val contacts: ContactResolver by lazy { ContactClaim.forContext(this) }\n    private fun leak(t: String) { android.util.Log.d("n", t) }',
     1, "static"),
    ("panic wipe skips the key alias", D + "Panic.kt",
     'steps += Step("alias:$alias") { deleteAlias(alias) }', 'steps += Step("alias:$alias") { }', 1, "unit"),
    ("vault window set to hours", D + "KeyPolicy.kt", "const val VAULT_WINDOW_SECONDS = 30", "const val VAULT_WINDOW_SECONDS = 7200", 1, "unit"),
    ("INTERNET added", MANIFEST, "<!-- No permissions are requested.",
     '<uses-permission android:name="android.permission.INTERNET" />\n    <!-- No permissions are requested.', 1, "manifest"),
    ("role markers no longer escaped", D + "Quarantine.kt",
     "out = ChatTemplate.plain(out).replace('<', '‹').replace('>', '›')", "out = out", 1, "unit"),
    ("ToolGate removed from addMessage", D + "memory" + os.sep + "MemoryPort.kt",
     "if (ToolGate.allowWrite()) inner.addMessage(sessionId, role, text, whenMs) else 0L",
     "inner.addMessage(sessionId, role, text, whenMs)", 1, "unit"),
    ("memory key wrapped by an unbound key", D + "KeyPolicy.kt",
     'KeyPlan(VAULT_ALIAS, 256, "GCM", true, deviceSecure, VAULT_WINDOW_SECONDS, deviceSecure, false)',
     'KeyPlan(VAULT_ALIAS, 256, "GCM", true, false, 0, false, false)', 1, "unit"),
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


def gradle(proj, *args):
    cmd = ["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), *args]
    p = subprocess.run(cmd, cwd=proj, capture_output=True, text=True, timeout=2400)
    out = p.stdout + p.stderr
    failing = bool(re.search(r"\d+ tests? completed, \d+ failed|There were failing tests", out))
    compile_error = "Compilation error" in out or re.search(r"^e: ", out, re.M) is not None
    return p.returncode, failing, compile_error


def unit(proj):
    args = ["testDebugUnitTest"]
    for c in TEST_CLASSES:
        args += ["--tests", "ai.talkingrock.gnomon." + c]
    return gradle(proj, *args)


def static_ok(proj):
    env = dict(os.environ, ZT_ROOT=proj)
    p = subprocess.run([sys.executable, os.path.join(ROOT, "tools", "zt_static.py"), "run"], capture_output=True, text=True, env=env)
    return p.returncode == 0


def manifest_ok(proj):
    rc, _, _ = gradle(proj, "processReleaseManifest")
    if rc != 0:
        return None
    p = subprocess.run([sys.executable, os.path.join(ROOT, "tools", "zt_manifest.py"), "xml", os.path.join(proj, MERGED)],
                       capture_output=True, text=True)
    return p.returncode == 0


def judge(proj, catcher):
    """'killed', 'SURVIVED' or 'BROKEN' for the mutant now in [proj], read through [catcher]."""
    if catcher == "unit":
        rc, failing, compile_error = unit(proj)
        if compile_error:
            return "BROKEN"
        return "killed" if (rc != 0 and failing) else "SURVIVED"
    if catcher == "static":
        return "SURVIVED" if static_ok(proj) else "killed"
    ok = manifest_ok(proj)
    return "BROKEN" if ok is None else ("SURVIVED" if ok else "killed")


def run():
    work = tempfile.mkdtemp(prefix="gnomon-zt-mutants.")
    killed = 0
    try:
        proj = os.path.join(work, "p")
        copy_project(proj)
        rc, _, _ = unit(proj)
        base_unit = rc == 0
        base_static = static_ok(proj)
        base_manifest = manifest_ok(proj)
        if not (base_unit and base_static and base_manifest):
            print("MUTANTS baseline copy fails its own checks: unit=%s static=%s manifest=%s" % (base_unit, base_static, base_manifest),
                  file=sys.stderr)
            return 2
        for label, rel, old, new, times, catcher in MUTANTS:
            target = os.path.join(proj, rel)
            with open(target, encoding="utf-8") as f:
                original = f.read()
            if original.count(old) != times:
                print("mutant '%s' does not apply %d time(s) (%d)" % (label, times, original.count(old)), file=sys.stderr)
                return 2
            with open(target, "w", encoding="utf-8") as f:
                f.write(original.replace(old, new))
            try:
                state = judge(proj, catcher)
            finally:
                with open(target, "w", encoding="utf-8") as f:
                    f.write(original)
            killed += state == "killed"
            print("  %s [%s]: %s" % (label, catcher, state), file=sys.stderr, flush=True)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print("MUTANTS caught=%d of %d" % (killed, len(MUTANTS)))
    return 0 if killed == len(MUTANTS) == 15 else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
