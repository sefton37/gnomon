"""Public-repo scan over guard/ and bakeoff/guard/: the 653 leak and secret patterns over the tree and the history, plus
corpus hygiene, with a planted control.

The patterns are the bake-off scanner's (bakeoff/lib/scan.py, read here and never edited), so this file holds none of the
words they hunt for. Hygiene runs over every generated corpus message: reserved domains only, fictional numbers, no email,
no device serial.

Output: GUARD_SCAN tree=<n> history=<n> hygiene=<n> control=<0|1>
"""
import importlib.util
import os
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCOPE = ["guard", "bakeoff/guard"]


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


scan = load(os.path.join(ROOT, "bakeoff", "lib", "scan.py"), "bakeoff_scan_shared")


def tracked(root):
    out = subprocess.run(["git", "-C", root, "ls-files", "-co", "--exclude-standard", "-z", "--", *SCOPE], capture_output=True).stdout.split(b"\0")
    return [f.decode() for f in out if f]


def tree_count(root):
    n = 0
    for f in tracked(root):
        p = os.path.join(root, f)
        try:
            raw = open(p, "rb").read()
        except OSError:
            continue
        if b"\0" in raw[:2048]:
            continue
        txt = raw.decode("utf-8", "ignore")
        if scan.LEAK.search(txt) or scan.EMAIL.search(txt) or scan.SECRET.search(txt) or scan.SECRET_KW.search(txt) or scan.DB.search(txt):
            n += 1
    return n


def history_count(root):
    p = subprocess.run(["git", "-C", root, "log", "--all", "-p", "--format=", "--", *SCOPE], capture_output=True)
    lines = p.stdout.decode("utf-8", "ignore").splitlines()
    return sum(1 for ln in lines if scan.LEAK.search(ln) or scan.EMAIL.search(ln) or scan.SECRET.search(ln) or scan.SECRET_KW.search(ln))


def hygiene_count():
    sys.path.insert(0, os.path.join(ROOT, "bakeoff", "guard"))
    from lib import corpus
    rows = corpus.build("dev") + corpus.build("test")
    return len(corpus.hygiene_problems(rows))


def control():
    """A throwaway repo whose guard folder holds a planted leak word, a long hex run and a bad corpus row: all must be counted."""
    d = tempfile.mkdtemp(prefix="guard-scan-ctl-")
    # explicit identity: commit-tree fails (exit 128) where no git identity is configured, e.g. the DoD runner and CI
    run = lambda *a: subprocess.run(["git", "-C", d, "-c", "user.name=guard-scan", "-c", "user.email=guard-scan@invalid", *a], capture_output=True, check=True)  # noqa: E731
    try:
        run("init", "-q")
        os.makedirs(os.path.join(d, "guard"))
        with open(os.path.join(d, "guard", "planted.txt"), "w") as fh:
            fh.write("host " + "cor" + "ellia" + " key " + "a1b2c3d4" * 4 + "\n")
        run("add", "-A")
        tree = run("write-tree").stdout.decode().strip()
        commit = run("commit-tree", "-m", "plant", tree).stdout.decode().strip()   # plumbing: no hooks in a throwaway repo
        run("update-ref", "HEAD", commit)
        sys.path.insert(0, os.path.join(ROOT, "bakeoff", "guard"))
        from lib import corpus
        bad = [{"id": "x", "text": "visit https://paypal.com/login or mail a" + chr(64) + "real-company.com", "title": None}]
        return tree_count(d) >= 1 and history_count(d) >= 1 and len(corpus.hygiene_problems(bad)) == 1
    finally:
        shutil.rmtree(d, ignore_errors=True)


def main():
    t, h, y, c = tree_count(ROOT), history_count(ROOT), hygiene_count(), control()
    print("GUARD_SCAN tree=%d history=%d hygiene=%d control=%d" % (t, h, y, int(c)))
    return 0 if (t, h, y) == (0, 0, 0) and c else 1


if __name__ == "__main__":
    sys.exit(main())
