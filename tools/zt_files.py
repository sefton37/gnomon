"""Shared file and history walk for the leak and secret scans (spec 675, DOD-19 and DOD-20).

Both scans cover the claimed paths only (tools/zt_scope.py CLAIMS): every tracked and untracked file there, and every line
ever added there in the git history, including commit messages. Every git call carries the claimed pathspec.
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))
from zt_scope import CLAIMS  # noqa: E402


def claimed_files():
    """Relative paths of every tracked or untracked (not ignored) file inside the claimed paths."""
    out = subprocess.run(["git", "-C", ROOT, "ls-files", "--cached", "--others", "--exclude-standard", "--", *CLAIMS],
                         capture_output=True, text=True)
    return sorted(set(x for x in out.stdout.splitlines() if x))


def read_text(path):
    """The text of [path], or None for a file that holds NUL bytes (binary) or cannot be read."""
    try:
        with open(path, "rb") as f:
            raw = f.read()
    except OSError:
        return None
    if b"\0" in raw:
        return None
    return raw.decode("utf-8", errors="replace")


def history_lines():
    """Every line added in the history of the claimed paths (all refs), with commit messages."""
    p = subprocess.run(["git", "-C", ROOT, "log", "--all", "-p", "--format=%B", "--", *CLAIMS], capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("+++") or line.startswith("---"):
            continue
        yield line[1:] if line.startswith("+") else line


def scan_tree(base, scan_line):
    """Hits from [scan_line] over every text file under directory [base]: a list of (relative path, line number, text)."""
    hits = []
    for d, _dirs, names in os.walk(base):
        for n in names:
            full = os.path.join(d, n)
            text = read_text(full)
            if text is None:
                continue
            for i, line in enumerate(text.splitlines(), 1):
                if scan_line(line):
                    hits.append((os.path.relpath(full, base), i, line))
    return hits
