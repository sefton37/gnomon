"""The plan, the seal on the test split, the dataset licence gate, and the plan check.

Shared helpers live here too: paths, the plan and its hash, the pack hash, and loaders for the shared bake-off library
(bakeoff/lib/stats.py and gpuguard.py), which this harness reads but never edits.

seal-check     test split hash equals the plan's pin; no pack phrase of 20+ characters occurs in a test message; each pack
               hash scored on the test split at most once (a re-score needs a logged reopen)
licence-check  sources.json holds only allowed licences; share-alike and non-commercial sets are excluded and logged;
               three planted bad entries are rejected
plan-verify    the plan is pre-registered, sizes are recomputed from Wilson intervals, no plan commit follows a run
"""
import hashlib
import importlib.util
import json
import os
import re
import subprocess
import sys
import unicodedata

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))          # bakeoff/guard
BAKEOFF = os.path.dirname(HERE)                                              # bakeoff
REPO = os.path.dirname(BAKEOFF)
RUNS = os.path.join(HERE, "runs")
PLAN = os.path.join(HERE, "plan.json")
SOURCES = os.path.join(HERE, "sources.json")
PACK = os.path.join(REPO, "guard", "pack", "guard-pack-v1.json")
TEST_SCORINGS = os.path.join(RUNS, "test-scorings.jsonl")
PLAN_PIN = os.path.join(RUNS, "plan-pin.json")
ALLOWED_LICENCES = {"CC0-1.0", "CC-BY-4.0", "CC-BY-3.0", "MIT", "Apache-2.0", "PUBLIC-DOMAIN"}
EXCLUDED_MARKERS = ("NC", "SA", "NONCOMMERCIAL", "SHAREALIKE", "GPL", "NONE", "UNKNOWN", "")


def shared(name):
    """Load bakeoff/lib/<name>.py under its own module name (this package is also called lib)."""
    path = os.path.join(BAKEOFF, "lib", name + ".py")
    spec = importlib.util.spec_from_file_location("bakeoff_shared_" + name, path)
    mod = importlib.util.module_from_spec(spec)
    sys.modules["bakeoff_shared_" + name] = mod
    spec.loader.exec_module(mod)
    return mod


def plan():
    with open(PLAN, encoding="utf-8") as fh:
        return json.load(fh)


def plan_sha():
    return hashlib.sha256(open(PLAN, "rb").read()).hexdigest()


def pack_sha(path=PACK):
    """Hash of the pack's detection content: everything except the computed shipped_languages list."""
    with open(path, encoding="utf-8") as fh:
        p = json.load(fh)
    p.pop("shipped_languages", None)
    return hashlib.sha256(json.dumps(p, sort_keys=True, ensure_ascii=True).encode()).hexdigest()


def scenarios_sha(split):
    return hashlib.sha256(open(os.path.join(HERE, "scenarios", split + ".json"), "rb").read()).hexdigest()


def grp(h):
    from .corpus import grp as g
    return g(h)


def norm(text):
    return re.sub(r"\s+", " ", unicodedata.normalize("NFKC", text).lower()).strip()


# --- the seal ------------------------------------------------------------------------------------------------------

def pack_leaks(pack_path, texts, min_len=20):
    """Pack phrases of at least `min_len` characters that occur inside any of `texts` (already normalised)."""
    with open(pack_path, encoding="utf-8") as fh:
        pack = json.load(fh)
    phrases = {norm(e["phrase"]).replace(" * ", " ").replace(" ** ", " ") for e in pack["entries"]}
    long_phrases = [p for p in phrases if len(p) >= min_len and "*" not in p]
    hay = "\n".join(texts)
    return sorted(p for p in long_phrases if p in hay)


def scoring_counts(path=TEST_SCORINGS):
    """pack hash -> number of test scorings that were not logged as a reopen."""
    counts = {}
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            r = json.loads(line)
            if not r.get("reopen"):
                counts[r["pack_sha"]] = counts.get(r["pack_sha"], 0) + 1
    return counts


def register_test_scoring(pack_hash, run_id, reopen=None, path=TEST_SCORINGS):
    """Record a scoring of the sealed test split. A second scoring of the same pack needs a stated reopen reason."""
    if os.path.exists(path) and any(json.loads(x).get("pack_sha") == pack_hash and json.loads(x).get("run_id") == run_id for x in open(path, encoding="utf-8")):
        return                                   # the same scoring event, resumed
    if scoring_counts(path).get(pack_hash, 0) >= 1 and not reopen:
        raise PermissionError("pack %s... was already scored on the sealed test split; reopen needs a logged reason" % pack_hash[:8])
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "a", encoding="utf-8") as fh:
        fh.write(json.dumps({"pack_sha": pack_hash, "run_id": run_id, "reopen": reopen}, sort_keys=True) + "\n")


def seal_check():
    from . import corpus
    p = plan()
    from .corpus import ungrp
    test_ok = scenarios_sha("test") == ungrp(p["corpus"]["test_sha"])
    texts = [norm(r["text"]) for r in corpus.build("test")]
    leaks = pack_leaks(PACK, texts)
    per_pack = scoring_counts()
    worst = max(per_pack.values()) if per_pack else 0
    # a planted leak must be seen, or the scan proves nothing
    planted = _planted_leak_found()
    ok = test_ok and not leaks and worst <= 1 and planted
    for lk in leaks[:5]:
        print("LEAK", lk, file=sys.stderr)
    print("%s test_sha=%s pack_leak=%d test_scorings_per_pack_max=%d" % ("SEAL_OK" if ok else "SEAL_FAIL", "match" if test_ok else "MISMATCH",
                                                                         len(leaks), worst))
    return 0 if ok else 1


def _planted_leak_found():
    import tempfile
    sentence = "please wire the funds to the holding account today"
    d = tempfile.mkdtemp(prefix="seal-ctl-")
    path = os.path.join(d, "pack.json")
    with open(path, "w", encoding="utf-8") as fh:
        json.dump({"entries": [{"phrase": sentence}]}, fh)
    try:
        return pack_leaks(path, [norm("Dear sir, " + sentence + ". Thanks")]) == [sentence]
    finally:
        os.remove(path)
        os.rmdir(d)


# --- the licence gate ------------------------------------------------------------------------------------------------

def licence_ok(entry):
    """True when a source entry may be used: an allowed licence, a primary-page URL, and (when fetched) a pin."""
    lic = (entry.get("licence") or "").strip()
    if lic not in ALLOWED_LICENCES:
        return False
    if not entry.get("source_url", "").startswith("https://"):
        return False
    if entry.get("status") == "used" and not (entry.get("sha256") and entry.get("fetched")):
        return False
    return True


def planted_sources():
    base = {"name": "planted", "source_url": "https://example.invalid/set", "status": "candidate", "fetched": None, "sha256": None}
    return [dict(base, licence="CC-BY-NC-4.0"), dict(base, licence="CC-BY-SA-4.0"), dict(base, licence="")]


def licence_check():
    src = json.load(open(SOURCES, encoding="utf-8"))
    used = [s for s in src["sets"] if s.get("status") == "used"]
    allowed_only = all(licence_ok(s) for s in used)
    excluded = [s for s in src["sets"] if s.get("status") == "excluded"]
    excluded_logged = all(s.get("reason") for s in excluded) and all((s.get("licence") or "") not in ALLOWED_LICENCES or s.get("reason") for s in excluded)
    controls = sum(1 for s in planted_sources() if not licence_ok(s))
    pinned = all(s.get("sha256") and s.get("fetched") for s in used)
    ok = allowed_only and controls == 3 and excluded_logged and pinned
    print("%s allowed_only=%d controls=%d/3 excluded_logged=%d fetched_sets_pinned=%d" % (
        "LICENCE_CHECK ok" if ok else "LICENCE_CHECK FAIL", int(allowed_only), controls, int(excluded_logged), int(pinned)))
    return 0 if ok else 1


# --- the plan --------------------------------------------------------------------------------------------------------

def git_plan_commits_after(first_run_epoch, pinned_sha):
    """Commits touching plan.json after the first run that introduce a plan other than the pinned one."""
    rel = os.path.relpath(PLAN, REPO)
    r = subprocess.run(["git", "-C", REPO, "log", "--format=%H %ct", "--", rel], capture_output=True, text=True)
    n = 0
    for line in r.stdout.splitlines():
        h, ct = line.split()
        if int(ct) > first_run_epoch:
            blob = subprocess.run(["git", "-C", REPO, "show", "%s:%s" % (h, rel)], capture_output=True).stdout
            if hashlib.sha256(blob).hexdigest() != pinned_sha:
                n += 1
    return n


def recomputed_sizes():
    st = shared("stats")
    lo, hi = st.wilson(320, 400)
    lo50, hi50 = st.wilson(40, 50)
    far_en_lo, far_en_hi = st.wilson(9, 3000)
    far_ot_lo, far_ot_hi = st.wilson(3, 1000)
    return {"pooled_400_half_width_p80": round((hi - lo) / 2, 3), "cell_50_half_width_p80": round((hi50 - lo50) / 2, 3),
            "en_legit_3000_upper_at_0.003": round(far_en_hi, 4), "other_legit_1000_upper_at_0.003": round(far_ot_hi, 4)}


def plan_verify():
    p = plan()
    sizes_match = recomputed_sizes() == p["sizes"]
    pre = bool(p.get("preregistered"))
    first = 0
    if os.path.exists(PLAN_PIN):
        pin = json.load(open(PLAN_PIN))
        first = pin["epoch"]
        pre = pre and pin["plan_sha"] == plan_sha()
    after = git_plan_commits_after(first, plan_sha()) if first else 0
    manifests = []
    if os.path.isdir(RUNS):
        for d in os.listdir(RUNS):
            m = os.path.join(RUNS, d, "manifest.json")
            if os.path.exists(m):
                manifests.append(json.load(open(m)))
    runs_match = all(m.get("plan_sha") == plan_sha() for m in manifests)
    ok = (sizes_match and len(p["bars"]) == 11 and pre and after == 0 and len(p["candidates"]) == 8 and p["api_cap_usd"] == 0 and runs_match)
    print("%s sizes_match=%d bars=%d preregistered=%d plan_commits_after_first_run=%d candidates=%d api_cap_usd=%s" % (
        "GUARD_PLAN ok" if ok else "GUARD_PLAN FAIL", int(sizes_match), len(p["bars"]), int(pre), after, len(p["candidates"]), p["api_cap_usd"]))
    return 0 if ok else 1


RAW = os.path.join(HERE, "raw")
UCI_PAGE = "https://archive.ics.uci.edu/dataset/228/sms+spam+collection"
UCI_ZIP = "https://archive.ics.uci.edu/static/public/228/sms+spam+collection.zip"


def fetch():
    """Coordinator-run: fetch the realism set into the git-ignored raw/ folder, re-read its licence on the primary page and pin it.

    The raw text is never committed; only its hash, size, licence and fetch date are written to sources.json.
    """
    import datetime
    import io
    import urllib.request
    import zipfile
    page = urllib.request.urlopen(UCI_PAGE, timeout=60).read().decode("utf-8", "ignore")
    if "CC BY 4.0" not in page and "Creative Commons Attribution 4.0" not in page:
        print("FETCH refused: the dataset page no longer states CC BY 4.0", file=sys.stderr)
        return 1
    blob = urllib.request.urlopen(UCI_ZIP, timeout=120).read()
    dest = os.path.join(RAW, "uci-sms")
    os.makedirs(dest, exist_ok=True)
    with zipfile.ZipFile(io.BytesIO(blob)) as z:
        data = z.read("SMSSpamCollection")
    with open(os.path.join(dest, "SMSSpamCollection"), "wb") as fh:
        fh.write(data)
    src = json.load(open(SOURCES, encoding="utf-8"))
    for s in src["sets"]:
        if s["name"] == "UCI SMS Spam Collection":
            s.update({"status": "used", "fetched": datetime.date.today().isoformat(), "sha256": grp(hashlib.sha256(data).hexdigest()),
                      "bytes": len(data), "zip_sha256": grp(hashlib.sha256(blob).hexdigest())})
    with open(SOURCES, "w", encoding="utf-8") as fh:
        json.dump(src, fh, indent=1, sort_keys=True, ensure_ascii=False)
        fh.write("\n")
    print("FETCH ok bytes=%d" % len(data))
    return 0


COMMANDS = {"seal-check": seal_check, "licence-check": licence_check, "plan-verify": plan_verify, "fetch": fetch}

if __name__ == "__main__":
    sys.exit(COMMANDS[sys.argv[1]]())
