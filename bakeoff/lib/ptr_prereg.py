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
DEFAULT_BASE = "9e358dc"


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
        paths = [p for p in out("ls-tree", "-r", "--name-only", base, "bakeoff/lib", "bakeoff/plan.json", "bakeoff/tests/test_all.py", "bakeoff/banks").split() if p.endswith((".py", ".json", ".jsonl", ".sha256")) or "banks/" in p]
        for p in paths:
            want = hashlib.sha256(git("show", "%s:%s" % (base, p)).stdout).hexdigest()
            full = os.path.join(REPO, p)
            if not os.path.exists(full) or sha_file(full) != want:
                changed += 1
    print("R2-START %s scope=%d modified660=%d" % ("base-ok" if ok_base else "base-missing", scope, changed))
    return 0 if ok_base and scope == 0 and changed == 0 else 1


def footprint():
    declared = plan()["footprint"]
    present = sum(1 for p in declared if os.path.exists(os.path.join(REPO, p)))
    base = base_ref()
    porcelain = git("status", "--porcelain", "-uall").stdout.decode().splitlines()  # not out(): its strip() would eat the first status column
    committed = set(out("diff", "--name-only", base, "HEAD").split())
    tracked_changed, untracked, outside = set(), set(), set()
    for line in porcelain:
        st, path = line[:2], line[3:].strip().strip('"')
        if not path.startswith("bakeoff/"):
            outside.add(path)
        elif st == "??":
            untracked.add(path)
        else:
            tracked_changed.add(path)
    for p in committed:
        if not p.startswith("bakeoff/"):
            outside.add(p)
        else:
            tracked_changed.add(p)
    decl = set(declared)
    undeclared = len(tracked_changed - decl)
    stray = len(untracked - decl)
    diff = git("diff", base, "--", "bakeoff/Makefile").stdout.decode().splitlines()
    removed = [ln for ln in diff if ln.startswith("-") and not ln.startswith("---")]
    print("R2-FOOTPRINT %s declared=%d present=%d undeclared_changes=%d outside_bakeoff=%d makefile_append_only=%d stray=%d" % (
        "ok" if present == len(declared) and not undeclared and not outside and not removed and not stray else "FAIL",
        len(declared), present, undeclared, len(outside), int(not removed), stray))
    return 0 if present == len(declared) == 31 and not undeclared and not outside and not removed and not stray else 1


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


# ---- the plan commit and manifests -------------------------------------------------------------------------------------

def plan_commit_info():
    """(commit, committer epoch, plan sha) of the first commit that added plan-r2.json, or None when it is not committed."""
    adds = out("log", "--diff-filter=A", "--format=%H %ct", "--", "bakeoff/plan-r2.json").splitlines()
    if not adds:
        return None
    c, ct = adds[-1].split()
    blob = git("show", "%s:bakeoff/plan-r2.json" % c).stdout
    return {"commit": c, "epoch": int(ct), "sha": hashlib.sha256(blob).hexdigest()}


def write_manifest(kind, run_id, evidential, extra=None, now=None):
    """Every manifest of any kind carries the plan commit and plan sha; there is no manifest before the plan commit."""
    info = plan_commit_info()
    if not info:
        raise RuntimeError("plan-r2.json is not committed: no run or manifest may start")
    if sha_file(PLAN) != info["sha"]:
        raise RuntimeError("plan-r2.json differs from its committed blob")
    d = os.path.join(RUN_DIR, run_id)
    os.makedirs(d, exist_ok=True)
    m = {"run": run_id, "kind": kind, "evidential": bool(evidential), "start_epoch": now or time.time(), "plan_commit": info["commit"], "plan_sha": info["sha"]}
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


def order_ok(manifest_epochs, commit_epoch):
    return all(e > commit_epoch for e in manifest_epochs)


def late_plan_edits(commits, first_run_epoch, pinned_sha):
    """commits: (epoch, blob sha) rows touching the plan; the count that changed the plan after the first run."""
    return sum(1 for ep, sha in commits if ep > first_run_epoch and sha != pinned_sha)


def commit_reachable(commit):
    return git("merge-base", "--is-ancestor", commit, "HEAD").returncode == 0


def verify():
    info = plan_commit_info()
    ms = manifests()
    ancestor = bool(info) and commit_reachable(info["commit"])
    blob_eq = bool(info) and sha_file(PLAN) == info["sha"]
    epochs = [m["start_epoch"] for m in ms]
    first_after = bool(info) and bool(epochs) and order_ok(epochs, info["epoch"])
    match = bool(info) and all(m.get("plan_commit") == info["commit"] and m.get("plan_sha") == info["sha"] for m in ms)
    late = 0
    if info and epochs:
        rows = []
        for line in out("log", "--format=%H %ct", "--", "bakeoff/plan-r2.json").splitlines():
            h, ct = line.split()
            rows.append((int(ct), hashlib.sha256(git("show", "%s:bakeoff/plan-r2.json" % h).stdout).hexdigest()))
        late = late_plan_edits(rows, min(epochs), info["sha"]) + (0 if blob_eq else 1)
    pilot = any(m.get("kind") == "pilot" for m in ms)
    c1 = not order_ok([100.0], 200.0)  # a manifest dated before the commit
    c2 = late_plan_edits([(300, "newsha")], 250, "oldsha") == 1
    c3 = not commit_reachable("0" * 40)  # a rewritten commit whose recorded hash is no longer reachable
    ok = ancestor and blob_eq and first_after and match and late == 0 and pilot and c1 and c2 and c3
    print("R2-PREREG %s plan_commit_ancestor=%d plan_blob_equals_sha=%d first_manifest_after_commit=%d manifests=%d manifests_match=%d "
          "plan_edits_after_first_run=%d pilot_included=%d ctl_early_manifest_caught=%d ctl_late_edit_caught=%d ctl_rewritten_commit_caught=%d" % (
              "ok" if ok else "FAIL", int(ancestor), int(blob_eq), int(first_after), len(ms), int(match), late, int(pilot), int(c1), int(c2), int(c3)))
    return 0 if ok else 1


if __name__ == "__main__":
    a = sys.argv[1:]
    sys.exit(start_gate(a[1] if len(a) > 1 else base_ref()) if a[:1] == ["start-gate"] else footprint() if a[:1] == ["footprint"] else
             run_tests() if a[:1] == ["tests"] else verify() if a[:1] == ["verify"] else 2)
