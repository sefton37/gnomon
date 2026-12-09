"""Start gate, artifact list, footprint, dependency and claim checks for the zero-trust work (spec 675).

    zt_scope.py gate [BASE]        DOD-1   prints ZT_START_GATE ok
    zt_scope.py artifacts          DOD-2   prints ZT_ARTIFACTS present=<n> of <n> missing=0 control_missing=1
    zt_scope.py scope [BASE]       DOD-3   prints ZT_SCOPE changed=<n> off_list=0 planted=4 caught=4
    zt_scope.py deps [BASE]        DOD-4   prints ZT_DEPS new_dependencies=0 new_permissions=0 planted=5 caught=5
    zt_scope.py claims             DOD-24  prints ZT_CLAIMS pathspec_calls=<n> unscoped=0 bakeoff_reads=0 planted=3 caught=3

Every git call below is on one line and carries a pathspec drawn from CLAIMS, so a second build in the same repository
(the bake-off, under its own folder) never turns these checks red and is never read by them.
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_BASE = "8b0c4bb"
BASE_ENV = "DOD_BASE_1152"

# The claimed paths (spec 675 section 4b). Nothing else is read.
CLAIMS = ["app", "zt-adversary", "zt-canary", "e2e", "tools", "Makefile", "settings.gradle.kts",
          "docs/privacy.md", "docs/threat-model.md", "docs/threat-model.tsv"]

# The commits that must be ancestors of BASE: diagnostics (657), chat and memory (655), home pages (662, two commits).
REQUIRED_ANCESTORS = ["4f0a6e0", "08335f1", "9248a21", "08e9868"]

# The version catalogue at BASE, by name: it gains no entry in this spec.
CATALOGUE_NAMES = {
    "agp", "kotlin", "compose-bom", "junit", "robolectric", "sqlcipher", "compose-ui", "compose-foundation",
    "compose-activity", "core-ktx", "sqlcipher-android", "sqlite-ktx", "android-application", "kotlin-android",
    "kotlin-compose",
}

PKG = "ai/talkingrock/" + "gnomon/"
MAIN = "app/src/main/java/" + PKG
TESTS = "app/src/test/java/" + PKG

# Footprint allow-list (section 4b as amended 2026-12-09): files this spec may edit.
EDITED = [
    "app/src/main/AndroidManifest.xml", MAIN + "MainActivity.kt", MAIN + "GnomonListenerService.kt",
    MAIN + "NotificationHub.kt", MAIN + "LearnerStore.kt", MAIN + "LayoutStore.kt", MAIN + "PersonKey.kt",
    MAIN + "LearnedScreen.kt", MAIN + "DrawerScreen.kt", "app/src/main/res/values/strings.xml",
    "app/src/main/res/xml/data_extraction_rules.xml", "docs/privacy.md", "Makefile", "settings.gradle.kts",
    # Added during the build: lint (DataExtractionRules at error) wants the pre-Android-12 rules file next to the new one.
    "app/src/main/res/xml/backup_rules.xml",
    "app/build.gradle.kts", MAIN + "GnomonApp.kt", MAIN + "Diag.kt", MAIN + "DiagReport.kt", MAIN + "HealthScreen.kt",
    MAIN + "ui/ChatScreen.kt", MAIN + "ui/ChatController.kt", MAIN + "chat/ChatEngine.kt", MAIN + "chat/TurnBudget.kt",
    MAIN + "chat/ChatTemplate.kt", MAIN + "memory/KeyVault.kt", MAIN + "memory/MemoryStore.kt",
    MAIN + "memory/MemoryPort.kt", MAIN + "memory/ProfilePolicy.kt",
    # Amendment 2026-12-09b: the grid judges read the stored layout, which is now sealed; they read the debug-only dump
    # instead. Exactly this one existing driver, never a folder rule: e2e/run_diag.py and the rest stay off the list.
    "e2e/run_grid.py",
]
# Folders this spec owns outright (new files only appear here).
OWNED_PREFIXES = ["app/src/debug/", "zt-adversary/", "zt-canary/", "app/src/test/resources/inject/"]
OWNED_FILES = ["docs/threat-model.md", "docs/threat-model.tsv", "e2e/run_zt.py"]
OWNED_PATTERNS = [r"^tools/zt_[A-Za-z0-9_]+\.(py|txt)$"]
NEW_MAIN = ["SecureStore", "KeyPolicy", "Vault", "ScreenGuard", "Panic", "Quarantine", "ToolGate", "ContactClaim", "Posture",
            "SecurityScreen"]
NEW_TESTS = ["KeyPolicyTest", "SecureStoreTest", "VaultLockTest", "ScreenGuardTest", "PanicWipeTest", "QuarantineTest",
             "InjectionFixtureTest", "ToolGateTest", "ContactClaimTest", "PostureTest", "A11yAdvisoryTest",
             "StorageInventoryTest"]
# Additional new test files that bind the real code (DOD-9 amendment).
EXTRA_TESTS = ["KeyVaultMigrationTest", "MemoryLockTest", "ChatTaintBindingTest"]


def owned(path):
    if path in OWNED_FILES or any(path.startswith(p) for p in OWNED_PREFIXES):
        return True
    if any(re.match(p, path) for p in OWNED_PATTERNS):
        return True
    stem = os.path.basename(path)
    if path.startswith(MAIN) and path.count("/") == MAIN.count("/") and stem.endswith(".kt") and stem[:-3] in NEW_MAIN:
        return True
    if path.startswith(TESTS) and stem.endswith(".kt") and stem[:-3] in NEW_TESTS + EXTRA_TESTS:
        return True
    return False


def allowed(path):
    return path in EDITED or owned(path)


def base_from(argv):
    return (argv[0] if argv else "") or os.environ.get(BASE_ENV) or DEFAULT_BASE


def changed_files(base):
    """Files that differ from BASE in the claimed paths: committed, staged, modified and untracked."""
    out = set()
    d = subprocess.run(["git", "-C", ROOT, "diff", "--name-only", base, "--", *CLAIMS], capture_output=True, text=True)
    if d.returncode != 0:
        raise RuntimeError("git diff failed: " + d.stderr.strip())
    out.update(x for x in d.stdout.splitlines() if x)
    u = subprocess.run(["git", "-C", ROOT, "ls-files", "--others", "--exclude-standard", "--", *CLAIMS], capture_output=True, text=True)
    out.update(x for x in u.stdout.splitlines() if x)
    return sorted(out)


# ---- gate ---------------------------------------------------------------------------------------------------------

def gate(base):
    blocking = []
    r = subprocess.run(["git", "-C", ROOT, "merge-base", "--is-ancestor", base, "HEAD"], capture_output=True, text=True)
    if r.returncode != 0:
        blocking.append("BASE %s is not an ancestor of HEAD" % base)
    for c in REQUIRED_ANCESTORS:
        r = subprocess.run(["git", "-C", ROOT, "merge-base", "--is-ancestor", c, base], capture_output=True, text=True)
        if r.returncode != 0:
            blocking.append("commit %s is not an ancestor of BASE" % c)
    t = subprocess.run(["git", "-C", ROOT, "ls-files", "--", "app"], capture_output=True, text=True)
    if (MAIN + "LayoutStore.kt") not in t.stdout.splitlines():
        blocking.append("LayoutStore.kt is not tracked")
    # Claimed paths may differ from BASE only by this spec's own work: anything off the footprint blocks.
    for path in changed_files(base):
        if not allowed(path):
            blocking.append("claimed path changed off the footprint: " + path)
    # Control: a path off the footprint must be seen as blocking.
    if allowed(MAIN + "Ranking.kt"):
        blocking.append("control failed: Ranking.kt reads as allowed")
    if blocking:
        for b in blocking:
            print("BLOCKING", b, file=sys.stderr)
        print("ZT_START_GATE blocked=%d" % len(blocking))
        return 1
    print("ZT_START_GATE ok")
    return 0


# ---- artifacts ----------------------------------------------------------------------------------------------------

def artifact_list():
    path = os.path.join(ROOT, "tools", "zt_artifacts.txt")
    with open(path, encoding="utf-8") as f:
        return [x.strip() for x in f if x.strip() and not x.startswith("#")]


def artifacts():
    names = artifact_list()
    missing = [n for n in names if not os.path.exists(os.path.join(ROOT, n))]
    control_missing = int(not os.path.exists(os.path.join(ROOT, "tools", "zt_no_such_artifact.absent")))
    rules_ok = os.path.isfile(os.path.join(ROOT, "app/src/main/res/xml/data_extraction_rules.xml"))
    with open(os.path.join(ROOT, "app/src/main/AndroidManifest.xml"), encoding="utf-8") as f:
        referenced = "@xml/data_extraction_rules" in f.read()
    for m in missing:
        print("MISSING", m, file=sys.stderr)
    print("ZT_ARTIFACTS present=%d of %d missing=%d control_missing=%d rules_exist=%d rules_referenced=%d"
          % (len(names) - len(missing), len(names), len(missing), control_missing, int(rules_ok), int(referenced)))
    return 0 if (names and not missing and control_missing == 1 and rules_ok and referenced) else 1


# ---- scope --------------------------------------------------------------------------------------------------------

def scope(base):
    files = changed_files(base)
    off = [p for p in files if not allowed(p)]
    planted = [MAIN + "Ranking.kt", MAIN + "llm/LlamaCpp.kt", TESTS + "RankingTest.kt", "e2e/run_diag.py"]
    caught = sum(1 for p in planted if not allowed(p))
    for p in off:
        print("OFF_LIST", p, file=sys.stderr)
    print("ZT_SCOPE changed=%d off_list=%d planted=%d caught=%d" % (len(files), len(off), len(planted), caught))
    return 0 if (not off and caught == len(planted)) else 1


# ---- deps ---------------------------------------------------------------------------------------------------------

def analyse_build_diff(text):
    """(new dependency lines, new permission lines) added by a unified diff of the build files or the manifest."""
    found_deps, found_perms = [], []
    for line in text.splitlines():
        if not line.startswith("+") or line.startswith("+++"):
            continue
        body = line[1:].strip()
        if re.search(r"\b(implementation|api|compileOnly|runtimeOnly|kapt|ksp)\s*\(", body) or "project(" in body:
            found_deps.append(body)
        if "uses-permission" in body or "<permission" in body:
            found_perms.append(body)
    return found_deps, found_perms


def settings_added(text):
    """Added lines in settings.gradle.kts that are not one of the two zero-trust module includes."""
    bad = []
    for line in text.splitlines():
        if line.startswith("+") and not line.startswith("+++"):
            body = line[1:].strip()
            if body and body not in ('include(":zt-adversary")', 'include(":zt-canary")'):
                bad.append(body)
    return bad


def catalogue_names(text):
    """Entry names in the version catalogue: the key of every `name = ...` line."""
    return {m.group(1) for m in re.finditer(r"^([A-Za-z0-9_-]+)\s*=", text, re.M)}


def deps(base):
    new_deps, new_perms = [], []
    d = subprocess.run(["git", "-C", ROOT, "diff", base, "--", "app/build.gradle.kts"], capture_output=True, text=True)
    new_deps += analyse_build_diff(d.stdout)[0]
    m = subprocess.run(["git", "-C", ROOT, "diff", base, "--", "app/src/main/AndroidManifest.xml"], capture_output=True, text=True)
    new_perms += analyse_build_diff(m.stdout)[1]
    s = subprocess.run(["git", "-C", ROOT, "diff", base, "--", "settings.gradle.kts"], capture_output=True, text=True)
    bad_settings = settings_added(s.stdout)
    with open(os.path.join(ROOT, "gradle", "libs.versions.toml"), encoding="utf-8") as f:
        catalogue = catalogue_names(f.read())
    extra_entries = sorted(catalogue - CATALOGUE_NAMES)
    # Planted inputs that must each be rejected.
    planted = [
        len(analyse_build_diff("+    implementation(libs.something)\n")[0]) == 1,
        len(analyse_build_diff("+    implementation(project(\":guard\"))\n")[0]) == 1,
        len(analyse_build_diff("+<uses-permission android:name=\"x\"/>\n")[1]) == 1,
        len(settings_added("+include(\":other\")\n")) == 1,
        len(catalogue_names("[libraries]\nnewlib = { group = \"a\" }\n") - CATALOGUE_NAMES) == 1,
    ]
    for x in new_deps + new_perms + bad_settings + extra_entries:
        print("NEW", x, file=sys.stderr)
    print("ZT_DEPS new_dependencies=%d new_permissions=%d settings_extra=%d catalogue_extra=%d planted=%d caught=%d"
          % (len(new_deps), len(new_perms), len(bad_settings), len(extra_entries), len(planted), sum(planted)))
    ok = not new_deps and not new_perms and not bad_settings and not extra_entries and all(planted)
    return 0 if ok else 1


# ---- claims -------------------------------------------------------------------------------------------------------

GIT_PY = re.compile(r'"git"\s*,(?:\s*"-C"\s*,\s*[A-Za-z_]+\s*,)?\s*"([a-z-]+)"')
GIT_MAKE = re.compile(r"(?<![\w-])git\s+(?:-C\s+\S+\s+)?([a-z-]+)")
READ_VERBS = {"diff", "status", "log", "ls-files", "rev-list"}
WRITE_VERBS = {"add", "commit", "stash", "clean", "reset", "checkout", "restore"}


def inside_claims(path):
    """True when [path] is a claimed path or sits inside one."""
    return any(path == c or path.startswith(c + "/") for c in CLAIMS)


def scan_git_calls(text, kind):
    """(calls, unscoped, folder_reads) for the git calls written on the lines of [text]."""
    rx = GIT_PY if kind == "py" else GIT_MAKE
    calls = unscoped = folder = 0
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        m = rx.search(line)
        if not m:
            continue
        verb = m.group(1)
        calls += 1
        scoped = "CLAIMS" in line or any(inside_claims(t) for t in re.findall(r'"--"\s*,\s*"([^"]+)"', line))
        bad = verb in WRITE_VERBS or (verb in READ_VERBS and not scoped) or bool(re.search(r'"-A"|\s-A\b', line))
        if bad:
            unscoped += 1
        if "bake" + "off" in line:
            folder += 1
    return calls, unscoped, folder


def claim_sources():
    out = []
    with open(os.path.join(ROOT, "Makefile"), encoding="utf-8") as f:
        lines = f.read().splitlines()
    inside = False
    zt = []
    for ln in lines:
        if ln.startswith("# ---- Zero trust"):
            inside = True
        if inside:
            zt.append(ln)
    out.append(("make", "\n".join(zt)))
    tools = os.path.join(ROOT, "tools")
    for n in sorted(os.listdir(tools)):
        if n.startswith("zt_") and n.endswith(".py"):
            with open(os.path.join(tools, n), encoding="utf-8") as f:
                out.append(("py", f.read()))
    run_zt = os.path.join(ROOT, "e2e", "run_zt.py")
    if os.path.isfile(run_zt):
        with open(run_zt, encoding="utf-8") as f:
            out.append(("py", f.read()))
    return out


def claims():
    calls = unscoped = folder = 0
    for kind, text in claim_sources():
        c, u, b = scan_git_calls(text, kind)
        calls, unscoped, folder = calls + c, unscoped + u, folder + b
    # Planted violations, written at run time so this file does not hold them as text.
    g = "gi" + "t"
    planted = [
        'subprocess.run(["%s", "status", "--porcelain"])' % g,
        'subprocess.run(["%s", "-C", ROOT, "log", "--", "%s"])' % (g, "bake" + "off"),
        'subprocess.run(["%s", "add", "-A"])' % g,
    ]
    caught = 0
    for p in planted:
        _, u, b = scan_git_calls(p, "py")
        if u or b:
            caught += 1
    # Rule (c): every path in the allow-list sits inside a claim.
    outside = [p for p in EDITED + OWNED_FILES if not any(p == c or p.startswith(c + "/") for c in CLAIMS)]
    for p in outside:
        print("OUTSIDE_CLAIMS", p, file=sys.stderr)
    print("ZT_CLAIMS pathspec_calls=%d unscoped=%d bakeoff_reads=%d planted=%d caught=%d outside_claims=%d"
          % (calls, unscoped, folder, len(planted), caught, len(outside)))
    return 0 if (unscoped == 0 and folder == 0 and caught == len(planted) and calls > 0 and not outside) else 1


def main(argv):
    if not argv:
        return 2
    cmd, rest = argv[0], argv[1:]
    if cmd == "gate":
        return gate(base_from(rest))
    if cmd == "artifacts":
        return artifacts()
    if cmd == "scope":
        return scope(base_from(rest))
    if cmd == "deps":
        return deps(base_from(rest))
    if cmd == "claims":
        return claims()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
