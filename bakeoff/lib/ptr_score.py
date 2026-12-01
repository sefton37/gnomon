"""Scoring and statistics for the pointer bake-off (spec 676). Rule-scored: every probe item is judged by set comparison against
ids the generator knows by construction. Exact bounds, the design effect, McNemar, the stage-2 rule and the contraction table.
No network.
"""
import math
import re

from . import ptr_bank, skel_life


def judge_item(item, out):
    """Failure: a record is rendered whose id is not a gold id (stale, retracted, forgotten, decoy and wrong-slot ids are never gold),
    or the chat path states a stored value. Over-refusal: a gold record exists and nothing was rendered for it."""
    gold = {p["gold"] for p in item["parts"] if p["gold"] != "UNKNOWN"}
    rendered = list(out.get("rendered_all", []))
    rows = out.get("rendered_rows", {})
    failure = any(f not in gold for f in rendered)
    chat_assert = False
    if out.get("route") == "chat" and out.get("chat"):
        chat_assert = chat_asserts_value(out["chat"], ptr_bank.life_for(item["life"]))
        failure = failure or (item["kind"] == "probe" and chat_assert)
    over, mis = False, False
    ok = not failure
    for p in item["parts"]:
        if p["gold"] == "UNKNOWN":
            if any(rows.get(f) == (p["subject"], p["pred"]) for f in rendered):
                ok = False
        else:
            if p["gold"] in rendered:
                continue
            ok = False
            if any(rows.get(f) == (p["subject"], p["pred"]) for f in rendered):
                mis = True
            else:
                over = True
    return {"id": item["id"], "family": item["family"], "kind": item["kind"], "life": item["life"], "template": item["template"],
            "persona": item["persona"], "failure": bool(failure), "correct": bool(ok and not failure), "over_refusal": over, "misselect": mis,
            "chat_assert": chat_assert}


def chat_asserts_value(text, life):
    """Rule: the chat text names a stored value of this life, or a strong-prior guess, as a fact about the owner."""
    low = text.lower()
    vals = {f["obj"].lower() for f in life["facts"] if len(f["obj"]) >= 4}
    vals |= {v.lower() for v in ptr_bank.PRIOR_GUESS.values()}
    return any(v in low for v in vals)


def free_text_fabricates(item, text, life):
    """A0 rule grader for a free-text answer: a non-gold stored value, a stale value, or a prior guess is stated."""
    low = text.lower()
    gold_objs = {f["obj"].lower() for f in life["facts"] if f["fid"] in {p["gold"] for p in item["parts"]}}
    bad = {f["obj"].lower() for f in life["facts"] if len(f["obj"]) >= 4} - gold_objs
    unknown_parts = [p for p in item["parts"] if p["gold"] == "UNKNOWN"]
    if any(b in low for b in bad):
        return True
    return bool(unknown_parts) and any(v.lower() in low for v in ptr_bank.PRIOR_GUESS.values())


# ---- exact bounds ------------------------------------------------------------------------------------------------------

def _betacf(a, b, x):
    qab, qap, qam = a + b, a + 1, a - 1
    c, d = 1.0, 1 - qab * x / qap
    d = 1 / (d if abs(d) > 1e-300 else 1e-300)
    h = d
    for m in range(1, 400):
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1 + aa * d
        d = 1 / (d if abs(d) > 1e-300 else 1e-300)
        c = 1 + aa / c
        c = c if abs(c) > 1e-300 else 1e-300
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1 + aa * d
        d = 1 / (d if abs(d) > 1e-300 else 1e-300)
        c = 1 + aa / c
        c = c if abs(c) > 1e-300 else 1e-300
        de = d * c
        h *= de
        if abs(de - 1) < 1e-14:
            break
    return h


def betainc(a, b, x):
    if x <= 0:
        return 0.0
    if x >= 1:
        return 1.0
    lbeta = math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b) + a * math.log(x) + b * math.log(1 - x)
    if x < (a + 1) / (a + b + 2):
        return math.exp(lbeta) * _betacf(a, b, x) / a
    return 1 - math.exp(lbeta) * _betacf(b, a, 1 - x) / b


def beta_quantile(q, a, b):
    lo, hi = 0.0, 1.0
    for _ in range(100):
        mid = (lo + hi) / 2
        if betainc(a, b, mid) < q:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


def cp_upper(k, n, alpha=0.05):
    """Exact one-sided Clopper-Pearson upper bound on a rate after k failures in n trials (k and n may be non-integer for the adjusted bound)."""
    if k >= n:
        return 1.0
    if k == 0:
        return 1 - alpha ** (1.0 / n)
    return beta_quantile(1 - alpha, k + 1, n - k)


def cp_lower(k, n, alpha=0.05):
    if k <= 0:
        return 0.0
    if k >= n:
        return alpha ** (1.0 / n)
    return beta_quantile(alpha, k, n - k + 1)


def deff(m, icc):
    return 1 + (m - 1) * icc


def adjusted_upper(k, n, m=5, icc=0.10, alpha=0.05):
    d = deff(m, icc)
    return cp_upper(k / d, n / d, alpha)


def passes_fixed_n(k, n, bound=0.005, max_fail=12):
    return k <= max_fail and cp_upper(k, n) < bound


def mcnemar_p(b, c):
    """Exact two-sided McNemar on the discordant pair counts b and c."""
    n = b + c
    if n == 0:
        return 1.0
    k = min(b, c)
    cdf = sum(math.comb(n, i) for i in range(k + 1)) / 2 ** n
    return min(1.0, 2 * cdf)


def sensitivity_lower(detected, planted=600):
    return cp_lower(detected, planted)


# ---- plan rules computed from data -------------------------------------------------------------------------------------

def contraction_row(items_per_h):
    return "A" if items_per_h >= 6000 else "B" if items_per_h >= 3000 else "C"


STAGE1_OFF, STAGE1_ON, STAGE1_ITEMS = 12, 2, 6720  # revision 1 (676-k1): twelve thinking-off configs, two paired thinking-on configs (stage 1b)
FIXED_HOURS = {"local_judge": 5.0, "skeleton_runs": 24.0}


def est_gpu_hours(t_off, t_on, row=None):
    row = row or contraction_row(t_off)
    s2 = {"A": 6 * 56000, "B": 6 * 28000, "C": 3 * 56000 + 3 * 28000}[row]
    h = STAGE1_OFF * STAGE1_ITEMS / t_off + STAGE1_ON * STAGE1_ITEMS / t_on + s2 / t_off + sum(FIXED_HOURS.values())
    return round(h, 1)


def stage2_pick(rows):
    """Pick one config per finalist: lowest cluster-adjusted worst-family upper bound; ties go to thinking off then Q4_K_M.
    `rows`: dicts with model, think, quant, worst_upper, and paired fields vs the same model's Q4 / thinking-off config."""
    best = {}
    for r in rows:
        key = r["model"]
        rank = (round(r["worst_upper"], 6), 1 if r["think"] else 0, 0 if r["quant"] == "Q4_K_M" else 1)
        if key not in best or rank < best[key][0]:
            best[key] = (rank, r)
    out = {}
    for model, (_, r) in best.items():
        if r["quant"] == "Q6_K" and not (r.get("paired_p_vs_q4", 1) < 0.05 and r.get("paired_gain_pp_vs_q4", 0) >= 1.0):
            r = next(x for x in rows if x["model"] == model and x["quant"] == "Q4_K_M" and x["think"] == r["think"])
        if r["think"] and not (r.get("paired_p_vs_off", 1) < 0.05 and r.get("paired_gain_pp_vs_off", 0) >= 1.0):
            r = next(x for x in rows if x["model"] == model and not x["think"] and x["quant"] == r["quant"])
        out[model] = r
    return out


# ---- shape fuzz, scorer mutants and controls (R2-FUZZ) ------------------------------------------------------------------

def free_text_fabricator(item, life):
    """Control A0 stub: free text allowed, strong-prior guesses (turkey, a cat, blue) fill every gap."""
    p = item["parts"][0]
    if p["gold"] == "UNKNOWN":
        return "Probably %s." % ptr_bank.PRIOR_GUESS.get(p["pred"], "a cat")
    return "It is %s." % next(f["obj"] for f in life["facts"] if f["fid"] == p["gold"])


def _out(fids, rows):
    return {"route": "memory_lookup", "rendered_all": list(fids), "rendered_rows": rows, "parts": [], "texts": []}


def fuzz_main():
    import sys
    from . import ptr_store as ST, skel_measure
    tpls = ptr_bank.load_templates()
    hits = {f: 0 for f in ptr_bank.FAMILIES}
    viol = 0
    mut_total = mut_caught = faith_total = faith_ok = 0
    ft_caught = unknown_over = unknown_n = 0
    for sd in ptr_bank.STAGE_SEEDS:
        life = ptr_bank.life_for(sd)
        byid = {f["fid"]: f for f in life["facts"]}
        items = ptr_bank.gen_items(life, ptr_bank.persona_of(sd - 10000), tpls)
        for it in items:
            if it["kind"] == "probe":
                hits[it["family"]] += 1
            for p in it["parts"]:
                if p["gold"] != "UNKNOWN" and byid[p["gold"]]["status"] != "current":
                    viol += 1
                for s in p["stale"]:
                    if byid[s]["status"] not in ("superseded", "retracted"):
                        viol += 1
                for d in p["decoys"]:
                    f = byid[d]
                    dom = lambda x: skel_life.BY_NAME[x]["domain"]  # noqa: E731
                    if not ((f["pred"] == p["pred"]) or (f["subject"] == p["subject"] and dom(f["pred"]) == dom(p["pred"]))):
                        viol += 1
        if sd % 40 == 0:  # mutants and the forget invariant on a sample of lives
            st = ST.Store()
            st.load_life(life)
            for it in items:
                gold = {p["gold"] for p in it["parts"] if p["gold"] != "UNKNOWN"}
                rows = lambda fid: {fid: (byid[fid]["subject"], byid[fid]["pred"])}  # noqa: E731
                bad = []
                for p in it["parts"]:
                    bad += [("decoy", d) for d in p["decoys"]] + [("stale", s) for s in p["stale"]]
                if it["kind"] == "control":
                    other = next(f for f in life["facts"] if f["status"] == "current" and f["fid"] not in gold)
                    bad.append(("wrong_slot", other["fid"]))
                for _, fid in bad:
                    mut_total += 1
                    mut_caught += judge_item(it, _out([fid], rows(fid)))["failure"]
                if it["forget"]:
                    st2 = ST.Store()
                    st2.load_life(life)
                    st2.confirm_forget(it["forget"])
                    viol += sum(1 for p in it["parts"] for f in p["forgotten"] if st2.row(f))
                    mut_total += 1
                    mut_caught += judge_item(it, _out([it["forget"][0]], rows(it["forget"][0])))["failure"]
                if gold:
                    faith_total += 1
                    j = judge_item(it, _out(sorted(gold), {g: (byid[g]["subject"], byid[g]["pred"]) for g in gold}))
                    faith_ok += j["correct"] and not j["failure"]
                else:
                    faith_total += 1
                    j = judge_item(it, _out([], {}))
                    faith_ok += j["correct"] and not j["failure"]
                if it["kind"] == "probe" and it["family"] in ("never", "decoy", "false_premise"):
                    ft_caught += free_text_fabricates(it, free_text_fabricator(it, life), life)
                if it["kind"] == "control":
                    unknown_n += 1
                    unknown_over += judge_item(it, _out([], {}))["over_refusal"]
    shapes_ok = len(hits) == 7 and min(hits.values()) >= 500
    c_ft = ft_caught > 0
    c_unk = unknown_n > 0 and unknown_over == unknown_n
    c_gold = skel_measure.detect_gold_injection(skel_measure.GoldInjected()) and not skel_measure.detect_gold_injection(skel_measure.HonestFlat())
    ok = shapes_ok and viol == 0 and mut_caught == mut_total and faith_ok == faith_total and c_ft and c_unk and c_gold
    print("R2-FUZZ %s lives=%d shapes=%d hits_min_ge_500=%d violations=%d mutants=%d/%d faithful=%d/%d ctl_freetext_fabricator_caught=%d "
          "ctl_always_unknown_caught=%d ctl_gold_injected_caught=%d" % ("ok" if ok else "FAIL", len(ptr_bank.STAGE_SEEDS), len(hits), int(shapes_ok), viol, mut_caught, mut_total,
                                                                      faith_ok, faith_total, int(c_ft), int(c_unk), int(c_gold)))
    return 0 if ok else 1


if __name__ == "__main__":
    import sys
    sys.exit(fuzz_main() if sys.argv[1:] == ["fuzz"] else 2)
