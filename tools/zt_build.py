"""Build matrix for the zero-trust work (spec 675, DOD-13).

    zt_build.py run

Builds debug, release, the bundle and the two test-module APKs (each through the Makefile's own targets or one Gradle task),
then checks that the release APK is not debuggable and lists no class of the test modules or of the debug-only guard switch
(apkanalyzer), and that the bundle holds no entry of the test modules. Prints one line; exits nonzero on any failure.
"""
import os
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SDK = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk"))
BUILD_TOOLS = os.environ.get("BUILD_TOOLS", os.path.join(SDK, "build-tools", "36.0.0"))
APKANALYZER = os.path.join(SDK, "cmdline-tools", "latest", "bin", "apkanalyzer")
RELEASE_APK = os.path.join(ROOT, "app/build/outputs/apk/release/app-release-unsigned.apk")
BUNDLE = os.path.join(ROOT, "app/build/outputs/bundle/release/app-release.aab")
ADVERSARY_APK = os.path.join(ROOT, "zt-adversary/build/outputs/apk/debug/zt-adversary-debug.apk")
CANARY_APK = os.path.join(ROOT, "zt-canary/build/outputs/apk/debug/zt-canary-debug.apk")
DEBUG_APK = os.path.join(ROOT, "app/build/outputs/apk/debug/app-debug.apk")
# Anything of the test modules or the debug-only switch in a shipped artifact is a leak.
FORBIDDEN = ("ztadversary", "ztcanary", "zt-adversary", "zt-canary", "GuardSwitch", "AliasListReceiver", "LayoutDumpReceiver", "ZT_PROBE")


def make(target):
    return subprocess.run(["make", "-s", "-C", ROOT, target], capture_output=True, text=True).returncode


def gradle_task(task):
    flags = os.environ.get("GNOMON_GRADLE_FLAGS", "").split()
    return subprocess.run([os.path.join(ROOT, "gradlew"), *flags, "-q", task], cwd=ROOT, capture_output=True, text=True,
                          env=dict(os.environ, JAVA_HOME=os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-21-openjdk-amd64"),
                                   ANDROID_HOME=SDK)).returncode


def zt_classes(apk):
    """Number of listed classes or entries that belong to the test modules or the debug switch, 0 when none."""
    out = subprocess.run([APKANALYZER, "dex", "packages", apk], capture_output=True, text=True)
    return sum(1 for line in out.stdout.splitlines() if any(f in line for f in FORBIDDEN)), out.returncode


def bundle_entries(path):
    with zipfile.ZipFile(path) as z:
        return sum(1 for n in z.namelist() if any(f in n for f in FORBIDDEN))


def debuggable(apk):
    out = subprocess.run([os.path.join(BUILD_TOOLS, "aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", apk],
                         capture_output=True, text=True).stdout
    return int("debuggable" in out)


def judge_leaks(found, rc):
    """Selftest hook: a positive count or a failed listing is a failure."""
    return found == 0 and rc == 0


def run():
    rc = {"debug": make("build-debug"), "release": make("build-release"), "bundle": make("build-bundle"),
          "adversary": gradle_task(":zt-adversary:assembleDebug"), "canary": gradle_task(":zt-canary:assembleDebug")}
    problems = [k for k, v in rc.items() if v != 0]
    leaks, lrc = (zt_classes(RELEASE_APK) if os.path.isfile(RELEASE_APK) else (1, 1))
    bundle_leaks = bundle_entries(BUNDLE) if os.path.isfile(BUNDLE) else 1
    dbg = debuggable(RELEASE_APK) if os.path.isfile(RELEASE_APK) else 1
    for apk in (ADVERSARY_APK, CANARY_APK):
        if not os.path.isfile(apk):
            problems.append("missing " + os.path.basename(apk))
    # Control: the analyzer must see a test-module class in the adversary's own APK, so a blind analyzer cannot pass.
    control, crc = zt_classes(ADVERSARY_APK) if os.path.isfile(ADVERSARY_APK) else (0, 1)
    control_ok = int(control > 0 and crc == 0)
    # Control: the debug APK must list the layout dump receiver, so the release listing is proved to see that class by name.
    dump_ok = int(os.path.isfile(DEBUG_APK) and "LayoutDumpReceiver" in subprocess.run(
        [APKANALYZER, "dex", "packages", DEBUG_APK], capture_output=True, text=True).stdout)
    total_leaks = leaks + bundle_leaks
    ok = not problems and judge_leaks(total_leaks, lrc) and dbg == 0 and control_ok == 1 and dump_ok == 1
    for p in problems:
        print("PROBLEM", p, file=sys.stderr)
    print("ZT_BUILD debug=%d release=%d bundle=%d adversary=%d canary=%d release_debuggable=%d zt_classes=%d analyzer_control=%d dump_control=%d"
          % (rc["debug"], rc["release"], rc["bundle"], rc["adversary"], rc["canary"], dbg, total_leaks, control_ok, dump_ok))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
