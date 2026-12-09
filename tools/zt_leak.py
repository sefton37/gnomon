"""Private-name scan for the public repository (spec 675, DOD-19).

    make zt-leak LEAK_RE='<pattern>'

The pattern comes from the LEAK_RE environment variable that make passes through from its command line; it is never stored in
the repository. An empty pattern prints NEED_LEAK_RE and exits 2. The scan covers the claimed paths: every tracked and
untracked file, and every line ever added to them (history and commit messages). The control writes a scratch file holding
a string the pattern must match and requires the scan to find it.
"""
import os
import re
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import zt_files as zf  # noqa: E402

# Strings the control may plant; pieces are joined at run time so this file does not hold them whole.
CANDIDATES = ["cor" + "ellia", "kell" + "ogg", "/home/" + "kell" + "ogg", "192." + "168." + "1.1", "ta" + "ilscale", "her" + "mes"]


def run():
    raw = os.environ.get("LEAK_RE", "")
    if not raw.strip():
        print("NEED_LEAK_RE")
        return 2
    try:
        rx = re.compile(raw)
    except re.error as e:
        print("BAD_LEAK_RE %s" % e)
        return 2
    files = zf.claimed_files()
    hits = []
    for rel in files:
        text = zf.read_text(os.path.join(zf.ROOT, rel))
        if text is None:
            continue
        for i, line in enumerate(text.splitlines(), 1):
            if rx.search(line):
                hits.append((rel, i))
    history = sum(1 for line in zf.history_lines() if rx.search(line))
    # Control: a planted scratch file the pattern must match.
    planted = next((c for c in CANDIDATES if rx.search(c)), None)
    control = 0
    if planted:
        with tempfile.TemporaryDirectory(prefix="gnomon-zt-leak.") as d:
            with open(os.path.join(d, "planted.txt"), "w", encoding="utf-8") as f:
                f.write("note: " + planted + "\n")
            control = len(zf.scan_tree(d, lambda line: bool(rx.search(line))))
    for rel, i in hits[:50]:
        print("HIT", rel, i, file=sys.stderr)
    print("ZT_LEAK files=%d tree_hits=%d history_hits=%d control_hits=%d" % (len(files), len(hits), history, control))
    return 0 if (not hits and history == 0 and control == 1) else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
