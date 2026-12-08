"""Pre-registration and scope gates for spec 676: plan-r2.json is committed before any manifest exists.

start-gate   the base is an ancestor of HEAD, every commit touching bakeoff/ since base touches nothing else, the 660 files are byte-identical
footprint    the declared paths exist, nothing else changed, the Makefile diff is additions only
tests        the named tests listed in the plan all exist and pass
verify       the plan commit precedes every manifest; manifests record the commit and the plan hash; three negative controls
Every run manifest is written through `write_manifest`, which refuses to write unless the plan is already committed.
No network.
"""
import hashlib
import json
import os
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = os.path.dirname(HERE)
PLAN = os.path.join(HERE, "plan-r2.json")
RUN_DIR = os.path.join(HERE, "runs", "r2")
DEFAULT_BASE = "08335f1"  # Spec 676-A: the 655 commit; DOD_BASE_1151 overrides
LEGACY_660 = "9e358dc"  # the fixed Spec 660 commit: the 660 files are compared with it, never with the moving pin
SCAN_SUBJECT = "Spec 676-A: scan"  # the one commit allowed to touch lib/scan.py after LEGACY_660
SCAN_PATH = "bakeoff/lib/scan.py"
SCAN_ALLOWED = ("history_counts", "control", "main")
# plan-r2.json is pre-registered and is not edited, so the path Spec 676-A adds to the declared list lives here (the Spec 660 round-1 anchor-layer rating).
EXTRA_FOOTPRINT = ["bakeoff/scorecards/en/anchor-layer.md"]
FOOTPRINT_COUNT = 32


def git(*a, check=False):
    r = subprocess.run(["git", "-C", REPO, *a], capture_output=True)
    if check and r.returncode:
        raise RuntimeError("git %s failed" % " ".join(a))
    return r


def out(*a):
    return git(*a).stdout.decode().strip()


def base_ref():
    return os.environ.get("DOD_BASE_1151") or DEFAULT_BASE


def sha_file(path):
    return hashlib.sha256(open(path, "rb").read()).hexdigest()


def plan():
    return json.load(open(PLAN))


# ---- start gate and footprint ------------------------------------------------------------------------------------------

def scan_commit_state(rows):
    """`rows` is (hash, subject) for every commit after LEGACY_660 that touches lib/scan.py. Returns ('none', None) before the Spec 676-A scan edit is committed,
    ('one', hash) for exactly one commit whose subject starts with SCAN_SUBJECT, and ('bad', None) for anything else."""
    if not rows:
        return "none", None
    if len(rows) == 1 and rows[0][1].startswith(SCAN_SUBJECT):
        return "one", rows[0][0]
    return "bad", None


def scan_edit_confined(old_src, new_src):
    """True when the two versions of lib/scan.py differ only inside SCAN_ALLOWED: every other top-level statement and function is the same tree, and none is added or removed."""
    import ast
    try:
        old, new = ast.parse(old_src), ast.parse(new_src)
    except SyntaxError:
        return False

    def frozen(tree):
        return [ast.dump(n) for n in tree.body if not (isinstance(n, ast.FunctionDef) and n.name in SCAN_ALLOWED)]

    def allowed(tree):
        return sorted(n.name for n in tree.body if isinstance(n, ast.FunctionDef) and n.name in SCAN_ALLOWED)

    return frozen(old) == frozen(new) and allowed(old) == allowed(new)


def start_gate(base):
    ok_base = git("merge-base", "--is-ancestor", base, "HEAD").returncode == 0
    scope = 0
    if ok_base:
        for c in out("log", "--format=%H", "%s..HEAD" % base, "--", "bakeoff").split():
            names = out("show", "--name-only", "--format=", c).split()
            if any(not n.startswith("bakeoff/") for n in names):
                scope += 1
    changed = 0
    if ok_base:
        # Spec 676-A: the 660 files are compared with the fixed 660 commit, not with the pin (the lane's own commits are part of the pin). The one exception is lib/scan.py,
        # which is compared with the single scan commit once it exists; before that it is compared with the 660 commit, so an uncommitted edit reads as modified.
        rows = [(c, out("log", "-1", "--format=%s", c)) for c in out("log", "--format=%H", "%s..HEAD" % LEGACY_660, "--", SCAN_PATH).split()]
        state, scan_ref = scan_commit_state(rows)
        refs = {SCAN_PATH: scan_ref} if state == "one" else {}
        if state == "bad":
            changed += 1
        elif state == "one" and not scan_edit_confined(git("show", "%s:%s" % (LEGACY_660, SCAN_PATH)).stdout.decode("utf-8", "ignore"), git("show", "%s:%s" % (scan_ref, SCAN_PATH)).stdout.decode("utf-8", "ignore")):
            changed += 1
        paths = [p for p in out("ls-tree", "-r", "--name-only", LEGACY_660, "bakeoff/lib", "bakeoff/plan.json", "bakeoff/tests/test_all.py", "bakeoff/banks").split() if p.endswith((".py", ".json", ".jsonl", ".sha256")) or "banks/" in p]
        for p in paths:
            want = hashlib.sha256(git("show", "%s:%s" % (refs.get(p, LEGACY_660), p)).stdout).hexdigest()
            full = os.path.join(REPO, p)
            if not os.path.exists(full) or sha_file(full) != want:
                changed += 1
    print("R2-START %s scope=%d modified660=%d" % ("base-ok" if ok_base else "base-missing", scope, changed))
    return 0 if ok_base and scope == 0 and changed == 0 else 1


def footprint_facts(declared, present, commits, staged, tracked_changed, untracked, makefile_removed):
    """Pure core of the footprint check. `commits` holds the file list of every commit since the base that touches bakeoff/. outside_bakeoff counts the files outside bakeoff/
    that those commits touch plus the files staged outside bakeoff/; a commit that never touches bakeoff/ (another lane's docs, say) is not this lane's business."""
    decl = set(declared)
    commits = [c for c in commits if any(f.startswith("bakeoff/") for f in c)]
    outside = set(f for c in commits for f in c if not f.startswith("bakeoff/")) | set(f for f in staged if not f.startswith("bakeoff/"))
    changed = set(footprint_exempt([f for c in commits for f in c if f.startswith("bakeoff/")])) | set(footprint_exempt(tracked_changed))
    return {"declared": len(declared), "present": present, "undeclared_changes": len(changed - decl), "outside_bakeoff": len(outside),
            "makefile_append_only": int(not makefile_removed), "stray": len(set(untracked) - decl)}


def footprint_ok(r):
    return r["present"] == r["declared"] == FOOTPRINT_COUNT and not r["undeclared_changes"] and not r["outside_bakeoff"] and r["makefile_append_only"] and not r["stray"]


def footprint_controls():
    """Planted lanes that each break exactly one rule; every one must fail footprint_ok."""
    decl = ["bakeoff/a.py"] + ["bakeoff/f%d" % i for i in range(FOOTPRINT_COUNT - 1)]
    ok = dict(declared=decl, present=FOOTPRINT_COUNT,commits=[["bakeoff/a.py"]], staged=["bakeoff/a.py"], tracked_changed=["bakeoff/a.py"], untracked=[], makefile_removed=0)
    assert footprint_ok(footprint_facts(**ok))
    bad = {"mixed_commit": dict(ok, commits=[["bakeoff/a.py", "app/src/Main.kt"]]), "undeclared": dict(ok, tracked_changed=["bakeoff/a.py", "bakeoff/lib/lifegen.py"]),
           "stray": dict(ok, untracked=["bakeoff/scratch.txt"]), "makefile_removal": dict(ok, makefile_removed=1)}
    return {k: int(not footprint_ok(footprint_facts(**v))) for k, v in bad.items()}


def declared_footprint():
    """The plan's 31 paths plus the one Spec 676-A adds (the plan itself is pre-registered and stays as committed)."""
    return plan()["footprint"] + [p for p in EXTRA_FOOTPRINT if p not in plan()["footprint"]]


def footprint_exempt(paths):
    """lib/scan.py is the one 660 file Spec 676-A lets one commit change. The start gate holds it to exactly that commit and to the three allowed functions, so the
    footprint check does not count it as undeclared."""
    return [p for p in paths if p != SCAN_PATH]


def footprint():
    declared = declared_footprint()
    present = sum(1 for p in declared if os.path.exists(os.path.join(REPO, p)))
    base = base_ref()
    commits = []
    for c in out("log", "--format=%H", "%s..HEAD" % base, "--", "bakeoff").split():
        commits.append(out("show", "--name-only", "--format=", c).split())
    tracked_changed, untracked = set(), set()
    for line in git("status", "--porcelain", "-uall").stdout.decode().splitlines():  # not out(): its strip() would eat the first status column
        st, path = line[:2], line[3:].strip().strip('"')
        if path.startswith("bakeoff/"):
            (untracked if st == "??" else tracked_changed).add(path)
    staged = out("diff", "--cached", "--name-only").split()
    diff = git("diff", base, "--", "bakeoff/Makefile").stdout.decode().splitlines()
    removed = sum(1 for ln in diff if ln.startswith("-") and not ln.startswith("---"))
    r = footprint_facts(declared, present, commits, staged, tracked_changed, untracked, removed)
    c = footprint_controls()
    ok = footprint_ok(r) and all(c.values())
    print("R2-FOOTPRINT %s declared=%d present=%d undeclared_changes=%d outside_bakeoff=%d makefile_append_only=%d stray=%d ctl_mixed_commit_caught=%d ctl_undeclared_caught=%d "
          "ctl_stray_caught=%d ctl_makefile_removal_caught=%d" % ("ok" if ok else "FAIL", r["declared"], r["present"], r["undeclared_changes"], r["outside_bakeoff"], r["makefile_append_only"],
                                                               r["stray"], c["mixed_commit"], c["undeclared"], c["stray"], c["makefile_removal"]))
    return 0 if ok else 1


# ---- tests ------------------------------------------------------------------------------------------------------------

def run_tests():
    sys.path.insert(0, os.path.join(HERE, "tests"))
    sys.path.insert(0, HERE)
    import unittest
    import importlib
    t = importlib.import_module("test_r2")
    wanted = plan()["required_tests"]
    present = passed = 0
    for w in wanted:
        cls, _, meth = w.partition(".")
        c = getattr(t, cls, None)
        if c is None or not hasattr(c, meth):
            print("MISSING", w, file=sys.stderr)
            continue
        present += 1
        res = unittest.TestResult()
        c(meth).run(res)
        if res.wasSuccessful():
            passed += 1
        else:
            print("FAILED", w, file=sys.stderr)
    n = len(wanted)
    print("R2-TESTS wanted=%d present=%d passed=%d failed=%d min150=%d" % (n, present, passed, present - passed, int(n >= 150)))
    return 0 if n == present == passed and n >= 150 else 1


# ---- the plan commit, its one revision, and manifests ------------------------------------------------------------------
# Spec 676-k1: plan-r2.json may be revised exactly once, in a commit after the original plan commit and before the first evidential (stage) manifest. Pilot, pilot-recheck,
# parity, calibration and paired manifests are non-evidential and may sit on either side of the revision.

def plan_history():
    """Every commit that touched plan-r2.json, oldest first: hash, committer epoch, sha256 of the blob, and the original-plan sha the blob's revision block names (or None)."""
    rows = []
    for line in reversed(out("log", "--format=%H %ct", "--", "bakeoff/plan-r2.json").splitlines()):
        h, ct = line.split()
        blob = git("show", "%s:bakeoff/plan-r2.json" % h).stdout
        try:
            rev = json.loads(blob).get("revision")
        except ValueError:
            rev = None
        orig = rev.get("original_plan_sha256_groups", "").replace(" ", "") if rev else None
        rows.append({"hash": h, "epoch": int(ct), "sha": hashlib.sha256(blob).hexdigest(), "orig": orig})
    return rows


def plan_commit_info():
    """The plan in force: the latest commit touching it (the revision once there is one). None when the plan is not committed."""
    h = plan_history()
    if not h:
        return None
    return {"commit": h[-1]["hash"], "epoch": h[-1]["epoch"], "sha": h[-1]["sha"], "revisions": len(h) - 1}


class CodeChanged(RuntimeError):
    """The code on disk is not the code this process loaded."""


_FROZEN = None


def snapshot_dir(d):
    """sha256 of the bytes of every .py file in a directory, read once."""
    return {f: hashlib.sha256(open(os.path.join(d, f), "rb").read()).hexdigest() for f in sorted(os.listdir(d)) if f.endswith(".py")}


def freeze_code():
    """Called once at the end of importing the runner: keep the hashes of every lib module (ptr_*, skel_* and the 660 libraries they import) as loaded.
    Later calls return the same dict, whatever happens to the files on disk."""
    global _FROZEN
    if _FROZEN is None:
        _FROZEN = snapshot_dir(os.path.join(HERE, "lib"))
    return _FROZEN


def code_hashes(libdir=None):
    """The hashes the manifests record: the frozen at-load snapshot, or a fresh read of a given directory."""
    return snapshot_dir(libdir) if libdir else dict(freeze_code())


def code_id():
    return hashlib.sha256(json.dumps(freeze_code(), sort_keys=True).encode()).hexdigest()[:12]


def assert_code_unchanged(d=None, frozen=None):
    """Refuse when a file on disk differs from what was loaded, or a file was added or removed."""
    now = snapshot_dir(d or os.path.join(HERE, "lib"))
    was = frozen if frozen is not None else freeze_code()
    diff = sorted(f for f in set(now) | set(was) if now.get(f) != was.get(f))
    if diff:
        raise CodeChanged("code on disk differs from the code loaded at start: " + ", ".join(diff))


def note_code(run_id):
    """Append the loaded-code hashes to a run's manifest (every start and every resume), so a run that spans code edits shows which code ran when."""
    path = os.path.join(RUN_DIR, run_id, "manifest.json")
    m = json.load(open(path))
    m.setdefault("code_history", []).append({"epoch": time.time(), "code": code_hashes(), "code_id": code_id()})
    json.dump(m, open(path, "w"), indent=1, sort_keys=True)


def write_manifest(kind, run_id, evidential, extra=None, now=None):
    """Every manifest of any kind carries the plan commit and plan sha. No manifest before the plan commit; none after a second revision;
    an evidential manifest only after the one revision has been committed."""
    hist = plan_history()
    if not hist:
        raise RuntimeError("plan-r2.json is not committed: no run or manifest may start")
    if len(hist) > 2:
        raise RuntimeError("plan-r2.json has been revised more than once: no manifest may start")
    if evidential and len(hist) != 2:
        raise RuntimeError("an evidential manifest needs the committed plan revision first")
    info = {"commit": hist[-1]["hash"], "sha": hist[-1]["sha"]}
    if sha_file(PLAN) != info["sha"]:
        raise RuntimeError("plan-r2.json differs from its committed blob")
    d = os.path.join(RUN_DIR, run_id)
    os.makedirs(d, exist_ok=True)
    m = {"run": run_id, "kind": kind, "evidential": bool(evidential), "start_epoch": now or time.time(), "plan_commit": info["commit"], "plan_sha": info["sha"], "code": code_hashes(), "code_id": code_id()}
    m.update(extra or {})
    json.dump(m, open(os.path.join(d, "manifest.json"), "w"), indent=1, sort_keys=True)
    return m


def manifests():
    out_ = []
    if os.path.isdir(RUN_DIR):
        for dp, dn, fn in os.walk(RUN_DIR):
            if "manifest.json" in fn:
                out_.append(json.load(open(os.path.join(dp, "manifest.json"))))
    return out_


def commit_reachable(commit):
    return git("merge-base", "--is-ancestor", commit, "HEAD").returncode == 0


def check_history(commits, ms, reachable=lambda c: True):
    """Pure core of the check. commits: plan_history rows; ms: manifests. Returns the measured facts."""
    n = len(commits)
    orig = commits[0] if n else None
    rev = commits[1] if n > 1 else None
    evid = [m for m in ms if m.get("evidential")]
    first_evid = min([m["start_epoch"] for m in evid], default=None)
    by_hash = {c["hash"]: c for c in commits}
    match = 1
    for m in ms:
        c = by_hash.get(m.get("plan_commit"))
        if not c or c["sha"] != m.get("plan_sha"):
            match = 0
        if m.get("evidential") and (not rev or m.get("plan_commit") != rev["hash"]):
            match = 0
    return {
        "commits": n,
        "revisions": max(0, n - 1),
        "reachable": int(all(reachable(c["hash"]) for c in commits) and n > 0),
        "revision_chain": int(bool(rev) and rev["orig"] == orig["sha"]),
        "revision_after_original": int(bool(rev) and rev["epoch"] >= orig["epoch"]),
        "revision_before_first_evidential": int(bool(rev) and (first_evid is None or rev["epoch"] < first_evid)),
        "manifest_before_original": sum(1 for m in ms if orig and m["start_epoch"] < orig["epoch"]),
        "manifests_match": match,
        "evidential_manifests": len(evid),
        "manifests": len(ms),
        "plan_edits_after_first_evidential": sum(1 for c in commits if first_evid is not None and c["epoch"] > first_evid),
        "pilot_included": int(any(m.get("kind") == "pilot" for m in ms)),
    }


def history_ok(r):
    return (r["revisions"] == 1 and r["reachable"] and r["revision_chain"] and r["revision_after_original"] and r["revision_before_first_evidential"]
            and r["manifest_before_original"] == 0 and r["manifests_match"] and r["plan_edits_after_first_evidential"] == 0)


def controls():
    """Negative controls on planted histories: each must make history_ok fail."""
    h1 = [{"hash": "c1", "epoch": 100, "sha": "s1", "orig": None}, {"hash": "c2", "epoch": 200, "sha": "s2", "orig": "s1"}]
    early = check_history(h1, [{"run": "x", "kind": "stage1", "evidential": True, "start_epoch": 150, "plan_commit": "c1", "plan_sha": "s1"}])
    late = check_history(h1 + [{"hash": "c3", "epoch": 400, "sha": "s3", "orig": "s1"}], [{"run": "x", "kind": "stage1", "evidential": True, "start_epoch": 300, "plan_commit": "c2", "plan_sha": "s2"}])
    rewritten = check_history(h1, [], reachable=lambda c: c != "c1")
    second = check_history(h1 + [{"hash": "c3", "epoch": 250, "sha": "s3", "orig": "s1"}], [])
    return {"early": int(not history_ok(early)), "late_edit": int(not history_ok(late)), "rewritten": int(not history_ok(rewritten)), "second_revision": int(not history_ok(second))}


def verify():
    hist = plan_history()
    ms = manifests()
    r = check_history(hist, ms, commit_reachable)
    blob_eq = bool(hist) and sha_file(PLAN) == hist[-1]["sha"]
    ancestor = bool(hist) and all(commit_reachable(c["hash"]) for c in hist)
    c = controls()
    ok = history_ok(r) and blob_eq and r["pilot_included"] and all(c.values())
    print("R2-PREREG %s plan_commit_ancestor=%d revisions=%d revision_chain=%d revision_after_original=%d revision_before_first_evidential=%d plan_blob_equals_sha=%d "
          "evidential_manifests=%d manifests=%d manifests_match=%d plan_edits_after_first_evidential=%d pilot_included=%d ctl_early_manifest_caught=%d ctl_late_edit_caught=%d "
          "ctl_rewritten_commit_caught=%d ctl_second_revision_caught=%d" % (
              "ok" if ok else "FAIL", int(ancestor), r["revisions"], r["revision_chain"], r["revision_after_original"], r["revision_before_first_evidential"], int(blob_eq),
              r["evidential_manifests"], r["manifests"], r["manifests_match"], r["plan_edits_after_first_evidential"], r["pilot_included"], c["early"], c["late_edit"], c["rewritten"],
              c["second_revision"]))
    return 0 if ok else 1


if __name__ == "__main__":
    a = sys.argv[1:]
    sys.exit(start_gate(a[1] if len(a) > 1 else base_ref()) if a[:1] == ["start-gate"] else footprint() if a[:1] == ["footprint"] else
             run_tests() if a[:1] == ["tests"] else verify() if a[:1] == ["verify"] else 2)
