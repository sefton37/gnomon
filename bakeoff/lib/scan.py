"""Public-repo scan: the 653 leak and secret patterns over the tree and the whole history, plus a control.

The patterns are assembled from fragments so this file itself contains none of the words it hunts for.
The tree scan covers what `git add -A` would publish (tracked plus untracked-not-ignored); the history scan covers every
patch ever committed. A planted file proves the scan can fire.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = os.path.dirname(HERE)
W = ["cor" + "ellia", "tail" + "scale", "tat" + "ooine", "her" + "mes", "fre" + "ya", "soul[.]md", "[.]ts[.]" + "net",
     "100[.](91|89|70)[.]\\d+[.]\\d+", "192[.]168[.]", "/home/" + "kell" + "ogg", "kell" + "ogg", "bren" + "gel", "daugh" + "ter",
     "sef" + "ton(?!37/gnomon)"]
LEAK = re.compile("|".join(W), re.I)
EMAIL = re.compile(r"(?!noreply@)[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+[.][A-Za-z]{2,}")
SECRET = re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{20,}|github" + "_pat_|sk-[A-Za-z0-9_-]{20,}|xox[abp]-|"
                    r"AIza[0-9A-Za-z_-]{30,}|[0-9a-f]{32,}")
SECRET_KW = re.compile(r"(password|passwd|secret|token|api_?key)\w*\s*[:=]\s*\"[^\"$]{6,}\"", re.I)
# references to the private tree or the owner's conversation database, which no public file may make
DB = re.compile("|".join(["state" + r"\.db", "state" + "db(?!_)", r"\." + "her" + "mes", "gnomon/" + "private", "private/" + "profile", "PROFILE_" + "REVIEWED"]), re.I)


def files(root):
    out = subprocess.run(["git", "-C", root, "ls-files", "-co", "--exclude-standard", "-z"], capture_output=True).stdout.split(b"\0")
    return [f.decode() for f in out if f]


def tree_counts(root):
    leak = secret = db = 0
    for f in files(root):
        p = os.path.join(root, f)
        try:
            txt = open(p, "rb").read().decode("utf-8", "ignore")
        except OSError:
            continue
        if b"\0" in open(p, "rb").read(2048):
            continue
        if f != "LICENSE" and (LEAK.search(txt) or EMAIL.search(txt)):
            leak += 1
        if SECRET.search(txt) or SECRET_KW.search(txt):
            secret += 1
        if f.startswith("bakeoff/") or root != REPO:
            if DB.search(txt):
                db += 1
    return leak, secret, db


def history_counts(root):
    p = subprocess.run(["git", "-C", root, "log", "--all", "-p", "--format=", "--", ".", ":!LICENSE"], capture_output=True)
    lines = p.stdout.decode("utf-8", "ignore").splitlines()
    # Spec 676-A: the one git-generated line that carries a bare hash, a submodule pin (a public upstream commit), is not a secret.
    # Only a whole line of exactly that shape is dropped; a 40-hex run in any other form, or a 64-hex run, still counts.
    gitlink = re.compile(r"^[+-]?Subproject commit [0-9a-f]{40}$")
    leak = sum(1 for ln in lines if LEAK.search(ln) or EMAIL.search(ln))
    secret = sum(1 for ln in lines if not gitlink.match(ln) and (SECRET.search(ln) or SECRET_KW.search(ln)))
    return leak, secret


def control(report=None):
    """A throwaway repo with one planted leak word, one long hex run and one database reference: all must be flagged.
    Three more throwaway repos pin the gitlink rule of history_counts; their outcomes are written into `report` when one is given."""
    def repo(text):
        d = tempfile.mkdtemp(prefix="scan-ctl-")
        run = lambda *a: subprocess.run(["git", "-C", d, *a], capture_output=True, check=True)  # noqa: E731
        run("init", "-q")
        run("config", "user.email", "ctl" + chr(64) + "invalid.test")
        run("config", "user.name", "ctl")
        open(os.path.join(d, "planted.txt"), "w").write(text)
        run("add", "planted.txt")
        # plumbing, not `git commit`: a throwaway repo with no hooks to run
        tree = run("write-tree").stdout.decode().strip()
        commit = run("commit-tree", "-m", "plant", tree).stdout.decode().strip()
        run("update-ref", "HEAD", commit)
        return d

    h40 = "a1b2c3d4" * 5
    cases = {"gitlink_40_dropped": ("Subproject commit " + h40 + "\n", False), "other_form_40_counted": ("Subproject commit " + h40 + " extra\n", True),
             "gitlink_64_counted": ("Subproject commit " + h40 + "a1b2c3d4" * 3 + "\n", True)}
    d = repo("host is " + "cor" + "ellia" + " and key " + "a1b2c3d4" * 4 + " and file " + "state" + ".db\n")
    out = {}
    try:
        tl, ts, td = tree_counts(d)
        hl, hs = history_counts(d)
        for name, (text, counted) in cases.items():
            g = repo(text)
            try:
                out[name] = int((history_counts(g)[1] >= 1) == counted)
            finally:
                shutil.rmtree(g, ignore_errors=True)
    finally:
        shutil.rmtree(d, ignore_errors=True)
    if report is not None:
        report.update(out)
    return tl >= 1 and ts >= 1 and td >= 1 and hl >= 1 and hs >= 1 and all(out.values()) and len(out) == len(cases)


def main():
    tl, ts, td = tree_counts(REPO)
    hl, hs = history_counts(REPO)
    rep = {}
    ctl = control(rep)
    ok = (tl, ts, hl, hs, td) == (0, 0, 0, 0, 0) and ctl
    print("SCAN leak_tree=%d leak_history=%d secret_tree=%d secret_history=%d statedb_refs=%d control=%d" % (tl, hl, ts, hs, td, int(ctl)))
    print("SCAN-CTL gitlink_40_dropped=%d other_form_40_counted=%d gitlink_64_counted=%d" % (rep.get("gitlink_40_dropped", 0), rep.get("other_form_40_counted", 0), rep.get("gitlink_64_counted", 0)))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
