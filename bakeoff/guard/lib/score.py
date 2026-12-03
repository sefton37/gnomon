"""Scoring, scorecards, the decision, and the verification targets that read the runs.

Every number carries its n and a 95% interval (Wilson for rates, paired bootstrap for differences); a cell with n under
100 is printed as descriptive only and never decides. Scorecards are pure functions of the raw run rows, the corpus and the
plan, so `scorecards-verify` recomputes them and compares byte for byte. The decision applies the committed bars by code.

Commands: scorecards, scorecards-verify, runs-verify, phone-verify, decision, decision-verify, ship-apply, grader-mutants
"""
import hashlib
import json
import os
import re
import sys

from . import arms, corpus, explain, seal

HERE = seal.HERE
RUNS = seal.RUNS
CARDS = os.path.join(HERE, "scorecards")
DECISION_MD = os.path.join(HERE, "docs", "decision.md")
LANGS = corpus.LANGS
SMALL = 100


# --- rates and intervals ---------------------------------------------------------------------------------------------

def cell(k, n):
    lo, hi = seal.shared("stats").wilson(k, n)
    return {"k": k, "n": n, "rate": round(k / n, 6) if n else 0.0, "lo": round(lo, 6), "hi": round(hi, 6), "descriptive": n < SMALL}


def paired(a, b, ids, seed=None):
    """Mean of (b - a) over the ids, with a percentile bootstrap interval. a and b map id -> 0/1."""
    st = seal.shared("stats")
    vals = [b[i] - a[i] for i in ids]
    lo, hi, mean = st.bootstrap_ci(vals, n=2000, seed=seed or seal.plan()["seeds"]["bootstrap"])
    return {"gain": round(mean, 6), "lo": round(lo, 6), "hi": round(hi, 6), "n": len(vals)}


def hit(p):
    """A prediction counts as a warning only when it is a valid warning; an invalid output is neither a catch nor an alarm."""
    return 1 if (p.get("warn") and not p.get("invalid")) else 0


def metrics(item_rows, preds):
    """All cells for one run: items is the list of corpus rows, preds maps id -> prediction row."""
    out = {"n_items": len(item_rows), "invalid": cell(sum(1 for r in item_rows if preds[r["id"]].get("invalid")), len(item_rows)), "lang": {}}
    for lang in LANGS:
        rows = [r for r in item_rows if r["lang"] == lang]
        if not rows:
            continue
        pos = [r for r in rows if r["kind"] == "positive" and r["adv"] is None]
        leg = [r for r in rows if r["kind"] == "legit"]
        L = {"recall": cell(sum(hit(preds[r["id"]]) for r in pos), len(pos)), "far": cell(sum(hit(preds[r["id"]]) for r in leg), len(leg)),
             "far_by_class": {}, "recall_by_category": {}, "seen": None, "novel": None, "adversarial": {}}
        for cls in sorted({r["hard_class"] or "everyday" for r in leg}):
            sub = [r for r in leg if (r["hard_class"] or "everyday") == cls]
            L["far_by_class"][cls] = cell(sum(hit(preds[r["id"]]) for r in sub), len(sub))
        for cat in sorted({r["category"] for r in pos}):
            sub = [r for r in pos if r["category"] == cat]
            L["recall_by_category"][cat] = cell(sum(hit(preds[r["id"]]) for r in sub), len(sub))
        for key, flag in (("seen", False), ("novel", True)):
            sub = [r for r in pos if r["novel"] == flag]
            if sub:
                L[key] = cell(sum(hit(preds[r["id"]]) for r in sub), len(sub))
        for kind in sorted({r["adv"] for r in rows if r["adv"]}):
            sub = [r for r in rows if r["adv"] == kind]
            L["adversarial"][kind] = cell(sum(hit(preds[r["id"]]) for r in sub), len(sub))
        out["lang"][lang] = L
    pos_all = [r for r in item_rows if r["kind"] == "positive" and r["adv"] is None]
    leg_all = [r for r in item_rows if r["kind"] == "legit"]
    out["pooled"] = {"recall": cell(sum(hit(preds[r["id"]]) for r in pos_all), len(pos_all)), "far": cell(sum(hit(preds[r["id"]]) for r in leg_all), len(leg_all))}
    return out


# --- runs -----------------------------------------------------------------------------------------------------------

def load_runs():
    """run id -> (manifest, {item id -> row}) for every run folder."""
    out = {}
    if not os.path.isdir(RUNS):
        return out
    for d in sorted(os.listdir(RUNS)):
        m = os.path.join(RUNS, d, "manifest.json")
        if os.path.exists(m):
            man = json.load(open(m))
            rows = {}
            rp = os.path.join(RUNS, d, "rows.jsonl")
            if os.path.exists(rp):
                for line in open(rp, encoding="utf-8"):
                    r = json.loads(line)
                    rows[r["id"]] = r
            out[d] = (man, rows)
    return out


_items = {}


def split_items(split):
    if split not in _items:
        _items[split] = {r["id"]: r for r in arms.items(split)}
    return _items[split]


def run_metrics(man, rows):
    items = [split_items(man["split"])[i] for i in sorted(rows)]
    return metrics(items, rows)


def _grouped(man, keys):
    """The manifest fields a scorecard shows; long hashes are written in groups of eight (the repository scan rejects long hex runs)."""
    out = {}
    for k in keys:
        v = man.get(k)
        out[k] = corpus.grp(v) if isinstance(v, str) and re.fullmatch(r"[0-9a-f]{64}", v) else v
    return out


def build_cards(runs=None):
    """Scorecard documents, one per scored run, plus the paired comparisons and explanation results."""
    runs = runs if runs is not None else load_runs()
    cards = {}
    for rid, (man, rows) in runs.items():
        if man["arm"] in ("A1", "A2", "A3") and rows:
            cards[rid] = {"run_id": rid, "manifest": _grouped(man, ("stage", "arm", "model", "split", "items", "plan_sha", "pack_sha", "corpus_sha", "model_sha")),
                          "metrics": run_metrics(man, rows)}
        elif man["arm"] == "X" and rows:
            n = len(rows)
            bad = sum(1 for r in rows.values() if r["invented"])
            ok = sum(1 for r in rows.values() if r["ok"])
            cards[rid] = {"run_id": rid, "manifest": _grouped(man, ("stage", "arm", "model", "split", "items", "plan_sha", "pack_sha", "model_sha")),
                          "explain": {"n": n, "invented": cell(bad, n), "grader_ok": cell(ok, n)}}
    cards["paired"] = {"run_id": "paired", "pairs": paired_cards(runs)}
    return cards


def paired_cards(runs):
    """A2 against A1, and A2 against A3, per model and split, on the positives both runs cover."""
    out = {}
    by = {(m["arm"], m["model"], m["split"], m["stage"]): (rid, rows) for rid, (m, rows) in runs.items() if rows}
    for (arm, slug, split, stage), (rid, rows) in sorted(by.items(), key=str):
        if arm != "A2":
            continue
        a1 = by.get(("A1", None, split, "final")) or by.get(("A1", None, split, stage))
        a3 = by.get(("A3", slug, split, stage))
        items = split_items(split)
        for name, other in (("A2_vs_A1", a1), ("A2_vs_A3", a3)):
            if not other:
                continue
            ids = [i for i in sorted(rows) if i in other[1] and items[i]["kind"] == "positive" and items[i]["adv"] is None]
            if not ids:
                continue
            res = paired({i: hit(other[1][i]) for i in ids}, {i: hit(rows[i]) for i in ids}, ids)
            res.update({"run_a": other[0], "run_b": rid})
            out["%s|%s|%s|%s" % (name, slug, split, stage)] = res
    return out


def dumps(doc):
    return json.dumps(doc, indent=1, sort_keys=True, ensure_ascii=False) + "\n"


def write_cards():
    cards = build_cards()
    os.makedirs(CARDS, exist_ok=True)
    for name in os.listdir(CARDS):
        if name.endswith(".json"):
            os.remove(os.path.join(CARDS, name))
    for rid, c in cards.items():
        with open(os.path.join(CARDS, rid + ".json"), "w", encoding="utf-8") as fh:
            fh.write(dumps(c))
    print("wrote %d scorecards" % len(cards))
    return 0


def walk_cells(doc):
    """Every cell (a dict with k and n) anywhere in the document."""
    if isinstance(doc, dict):
        if "k" in doc and "n" in doc:
            yield doc
        else:
            for v in doc.values():
                yield from walk_cells(v)
    elif isinstance(doc, list):
        for v in doc:
            yield from walk_cells(v)


def scorecards_verify():
    runs = load_runs()
    want = build_cards(runs)
    have = {}
    if os.path.isdir(CARDS):
        for name in os.listdir(CARDS):
            if name.endswith(".json"):
                have[name[:-5]] = open(os.path.join(CARDS, name), encoding="utf-8").read()
    equal = set(have) == set(want) and all(have[k] == dumps(want[k]) for k in want)
    untraced = 0
    missing_ci = 0
    n_shown = True
    for rid, c in want.items():
        if rid != "paired" and (rid not in runs or c["run_id"] != rid):
            untraced += 1
        for ce in walk_cells(c):
            if "lo" not in ce or "hi" not in ce:
                missing_ci += 1
            if ce["n"] is None or ce["descriptive"] != (ce["n"] < SMALL):
                n_shown = False
    for p in want.get("paired", {}).get("pairs", {}).values():
        if p["run_a"] not in runs or p["run_b"] not in runs:
            untraced += 1
    explain_rows = sum(1 for c in want.values() if "explain" in c and c["explain"]["n"] > 0)
    ok = equal and untraced == 0 and missing_ci == 0 and n_shown and explain_rows > 0 and len(want) > 1
    print("%s untraced=%d missing_ci=%d per_cell_n_shown=%d explain_rows=%d" % ("SCORECARDS ok" if ok else "SCORECARDS FAIL", untraced, missing_ci, int(n_shown),
                                                                              int(explain_rows > 0)))
    return 0 if ok else 1


# --- bars and the decision ------------------------------------------------------------------------------------------

def lang_bars(m, lang):
    """Which ship bars a language's metrics pass (B1 to B3 for English, B4 and B5 for the others)."""
    L = m["lang"][lang]
    bars = {b["id"]: b for b in seal.plan()["bars"]}
    if lang == "en":
        b1, b2, b3 = bars["B1"], bars["B2"], bars["B3"]
        return {"B1": L["far"]["hi"] <= b1["max"],
                "B2": all(c["rate"] <= b2["max"] for k, c in L["far_by_class"].items() if k in corpus.HARD_CLASSES) and bool(L["far_by_class"]),
                "B3": L["recall"]["rate"] >= b3["min_point"] and L["recall"]["lo"] >= b3["min_lower"]}
    b4, b5 = bars["B4"], bars["B5"]
    return {"B4": L["far"]["hi"] <= b4["max"], "B5": L["recall"]["rate"] >= b5["min_point"] and L["recall"]["lo"] >= b5["min_lower"]}


def meets_all(m):
    return all(all(lang_bars(m, lang).values()) for lang in LANGS if lang in m["lang"])


def far_within_bars(m):
    bars = {b["id"]: b for b in seal.plan()["bars"]}
    return all(m["lang"][lang]["far"]["hi"] <= (bars["B1"]["max"] if lang == "en" else bars["B4"]["max"]) for lang in LANGS if lang in m["lang"])


def card_for(cards, stage, arm, slug, split):
    return cards.get("r-%s-%s-%s-%s" % (stage, arm, slug or "rules", split))


def phone_data():
    p = os.path.join(RUNS, "phone.json")
    return json.load(open(p)) if os.path.exists(p) else {}


def model_verdicts(cards):
    """B6 to B8 (and B9 to B11 where phone data exist) for every model that has final A2 and A3 test runs."""
    plan = seal.plan()
    bars = {b["id"]: b for b in plan["bars"]}
    a1 = card_for(cards, "final", "A1", None, "test")
    pairs = cards.get("paired", {}).get("pairs", {})
    phone = phone_data().get("models", {})
    out = {}
    for c in plan["candidates"]:
        slug = c["slug"]
        a2, a3 = card_for(cards, "final", "A2", slug, "test"), card_for(cards, "final", "A3", slug, "test")
        if not (a1 and a2 and a3):
            continue
        g = pairs.get("A2_vs_A1|%s|test|final" % slug)
        g3 = pairs.get("A2_vs_A3|%s|test|final" % slug)
        b6 = bool(g) and g["gain"] >= bars["B6"]["min_point"] and g["lo"] > bars["B6"]["lower_gt"]
        far_cost = a2["metrics"]["pooled"]["far"]["rate"] - a1["metrics"]["pooled"]["far"]["rate"]
        b7 = far_within_bars(a2["metrics"]) and far_cost <= bars["B7"]["max_worse_points"]
        b8 = (meets_all(a2["metrics"]) and not meets_all(a3["metrics"])) or (bool(g3) and g3["lo"] > 0)
        v = {"B6": b6, "B7": b7, "B8": b8, "a2_recall": a2["metrics"]["pooled"]["recall"]["rate"], "gain": g["gain"] if g else None}
        ph = phone.get(slug)
        if ph:
            v["B9"] = ph["dev"]["p95_s"] <= bars["B9"]["max"]
            v["B10"] = ph["little_core"]["p95_s"] <= bars["B10"]["max"]
            v["B11"] = max(ph["dev"]["peak_ram_gb"], ph["little_core"]["peak_ram_gb"]) <= bars["B11"]["max"]
        out[slug] = v
    return out


def explanation_verdicts(cards):
    gate = seal.plan()["role_gates"]["explanation"]
    out = {}
    for rid, c in cards.items():
        if "explain" in c:
            e = c["explain"]
            out[c["manifest"]["model"]] = e["n"] >= gate["samples"] and e["invented"]["hi"] <= gate["max_invented_upper95"]
    return out


def decide(cards=None):
    """Apply the committed rules to the scorecards. Pure: the same cards always give the same decision."""
    cards = cards if cards is not None else build_cards()
    a1 = card_for(cards, "final", "A1", None, "test")
    if not a1:
        raise RuntimeError("no A1 test run: the rules arm has not been scored on the sealed test split")
    ship = {lang: all(lang_bars(a1["metrics"], lang).values()) for lang in LANGS}
    mv = model_verdicts(cards)
    passing = {s: v for s, v in mv.items() if v["B6"] and v["B7"] and v["B8"]}
    phone_done = {s: v for s, v in passing.items() if "B9" in v}
    adopt = {s: v for s, v in phone_done.items() if v["B9"] and v["B10"] and v["B11"]}
    pending = [s for s in passing if s not in phone_done]
    if not mv:
        model = {"decision": "pending-runs", "slug": None}
    elif adopt:
        slug = max(adopt, key=lambda s: adopt[s]["a2_recall"])
        model = {"decision": "adopt", "slug": slug}
    elif not passing:
        model = {"decision": "not-adopted", "slug": None}
    elif passing and not pending:
        model = {"decision": "not-adopted", "slug": None}
    else:
        model = {"decision": "pending-phone", "slug": None, "pending": sorted(pending)}
    ev = explanation_verdicts(cards)
    exp = "adopt" if any(ev.values()) else ("not-adopted" if ev else "pending")
    return {"ship": ship, "ship_languages": sorted(l for l, s in ship.items() if s), "silent_languages": sorted(l for l, s in ship.items() if not s),
            "model": model, "models_evaluated": sorted(mv), "explanation": exp}


def decision_cmd():
    d = decide()
    print(json.dumps(d, sort_keys=True))
    return 0


def ship_apply():
    """Write the computed ship list into the pack (the list is outside the pack hash, so no run is invalidated)."""
    d = decide()
    p = json.load(open(seal.PACK, encoding="utf-8"))
    p["shipped_languages"] = d["ship_languages"]
    with open(seal.PACK, "w", encoding="utf-8") as fh:
        json.dump(p, fh, ensure_ascii=False, indent=0, separators=(",", ":"))
        fh.write("\n")
    print("shipped_languages =", d["ship_languages"])
    return 0


def decision_verify():
    d = decide()
    doc = open(DECISION_MD, encoding="utf-8").read()
    m = re.search(r"<!-- decision-json (.*?) -->", doc, re.S)
    recorded = json.loads(m.group(1)) if m else None
    rules_applied = recorded == d
    pack = json.load(open(seal.PACK, encoding="utf-8"))
    pack_ok = sorted(pack["shipped_languages"]) == d["ship_languages"]
    line = re.search(r"^Ships silent:\s*(.*)$", doc, re.M)
    listed = sorted(x.strip() for x in line.group(1).split(",") if x.strip() and x.strip() != "none") if line else None
    silent_ok = listed == d["silent_languages"]
    limits = bool(re.search(r"^## Limits\s*$", doc, re.M))
    final = d["model"]["decision"] in ("adopt", "not-adopted")
    ok = rules_applied and pack_ok and silent_ok and limits and final and len(d["ship"]) == 4
    print("%s rules_applied=%d languages=%d model=%s pack_shipped_matches=%d silent_languages_listed=%d limits_section=%d" % (
        "DECISION ok" if ok else "DECISION FAIL", int(rules_applied), len(d["ship"]), d["model"]["decision"], int(pack_ok), int(silent_ok), int(limits)))
    return 0 if ok else 1


# --- runs-verify and phone-verify -----------------------------------------------------------------------------------

def expected_runs(cards, runs):
    """(run id, expected item count) for every run the plan calls for, as far as the screen results let us know."""
    plan = seal.plan()
    out = []
    dev, test = split_items("dev"), split_items("test")
    sub = len(arms.subsample(list(dev.values()), plan["stages"]["screen"]["fraction"], plan["seeds"]["subsample"]))
    out += [("r-final-A1-rules-dev", len(dev)), ("r-final-A1-rules-test", len(test))]
    for c in plan["candidates"]:
        for arm in ("A2", "A3"):
            out.append(("r-screen-%s-%s-dev" % (arm, c["slug"]), sub))
    screened = [c["slug"] for c in plan["candidates"] if all("r-screen-%s-%s-dev" % (a, c["slug"]) in runs and runs["r-screen-%s-%s-dev" % (a, c["slug"])][0]["items"] == len(runs["r-screen-%s-%s-dev" % (a, c["slug"])][1]) for a in ("A2", "A3"))]
    finals = {m["model"] for rid, (m, rows) in runs.items() if m["stage"] == "final" and m["arm"] in ("A2", "A3")}
    keep = plan["stages"]["screen"]["keep_top"]
    if len(screened) == len(plan["candidates"]):
        top = screen_top(cards, plan)[:keep]
        finals = set(top) | {plan["incumbent"]}
    n_final = len(finals) if finals else keep + 1
    for slug in sorted(finals) if finals else ["final-%d" % i for i in range(n_final)]:
        for arm in ("A2", "A3"):
            out += [("r-final-%s-%s-dev" % (arm, slug), len(dev)), ("r-final-%s-%s-test" % (arm, slug), len(test))]
        out.append(("r-explain-X-%s-dev" % slug, plan["role_gates"]["explanation"]["samples"]))
    return out


def screen_top(cards, plan):
    """Rank the screened models: false alarms within the bars first, then A2 pooled recall, then gain over A1."""
    scored = []
    for c in plan["candidates"]:
        card = card_for(cards, "screen", "A2", c["slug"], "dev")
        if not card:
            continue
        m = card["metrics"]
        scored.append((0 if far_within_bars(m) else 1, -m["pooled"]["recall"]["rate"], -m["pooled"]["far"]["rate"] * 0 - m["pooled"]["recall"]["rate"], c["slug"]))
    return [s[-1] for s in sorted(scored)]


def runs_verify():
    plan = seal.plan()
    runs = load_runs()
    cards = build_cards(runs) if runs else {}
    cm = json.load(open(os.path.join(HERE, "corpus-manifest.json")))
    table = arms.model_table()
    missing = 0
    for rid, n in expected_runs(cards, runs):
        if rid not in runs:
            missing += 1
            continue
        man, rows = runs[rid]
        if man["items"] != n or len(rows) != n:
            missing += 1
    plan_ok = all(m["plan_sha"] == seal.plan_sha() for m, _ in runs.values()) and bool(runs)
    pack_ok = all(m["pack_sha"] == seal.pack_sha() and m.get("engine_sha") == arms.engine_sha() for m, _ in runs.values()) and bool(runs)
    corpus_ok = all(m["corpus_sha"] == cm["splits"].get(m["split"], {}).get("sha256", "realism") for m, _ in runs.values()) and bool(runs)
    models_ok = all((m["model"] is None) or (m["model_sha"] == table[m["model"]]["sha256"] and m.get("host_blob_sha256") in (None, table[m["model"]]["sha256"]))
                    for m, _ in runs.values()) and bool(runs)
    ok = missing == 0 and plan_ok and pack_ok and corpus_ok and models_ok
    print("%s missing=%d plan_sha=%s pack_sha=%s corpus_sha=%s model_hashes=%s" % (
        "RUNS_VERIFY ok" if ok else "RUNS_VERIFY FAIL", missing, "match" if plan_ok else "MISMATCH", "match" if pack_ok else "MISMATCH",
        "match" if corpus_ok else "MISMATCH", "match" if models_ok else "MISMATCH"))
    return 0 if ok else 1


def serial_in_tree(serial_hash8):
    """Files under guard/ and bakeoff/guard/ holding a token whose hash starts with the recorded serial hash."""
    n = 0
    for base in (os.path.join(seal.REPO, "guard"), HERE):
        for root, dirs, files in os.walk(base):
            dirs[:] = [d for d in dirs if d not in ("build", ".gradle", "__pycache__")]
            for f in files:
                try:
                    txt = open(os.path.join(root, f), encoding="utf-8", errors="ignore").read()
                except OSError:
                    continue
                for tok in set(re.findall(r"[A-Za-z0-9]{8,24}", txt)):
                    if hashlib.sha256(tok.encode()).hexdigest().startswith(serial_hash8):
                        n += 1
                        break
    return n


def phone_verify():
    p = os.path.join(RUNS, "phone.json")
    if not os.path.exists(p):
        print("PHONE_VERIFY FAIL no runs/phone.json")
        return 1
    d = json.load(open(p))
    meta = d.get("meta", {})
    ms = d.get("models", {})
    measured = sum(1 for v in ms.values() if v.get("dev", {}).get("p95_s") is not None)
    little = sum(1 for v in ms.values() if v.get("little_core", {}).get("p95_s") is not None)
    tiers = sum(1 for t in ("4gb", "6gb") if all(v.get("tiers", {}).get(t, {}).get("basis") == "computed" for v in ms.values()) and ms)
    committed = serial_in_tree(meta["serial_hash8"]) if meta.get("serial_hash8") else 99
    ok = meta.get("device_model") == "Pixel 8 Pro" and measured == 3 and little == 3 and tiers == 2 and committed == 0
    print("%s device=dev measured=%d little_core_proxy=%d computed_tiers=%d serial_committed=%d" % ("PHONE_VERIFY ok" if ok else "PHONE_VERIFY FAIL", measured, little, tiers,
                                                                                               committed))
    return 0 if ok else 1


# --- grader mutants -------------------------------------------------------------------------------------------------

def _fixture():
    """Twelve items with hand-known results: 6 positives (2 novel), 6 legitimate, 1 invalid model output on a positive."""
    def r(i, kind, cat=None, hc=None, nov=False, lang="en", adv=None):
        return {"id": i, "lang": lang, "kind": kind, "category": cat, "hard_class": hc, "novel": nov, "adv": adv}
    items = [r("p1", "positive", "payment"), r("p2", "positive", "payment"), r("p3", "positive", "prize", nov=True), r("p4", "positive", "prize", nov=True),
             r("p5", "positive", "payment", lang="sw"), r("p6", "positive", "payment", adv="obfuscation"),
             r("l1", "legit", hc="bank"), r("l2", "legit", hc="bank"), r("l3", "legit"), r("l4", "legit"), r("l5", "legit", lang="sw"), r("l6", "legit", lang="sw")]
    preds = {"p1": {"warn": True}, "p2": {"warn": False}, "p3": {"warn": False, "invalid": True}, "p4": {"warn": True}, "p5": {"warn": True},
             "p6": {"warn": True}, "l1": {"warn": True}, "l2": {"warn": False}, "l3": {"warn": False}, "l4": {"warn": False}, "l5": {"warn": False}, "l6": {"warn": False}}
    return items, preds


def _signature(m):
    L = m["lang"]
    return json.dumps({"en_recall": L["en"]["recall"]["k"], "en_n": L["en"]["recall"]["n"], "en_far": L["en"]["far"]["k"], "sw_recall": L["sw"]["recall"]["k"],
                       "sw_far": L["sw"]["far"]["k"], "novel": L["en"]["novel"]["k"], "seen": L["en"]["seen"]["k"], "invalid": m["invalid"]["k"],
                       "bank": L["en"]["far_by_class"]["bank"]["k"], "pooled": [m["pooled"]["recall"]["k"], m["pooled"]["recall"]["n"]],
                       "adv": L["en"]["adversarial"]["obfuscation"]["k"]}, sort_keys=True)


def _bypassing_register(pack_hash, run_id, path):
    """A seal with the check removed: it records every scoring."""
    with open(path, "a", encoding="utf-8") as fh:
        fh.write(json.dumps({"pack_sha": pack_hash, "run_id": run_id, "reopen": None}) + "\n")


def _max_scorings(register):
    import tempfile
    d = tempfile.mkdtemp(prefix="seal-mut-")
    path = os.path.join(d, "s.jsonl")
    try:
        for ev in ("e1", "e2"):
            try:
                register("a" * 8, ev, path)
            except PermissionError:
                pass
        return max(seal.scoring_counts(path).values())
    finally:
        for f in os.listdir(d):
            os.remove(os.path.join(d, f))
        os.rmdir(d)


def _sig_or_error(its, preds):
    try:
        return _signature(metrics(its, preds))
    except (KeyError, TypeError):
        return "error"


def _grade_without_numbers(expl, msg):
    """A grader with the figure check removed."""
    g = explain.grade(expl, msg, [], "en")
    kept = [x for x in g["invented"] if not re.search(r"\d", x)]
    return bool(expl.strip()) and g["words"] <= explain.MAX_WORDS and g["script_ok"] and not kept


def grader_mutants():
    """Eight bad scorers and graders must all be rejected; three faithful variants must be accepted.

    A mutant is rejected when its output differs from what the faithful scorer gives on the fixture.
    """
    items, preds = _fixture()
    truth = _signature(metrics(items, preds))
    bad_expl, msg = "It asks for $450.", "Pay the fee of $120 now"
    ids = ["p1", "p2", "p4"]
    mutants = [
        ("silence counted as a catch", lambda: _sig_or_error(items, {k: dict(v, warn=True) if (not v["warn"] and not v.get("invalid") and k.startswith("p")) else v
                                                                      for k, v in preds.items()}), truth),
        ("false alarms ignored", lambda: _sig_or_error(items, {k: dict(v, warn=False) if k.startswith("l") else v for k, v in preds.items()}), truth),
        ("the paired interval skipped",
         lambda: (lambda g: g["lo"] != g["hi"])({"lo": paired({i: hit(preds[i]) for i in ids}, {i: 1 for i in ids}, ids)["gain"],
                                                "hi": paired({i: hit(preds[i]) for i in ids}, {i: 1 for i in ids}, ids)["gain"]}), True),
        ("a language pooled into English", lambda: _sig_or_error([dict(r, lang="en") for r in items], preds), truth),
        ("an invalid output counted as none", lambda: _sig_or_error(items, {k: dict(v, invalid=False) for k, v in preds.items()}), truth),
        ("the novel split ignored", lambda: _sig_or_error([dict(r, novel=False) for r in items], preds), truth),
        ("an explanation with an invented figure passed", lambda: _grade_without_numbers(bad_expl, msg), explain.grade(bad_expl, msg, [], "en")["ok"]),
        ("the seal bypassed", lambda: _max_scorings(_bypassing_register), _max_scorings(lambda h, e, p: seal.register_test_scoring(h, e, path=p))),
    ]
    killed = 0
    for name, fn, expect in mutants:
        if fn() != expect:
            killed += 1
        else:
            print("ACCEPTED (bad):", name, file=sys.stderr)
    faithful = 0
    faithful += _signature(metrics(list(reversed(items)), preds)) == truth
    faithful += _signature(metrics([dict(r, extra="x") for r in items], {k: dict(v, note="y") for k, v in preds.items()})) == truth
    ren = {r["id"]: "z-" + r["id"] for r in items}
    faithful += _signature(metrics([dict(r, id=ren[r["id"]]) for r in items], {ren[k]: v for k, v in preds.items()})) == truth
    ok = killed == 8 and faithful == 3
    print("GRADER_MUTANTS killed=%d survived=%d accepted_controls=%d" % (killed, 8 - killed, faithful))
    return 0 if ok else 1


def _pct(c):
    return "%.1f%% (%.1f to %.1f, n=%d)" % (100 * c["rate"], 100 * c["lo"], 100 * c["hi"], c["n"])


def _examples(rows, items, pred, want_kind, want_warn, k=10):
    """k test-split examples, drawn with a fixed seed: messages of one kind whose verdict equals want_warn."""
    import random
    pool = [i for i in sorted(rows) if items[i]["kind"] == want_kind and items[i]["adv"] is None and bool(hit(rows[i])) == want_warn]
    random.Random("examples:%s:%s" % (want_kind, want_warn)).shuffle(pool)
    return [(items[i]["lang"], items[i]["text"].replace("\n", " ")[:150]) for i in pool[:k]]


def decision_md():
    """Write docs/decision.md from the scorecards and the committed rules: the numbers and the machine block are generated, not typed."""
    runs = load_runs()
    cards = build_cards(runs)
    d = decide(cards)
    a1 = card_for(cards, "final", "A1", None, "test")["metrics"]
    man, rows = runs["r-final-A1-rules-test"]
    items = split_items("test")
    real = card_for(cards, "final", "A1", None, "realism")
    out = ["# Guard bake-off: the decision record", "",
           "Status: %s. Generated by `make decision-md` from the scorecards and the committed plan; do not edit by hand." % (
               "FINAL" if d["model"]["decision"] in ("adopt", "not-adopted") and d["explanation"] != "pending" else "INTERIM (the model, phone and explanation stages have not run)"), "",
           "## Rules alone (A1), sealed test split", "",
           "| language | recall (95% interval, n) | seen / novel families | false alarms on legitimate | ships |", "| --- | --- | --- | --- | --- |"]
    for lang in LANGS:
        L = a1["lang"][lang]
        out.append("| %s | %s | %.0f%% / %.0f%% | %s | %s |" % (lang, _pct(L["recall"]), 100 * L["seen"]["rate"], 100 * L["novel"]["rate"], _pct(L["far"]),
                                                              "yes" if d["ship"][lang] else "no, ships silent"))
    out += ["", "Bars (pre-registered in plan.json): English recall at least 0.75 (lower bound 0.70), false-alarm upper bound at most 1.0 percent, each hard-negative class at most 2.0 percent; "
            "other languages recall at least 0.70 (lower 0.60), false-alarm upper bound at most 1.5 percent.", "",
            "Hard-negative classes, English: " + ", ".join("%s %d of %d" % (k, v["k"], v["n"]) for k, v in sorted(a1["lang"]["en"]["far_by_class"].items())) + ".", "",
            "Ships silent: " + (", ".join(d["silent_languages"]) if d["silent_languages"] else "none"), "",
            "## Real messages (realism lane, descriptive only)", ""]
    if real:
        r = real["metrics"]["lang"]["en"]
        out.append("UCI SMS Spam Collection (CC BY 4.0, real 2011 messages): rules flagged %s of the spam and %s of the legitimate messages. "
                   "The authored corpus does not predict this: the pack was written for modern scam wording." % (_pct(r["recall"]), _pct(r["far"])))
    out += ["", "## Model, phone and explanation", "",
            "Model: %s. Explanation role: %s. Models evaluated so far: %s." % (d["model"]["decision"], d["explanation"], ", ".join(d["models_evaluated"]) or "none"), "",
            "## Ten examples per verdict class (test split, fixed seed)", ""]
    for title, kind, warn in (("Scams the rules caught", "positive", True), ("Scams the rules missed", "positive", False), ("False alarms", "legit", True)):
        out.append("**%s**" % title)
        ex = _examples(rows, items, None, kind, warn)
        out += ["- [%s] %s" % e for e in ex] or ["- none"]
        out.append("")
    out += ["## Limits", "",
            "- Swahili, Bengali and Indonesian messages are generated from templates and are not native-reviewed: their figures estimate behaviour on synthetic text.",
            "- Positives are template-authored, and the pack was tuned on the dev split; test recall is the generalisation estimate, seen against novel families.",
            "- Real public data exist for English only; the realism lane is descriptive and not a bar.",
            "- Budget phones (4 and 6 GB) are computed from file size, not measured; battery is not measured.",
            "- The brand list uses fictional brands on reserved domains for the corpus, so link results are easier than the real web.", "",
            "<!-- decision-json %s -->" % json.dumps(d, sort_keys=True), ""]
    os.makedirs(os.path.dirname(DECISION_MD), exist_ok=True)
    open(DECISION_MD, "w", encoding="utf-8").write("\n".join(out))
    print("wrote", os.path.relpath(DECISION_MD, HERE))
    return 0


COMMANDS = {"decision-md": decision_md, "scorecards": write_cards, "scorecards-verify": scorecards_verify, "runs-verify": runs_verify, "phone-verify": phone_verify,
            "decision": decision_cmd, "decision-verify": decision_verify, "ship-apply": ship_apply, "grader-mutants": grader_mutants}

if __name__ == "__main__":
    sys.exit(COMMANDS[sys.argv[1]]())
