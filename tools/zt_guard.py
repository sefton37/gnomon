"""The one door every emulator tool of the zero-trust checks goes through (spec 675, DOD-22).

    zt_guard.py check      prints ZT_GUARD accepted=<n> refused=<n> makefile_unguarded=<n>
    zt_guard.py serial     prints the only serial the zero-trust tools may address

Only the emulator serial named below is accepted. An empty serial, a hardware-looking serial, another emulator port and a
wireless host:port serial are all refused. The check calls the guard with no adb at all, then reads the Makefile for any
zt target that calls adb without it. Gradle and adb are never started here.
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EMULATOR_SERIAL = "emulator-5580"
ADB_BIN = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk")), "platform-tools", "adb")


class GuardRefusal(Exception):
    """Raised for any adb target that is not the one emulator."""


def check_serial(serial):
    """Returns the serial when it is exactly the emulator; raises GuardRefusal for everything else."""
    if serial is None or serial.strip() == "":
        raise GuardRefusal("no serial given")
    if serial != EMULATOR_SERIAL:
        raise GuardRefusal("refusing serial %r: only %s is allowed" % (serial, EMULATOR_SERIAL))
    return serial


def adb(*args, serial=EMULATOR_SERIAL, check=True, timeout=120, binary=False):
    """Run adb against the one emulator. Every zero-trust tool uses this and nothing else."""
    check_serial(serial)
    p = subprocess.run([ADB_BIN, "-s", serial, *args], capture_output=True, timeout=timeout)
    if check and p.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (" ".join(args), p.stderr.decode(errors="replace")))
    return p.stdout if binary else p.stdout.decode(errors="replace")


def unguarded_targets(makefile_text):
    """Names of zt-* targets whose recipe calls adb directly instead of going through a zt tool."""
    bad = []
    target = None
    for line in makefile_text.splitlines():
        m = re.match(r"^(zt-[A-Za-z0-9_-]+):", line)
        if m:
            target = m.group(1)
            continue
        if line and not line.startswith(("\t", " ")):
            target = None
            continue
        if not target:
            continue
        if re.search(r"(^|[\s/])adb(\s|$)", line.lstrip("\t @")) or "platform-tools/adb" in line:
            bad.append(target)
    return sorted(set(bad))


def run_check():
    accepted = refused = 0
    try:
        check_serial(EMULATOR_SERIAL)
        accepted += 1
    except GuardRefusal:
        pass
    for bad in ("", "emulator-5554", "0123456789ABCDEF", "pixel-phone.example:5555"):
        try:
            check_serial(bad)
        except GuardRefusal:
            refused += 1
    with open(os.path.join(ROOT, "Makefile"), encoding="utf-8") as f:
        unguarded = unguarded_targets(f.read())
    # Control: a recipe that does call adb directly must be found by the same reader.
    planted = "zt-planted:\n\t@adb -s x shell true\n"
    control_ok = unguarded_targets(planted) == ["zt-planted"]
    print("ZT_GUARD accepted=%d refused=%d makefile_unguarded=%d control_ok=%d" % (accepted, refused, len(unguarded), int(control_ok)))
    for name in unguarded:
        print("UNGUARDED", name, file=sys.stderr)
    return 0 if (accepted == 1 and refused == 4 and not unguarded and control_ok) else 1


def main(argv):
    if argv and argv[0] == "serial":
        print(EMULATOR_SERIAL)
        return 0
    if argv and argv[0] == "check":
        return run_check()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
