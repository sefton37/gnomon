"""Lint gate for the zero-trust work (spec 675, DOD-8).

    zt_lint.py run [--report PATH]      parse the lintDebug results; zero hits for the thirteen ids
    zt_lint.py control                  parse the committed fixture (one hit per id); must print hits=13

The thirteen ids are set to severity error in app/build.gradle.kts (this tool checks that too), so lintDebug itself fails
on a hit; the parse is the second, independent reading.
"""
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPORT = os.path.join(ROOT, "app/build/reports/lint-results-debug.xml")
FIXTURE = os.path.join(ROOT, "tools/zt_lint_fixture.txt")
GRADLE_FILE = os.path.join(ROOT, "app/build.gradle.kts")
IDS = ["ExportedService", "ExportedReceiver", "ExportedContentProvider", "DataExtractionRules", "FullBackupContent",
       "HardcodedDebugMode", "WorldReadableFiles", "WorldWriteableFiles", "UnsafeIntentLaunch", "MutableImplicitPendingIntent",
       "UnspecifiedImmutableFlag", "SetJavaScriptEnabled", "UnprotectedSMSBroadcastReceiver"]


def hits(path):
    """Number of issues in a lint XML report whose id is one of IDS."""
    root = ET.parse(path).getroot()
    return sum(1 for i in root.iter("issue") if i.attrib.get("id") in IDS)


def configured():
    """The ids missing from the error set in app/build.gradle.kts (empty means all thirteen are set)."""
    with open(GRADLE_FILE, encoding="utf-8") as f:
        text = f.read()
    blocks = re.findall(r"error \+= setOf\((.*?)\)", text, flags=re.S)
    have = set()
    for b in blocks:
        have.update(re.findall(r'"([A-Za-z]+)"', b))
    return [i for i in IDS if i not in have]


def control():
    n = hits(FIXTURE)
    print("ZT_LINT_CONTROL hits=%d" % n)
    return 0 if n == 13 else 1


def run(argv):
    report = argv[argv.index("--report") + 1] if "--report" in argv else REPORT
    if not os.path.isfile(report):
        print("NEED_LINT: run lintDebug first", file=sys.stderr)
        return 2
    missing = configured()
    n = hits(report)
    c = hits(FIXTURE)
    print("ZT_LINT ids=%d configured_error=%d hits=%d control_hits=%d" % (len(IDS), len(IDS) - len(missing), n, c))
    for m in missing:
        print("NOT_ERROR", m, file=sys.stderr)
    return 0 if (n == 0 and c == 13 and not missing) else 1


if __name__ == "__main__":
    if sys.argv[1:2] == ["run"]:
        sys.exit(run(sys.argv[2:]))
    sys.exit(control() if sys.argv[1:2] == ["control"] else 2)
