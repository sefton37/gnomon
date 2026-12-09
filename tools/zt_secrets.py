"""Secret scan for the public repository (spec 675, DOD-20).

    zt_secrets.py run

Looks in the claimed paths (tracked and untracked files, and every line ever added to them) for private-key blocks, common
token shapes, assignments of a literal password or token, and runs of 32 or more hex characters. It also refuses a keystore,
a backup file, a local.properties or an adb dump anywhere among the claimed files, so the throwaway signing key and adb output
stay outside the repository. The control plants one of each shape in a scratch directory and requires every one to be found.
Fixtures that need nonce-like text build it at run time, so none is written here either.
"""
import os
import re
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import zt_files as zf  # noqa: E402

SHAPES = [
    ("private_key", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("github_token", re.compile(r"\bgh[pousr]_[A-Za-z0-9]{30,}")),
    ("slack_token", re.compile(r"\bxox[abprs]-[A-Za-z0-9-]{10,}")),
    ("aws_key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
    ("secret_key", re.compile(r"\bsk-[A-Za-z0-9]{24,}")),
    ("literal_credential", re.compile(r"(?i)\b(?:password|passwd|secret|api[_-]?key|token)\b\s*[:=]\s*[\"'][^\"'\s]{8,}[\"']")),
    ("hex_run", re.compile(r"(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}(?![0-9A-Fa-f])")),
]
FORBIDDEN_FILES = re.compile(r"(?i)(?:\.jks|\.keystore|\.p12|\.pfx|\.ab|local\.properties|\.hprof|bugreport[^/]*\.zip)$")


# A submodule pointer in a diff is a public commit id, not a secret; only that exact line shape is waved through.
GITLINK = re.compile(r"Subproject commit [0-9a-f]{40}(?:-dirty)?")


def line_hits(line):
    if GITLINK.fullmatch(line.strip()):
        return []
    return [name for name, rx in SHAPES if rx.search(line)]


def planted_lines():
    """One line per shape, built from pieces at run time."""
    return {
        "private_key": "-----BEGIN " + "RSA PRIVATE KEY-----",
        "github_token": "gh" + "p_" + "A" * 36,
        "slack_token": "xo" + "xb-" + "1234567890-abcdefghij",
        "aws_key": "AK" + "IA" + "ABCDEFGHIJKLMNOP",
        "secret_key": "s" + "k-" + "a" * 30,
        "literal_credential": 'pass' + 'word = "' + "hunter" + '22222"',
        "hex_run": "".join("0123456789abcdef"[i % 16] for i in range(40)),
    }


def run():
    files = zf.claimed_files()
    hits = []
    for rel in files:
        if FORBIDDEN_FILES.search(rel):
            hits.append((rel, 0, "forbidden file"))
            continue
        text = zf.read_text(os.path.join(zf.ROOT, rel))
        if text is None:
            continue
        for i, line in enumerate(text.splitlines(), 1):
            for name in line_hits(line):
                hits.append((rel, i, name))
    history = sum(1 for line in zf.history_lines() if line_hits(line))
    planted = planted_lines()
    control = 0
    with tempfile.TemporaryDirectory(prefix="gnomon-zt-secrets.") as d:
        for name, text in planted.items():
            with open(os.path.join(d, name + ".txt"), "w", encoding="utf-8") as f:
                f.write(text + "\n")
        found = zf.scan_tree(d, lambda line: bool(line_hits(line)))
        control = len({os.path.basename(p) for p, _, _ in found})
    for rel, i, what in hits[:50]:
        print("HIT", rel, i, what, file=sys.stderr)
    print("ZT_SECRETS files=%d tree_hits=%d history_hits=%d planted=%d found=%d"
          % (len(files), len(hits), history, len(planted), control))
    return 0 if (not hits and history == 0 and control == len(planted)) else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
