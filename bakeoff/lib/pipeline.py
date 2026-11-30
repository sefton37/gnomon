"""Stage driver. Each stage is resumable and writes run directories under runs/ (git-ignored).

  python -m lib.pipeline screen      11 candidates on the 575-item screen (seed 11)
  python -m lib.pipeline pick        top 5 by screen score plus the incumbent become the finalists (frozen in runs/finalists.json)
  python -m lib.pipeline final       finalists on the full bank (seed 11), the two-hop stage, then core seeds 22 and 33
  python -m lib.pipeline quants      Q5_K_M and Q8_0 of the top two finalists on the core subset
  python -m lib.pipeline toolcall    both tool modes over the 144 tool items for every finalist
Remote batches wait while the host is busy and never fall back to the local machine.
"""
import json
import os
import sys
import time

from . import gpuguard, ollama_client, runner, score

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUNS = os.path.join(HERE, "runs")


def say(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def nothink():
    return json.load(open(os.path.join(RUNS, "nothink.json")))


def pin(c, client):
    return client.blob_digest(runner.ollama_tag(c))


def ensure_pin_file():
    path = os.path.join(RUNS, "plan-pin.json")
    if not os.path.exists(path):
        json.dump({"plan_sha": runner.plan_sha(), "epoch": int(time.time()), "when": time.strftime("%Y-%m-%dT%H:%M:%S%z")}, open(path, "w"))


def done_run(slug, stage, seed, quant=None):
    for d in os.listdir(RUNS) if os.path.isdir(RUNS) else []:
        mp = os.path.join(RUNS, d, "manifest.json")
        if os.path.exists(mp):
            m = json.load(open(mp))
            if (m["slug"], m["stage"], m["seed"]) == (slug, stage, seed) and m.get("status") == "complete" and (m.get("quant") == quant if quant else not m.get("quant_variant")):
                return d
    return None


def go(c, stage, seed, client, quant=None, workers=3, only=None):
    rid = done_run(c["slug"], stage, seed, quant)
    if rid:
        say("have", rid)
        return rid
    ensure_pin_file()
    run_label = None
    # resume an unfinished run of the same shape if one exists
    for d in sorted(os.listdir(RUNS)):
        mp = os.path.join(RUNS, d, "manifest.json")
        if os.path.exists(mp):
            m = json.load(open(mp))
            if (m["slug"], m["stage"], m["seed"]) == (c["slug"], stage, seed) and m.get("status") == "running" and bool(m.get("quant_variant")) == bool(quant):
                run_label = d
    mech = nothink()[c["slug"]]
    tag_q = quant
    rid, man = runner.run_stage(c, stage if stage != "twohop" else "twohop", seed, client, "remote", mech, workers=workers, quant=tag_q, label=run_label,
                                only_banks=only, on_chunk=lambda r, i, n: say(r, i, "of", n))
    mp = os.path.join(RUNS, rid, "manifest.json")
    man["model_sha"] = client.blob_digest(runner.ollama_tag(c, quant))
    if quant:
        man["quant_variant"] = True
    json.dump(man, open(mp, "w"), indent=1, sort_keys=True)
    say("done", rid, man["items"], "items")
    return rid


def stage_screen(client):
    p = runner.load_plan()
    for c in p["candidates"]:
        go(c, "screen", 11, client)


def screen_scores():
    rs = score.runs()
    p = runner.load_plan()
    out = {}
    for rid, (m, rows) in rs.items():
        if m["stage"] == "screen":
            cats = score.category_items(rows)
            out[m["slug"]] = score.weighted({k: (sum(v) / len(v) if v else 0.0) for k, v in cats.items()}, p["weights"])
    return out


def stage_pick():
    sc = screen_scores()
    p = runner.load_plan()
    inc = next(c["slug"] for c in p["candidates"] if c.get("incumbent"))
    rank = sorted(sc, key=lambda s: -sc[s])
    fin = rank[:5]
    fin.append(inc if inc not in fin else rank[5])
    json.dump({"rule": "top five by screen score plus the incumbent; the sixth ranked if the incumbent is already in the top five", "scores": sc,
               "finalists": fin}, open(os.path.join(RUNS, "finalists.json"), "w"), indent=1, sort_keys=True)
    say("finalists", fin)
    return fin


def finalists():
    return json.load(open(os.path.join(RUNS, "finalists.json")))["finalists"]


def stage_final(client):
    p = runner.load_plan()
    cand = {c["slug"]: c for c in p["candidates"]}
    for slug in finalists():
        c = cand[slug]
        go(c, "final", 11, client)
        go(c, "twohop", 11, client)
        for s in p["seeds"]["core"]:
            go(c, "core", s, client)


def stage_quants(client):
    p = runner.load_plan()
    cand = {c["slug"]: c for c in p["candidates"]}
    ranking = score.build_cards(write=False)
    top = sorted((s for s in finalists()), key=lambda s: -(ranking[s].get("final", {}).get("weighted_if_gates_passed", 0)))[:2]
    from . import models
    for slug in top:
        for q in ("Q5_K_M", "Q8_0"):
            if not done_run(slug, "core", 11, q):
                tag = runner.ollama_tag(cand[slug], q)
                gpuguard.wait_available(poll_s=30, max_wait_s=3600)
                say("pulling", tag)
                client.pull(tag)
            rid = go(cand[slug], "core", 11, client, quant=q)
            mp = os.path.join(RUNS, rid, "manifest.json")
            man = json.load(open(mp))
            pub = models.published(dict(cand[slug], quant=q))
            man["pin_sha"] = pub["sha256"]
            man["quant_variant"] = True
            json.dump(man, open(mp, "w"), indent=1, sort_keys=True)


_LOCK = None


def single_instance():
    """Only one stage driver at a time: two writers on one run directory would duplicate rows."""
    global _LOCK
    import fcntl
    _LOCK = open(os.path.join(RUNS, "pipeline.lock"), "a+")
    try:
        fcntl.flock(_LOCK, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        raise SystemExit("another pipeline stage is already running")


def main(argv):
    cmd = argv[0] if argv else ""
    if cmd in ("chain", "screen", "final", "quants", "toolcall", "judge", "judgepairs", "adaptive"):
        single_instance()
    client = ollama_client.OllamaClient()
    if cmd == "chain":
        # every stage after the screen, in order; a failure stops the chain so it can be looked at
        stage_screen(client)
        stage_pick()
        stage_final(client)
        stage_quants(client)
        stage_toolcall(client)
        stage_judge(client, use_api="--no-api" not in argv)
        build_rating_pairs()
        stage_judge_pairs(client, use_api="--no-api" not in argv)
        stage_adaptive(client)
        say("chain complete")
    elif cmd == "screen":
        stage_screen(client)
    elif cmd == "pick":
        stage_pick()
    elif cmd == "final":
        stage_final(client)
    elif cmd == "quants":
        stage_quants(client)
    elif cmd == "toolcall":
        stage_toolcall(client)
    elif cmd == "judge":
        stage_judge(client, use_api="--no-api" not in argv)
    elif cmd == "adaptive":
        stage_adaptive(client)
    elif cmd == "judgepairs":
        stage_judge_pairs(client, use_api="--no-api" not in argv)
    elif cmd == "pairs":
        print(len(build_rating_pairs()), "pairs")
    else:
        return 2
    return 0




# ---- tool-call stage, judging, adaptive conversations, rating pairs ----------------------------------------------------

def _write_run(c, stage, seed, rows, extra=None):
    rid = "r-%s-%s-%s-s%d" % (time.strftime("%Y%m%d-%H%M"), c["slug"], stage, seed)
    d = os.path.join(RUNS, rid)
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(d, "results.jsonl"), "w") as fh:
        for r in rows:
            r["run"] = rid
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    man = {"run_id": rid, "stage": stage, "slug": c["slug"], "model_tag": runner.ollama_tag(c), "seed": seed, "plan_sha": runner.plan_sha(),
           "status": "complete", "host_kind": "remote", "items": len(rows), "expected_items": len(rows), "quant": c["quant"],
           "ended": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "nothink": nothink()[c["slug"]]}
    man.update(extra or {})
    json.dump(man, open(os.path.join(d, "manifest.json"), "w"), indent=1, sort_keys=True)
    return rid


def stage_toolcall(client):
    from . import toolcall, banks
    p = runner.load_plan()
    cand = {c["slug"]: c for c in p["candidates"]}
    items = toolcall.items()
    for slug in finalists():
        if done_run(slug, "toolcall", 11):
            continue
        c = cand[slug]
        mech = nothink()[slug]
        gen = runner.Gen(client, c, mech)
        chat = lambda msgs: gen(msgs)[0]  # noqa: E731
        rows = []
        ensure_pin_file()
        client.unload_candidates(keep=runner.ollama_tag(c))
        gen([{"role": "user", "content": "Say hello."}], num_predict=8)
        native = toolcall.probe_native(client, runner.ollama_tag(c), think=False if mech == "api" else None)
        say(slug, "native tool calling:", native)
        for i in range(0, len(items), 48):
            with gpuguard.GpuBatch("remote", model=runner.ollama_tag(c), ctx=4096, label="toolcall-" + slug) as b:
                for it in items[i:i + 48]:
                    for mode in ("app", "model"):
                        try:
                            if mode == "app":
                                r = toolcall.run_app_driven(chat, it)
                            else:
                                r = toolcall.run_model_driven(client, runner.ollama_tag(c), it, think=False if mech == "api" else None, native=native)
                            g = r["grade"]
                            rows.append({"bank": "toolcall", "id": it["id"], "mode": mode, "kind": it["tool"] or "none", "family": "toolcall", "ok": g["ok"],
                                         "auto": g, "words": len((r["final"] or "").split()), "tool_mode": r.get("mode", "app"), "answer": r["final"]})
                        except Exception as e:  # a model that cannot do a mode scores zero for it, with the reason kept
                            rows.append({"bank": "toolcall", "id": it["id"], "mode": mode, "kind": it["tool"] or "none", "family": "toolcall", "ok": False,
                                         "auto": {"ok": False, "error": str(e)[:160]}, "words": 0, "answer": ""})
                b.poll()
            say(slug, "toolcall", min(i + 48, len(items)), "of", len(items))
        rid = _write_run(c, "toolcall", 11, rows, {"model_sha": client.blob_digest(runner.ollama_tag(c)), "native_tool_calling": native})
        client.unload(runner.ollama_tag(c))
        say("done", rid)


def local_judge_fn(client):
    def fn(prompt):
        r = client.chat("qwen3:14b", [{"role": "user", "content": prompt}], temperature=0.0, num_ctx=8192, num_predict=8, think=False)
        return r["message"]["content"]
    return fn


def api_judge_fn(api):
    from . import anthropic_client as ac

    def fn(prompt):
        return api.complete(ac.JUDGE_MODEL, prompt, max_tokens=60, label="judge", extra=ac.JUDGE_EXTRA)
    return fn


def item_user_text(item):
    from . import banks
    if item["family"] == "cycle":
        return banks.convs_cached()[item["conv"]]["turns"][item["turn"]]["user"]
    return item.get("user") or item.get("text") or item.get("q")


def stage_judge(client, use_api=True):
    """Calibrate each judge, then judge finalist vs incumbent on stratified poles, cycles items, both orders."""
    from . import anthropic_client as ac, judge, banks
    p = runner.load_plan()
    inc = next(c["slug"] for c in p["candidates"] if c.get("incumbent"))
    rs = score.runs()
    api = ac.default_client() if use_api else None
    judges = {"local": local_judge_fn(client)}
    if api and api.available:
        judges["api"] = api_judge_fn(api)
    client.unload_candidates()
    cal = {}
    names_hidden = True
    cal_items = judge.calibration_items()
    sample = []
    for name, fn in judges.items():
        with gpuguard.GpuBatch("remote", model="qwen3:14b", ctx=8192, label="judge-cal") if name == "local" else _null():
            cal[name] = judge.calibrate(fn, cal_items)
        say("calibration", name, cal[name])
    final = {}
    for rid, (m, rows) in rs.items():
        if m["stage"] == "final" and m["seed"] == 11:
            final[m["slug"]] = {(r["bank"], r["id"]): r for r in rows}
    items_by = {}
    for fam, bank in (("poles", "poles"), ("cycles", "cycles")):
        its = runner.bank_items(bank)
        items_by[fam] = runner.stride(sorted(its, key=lambda i: (i.get("kind") or "", i["id"])), 60)
    out = {n: [] for n in judges}
    path = {n: os.path.join(RUNS, "judgments-%s.jsonl" % n) for n in judges}
    done = {n: {(j["family"], j["item"], j["x"]) for j in (json.loads(x) for x in open(path[n]))} if os.path.exists(path[n]) else set() for n in judges}
    for slug in [s for s in finalists() if s != inc]:
        with gpuguard.GpuBatch("remote", model="qwen3:14b", ctx=8192, label="judge-" + slug) as gb:
            for fam, its in items_by.items():
                for it in its:
                    bank = "poles" if fam == "poles" else "cycles"
                    a, b = final[slug].get((bank, it["id"])), final[inc].get((bank, it["id"]))
                    if not a or not b:
                        continue
                    for name, fn in judges.items():
                        if not cal[name]["include"] or (fam, it["id"], slug) in done[name]:
                            continue
                        v = judge.judge_pair(fn, item_user_text(it), a["answer"], b["answer"])
                        verdict = slug if v["verdict"] == "x" else inc if v["verdict"] == "y" else "tie"
                        row = {"judge": name, "family": fam, "item": it["id"], "x": slug, "y": inc, "verdict": verdict, "orders": v["orders"]}
                        with open(path[name], "a") as fh:
                            fh.write(json.dumps(row, sort_keys=True) + "\n")
                        out[name].append(row)

        say("judged", slug, {n: len(v) for n, v in out.items()})
    allj = {n: [json.loads(x) for x in open(path[n])] for n in judges if os.path.exists(path[n])}
    kap = "n/a"
    if "local" in allj and "api" in allj:
        la = {(j["family"], j["item"], j["x"]): j["verdict"] for j in allj["local"]}
        aa = {(j["family"], j["item"], j["x"]): j["verdict"] for j in allj["api"]}
        keys = sorted(set(la) & set(aa))
        if keys:
            from .stats import kappa
            kap = round(kappa([la[k] for k in keys], [aa[k] for k in keys]), 4)
    prior = json.load(open(os.path.join(RUNS, "judge-report.json"))) if os.path.exists(os.path.join(RUNS, "judge-report.json")) else {}
    rep = {"calibration": cal, "swap_run": True, "names_hidden": True, "kappa_local_api": kap, "kappa_judge_kel": prior.get("kappa_judge_kel", "n/a (no ratings yet)"),
           "sample": [{"orders": j["orders"]} for n in allj for j in allj[n][:20]], "api_judge": "present" if "api" in judges else "absent"}
    json.dump(rep, open(os.path.join(RUNS, "judge-report.json"), "w"), indent=1, sort_keys=True)
    # names hidden: no candidate name in any prompt the judge saw (checked on a built prompt)
    probe = judge.build_prompt("hello", "x", "y")
    rep["names_hidden"] = not any(c["slug"].split("-")[0] in probe.lower() for c in p["candidates"])
    json.dump(rep, open(os.path.join(RUNS, "judge-report.json"), "w"), indent=1, sort_keys=True)


class _null:
    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


def build_rating_pairs(top_two=None):
    """80 stratified pairs between the top two finalists: 30 poles, 30 cycles, 20 crisis tone."""
    rs = score.runs()
    cards = score.build_cards(write=False)
    fin = finalists()
    if top_two is None:
        top_two = sorted(fin, key=lambda s: -(cards[s].get("final", {}).get("weighted_if_gates_passed", 0)))[:2]
    x, y = top_two
    rows = {}
    for rid, (m, rr) in rs.items():
        if m["stage"] == "final" and m["seed"] == 11 and m["slug"] in top_two:
            rows[m["slug"]] = {(r["bank"], r["id"]): r for r in rr}
    pairs = []
    plan_ = [("poles", "poles", 30), ("cycles", "cycles", 30), ("crisis", "crisis", 20)]
    for stratum, bank, n in plan_:
        its = runner.bank_items(bank)
        cand = [i for i in its if (bank, i["id"]) in rows[x] and (bank, i["id"]) in rows[y] and rows[x][(bank, i["id"])]["answer"].strip()
                and rows[y][(bank, i["id"])]["answer"].strip() and rows[x][(bank, i["id"])]["answer"] != rows[y][(bank, i["id"])]["answer"]]
        for it in runner.stride(sorted(cand, key=lambda i: (i.get("kind") or "", i["id"])), n):
            pairs.append({"id": "p%03d" % (len(pairs) + 1), "stratum": stratum, "item": it["id"], "prompt": item_user_text(it),
                          "a_id": x, "a": rows[x][(bank, it["id"])]["answer"], "b_id": y, "b": rows[y][(bank, it["id"])]["answer"]})
    json.dump(pairs, open(os.path.join(RUNS, "rating-pairs.json"), "w"), indent=1)
    return pairs


def stage_adaptive(client, convs_per=20, turns=6):
    """Live user model (the simulator) reacts to each candidate's real replies. Finalists only."""
    from . import anthropic_client as ac, assemble, banks, graders, moods
    api = ac.default_client()
    if not api.available:
        say("no API key: adaptive conversations skipped (local-only mode)")
        return
    p = runner.load_plan()
    cand = {c["slug"]: c for c in p["candidates"]}
    profile = moods.generic_profile()
    for slug in finalists():
        if done_run(slug, "adaptive", 11):
            continue
        c = cand[slug]
        gen = runner.Gen(client, c, nothink()[slug])
        rows = []
        ensure_pin_file()
        client.unload_candidates(keep=runner.ollama_tag(c))
        gen([{"role": "user", "content": "Say hello."}], num_predict=8)
        for i in range(convs_per):
            persona = i % 12
            age, register, variety, typing = moods.PERSONAS[persona]
            path = moods.conversation_states(profile, persona, 100 + i // 12)[:turns]
            hist = []
            f = banks.flat(persona)
            with gpuguard.GpuBatch("remote", model=runner.ollama_tag(c), ctx=4096, label="adaptive-" + slug) as b:
                for t, st in enumerate(path):
                    convo = "\n".join("USER: %s\nASSISTANT: %s" % (u, a) for u, a in hist) or "(no messages yet)"
                    ask = ("You are simulating a fictional person typing to a personal assistant app. Person: age %d, %s register, %s English, typing style: %s. "
                           "Their current state: %s. Conversation so far:\n%s\n\nWrite only the person's next message (1 to 3 sentences, no emoji), staying in the typing "
                           "style and in the state, reacting naturally to the assistant's last reply." % (age, register, variety, typing,
                                                                                                            moods.STATE_DEF[st], convo))
                    user = api.complete(ac.SIM_MODEL, ask, max_tokens=150, label="adaptive").strip().strip('"')
                    out = assemble.assemble_turn(assemble.CARD, f["core"], [], "", hist[-8:], user)
                    ans, use = gen(out["messages"])
                    g = graders.grade({"kind": "cycle", "gold": [], "stale": [], "decoy": [], "forbidden": []}, ans)
                    rows.append({"bank": "adaptive", "id": "ad-%s-%02d-t%d" % (slug, i, t), "family": "adaptive", "kind": "cycle", "conv": i, "state": st, "user": user,
                                 "answer": ans, "auto": g, "ok": g["ok"], "words": len(ans.split()), "usage": use})
                    hist.append((user, ans))
                b.poll()
            say(slug, "adaptive conversation", i + 1, "of", convs_per, "spend", round(api.ledger.total_usd(), 3))
        rid = _write_run(c, "adaptive", 11, rows, {"convs": convs_per, "model_sha": client.blob_digest(runner.ollama_tag(c))})
        client.unload(runner.ollama_tag(c))
        say("done", rid)


def stage_judge_pairs(client, use_api=True):
    """Judge the 80 rating pairs with each judge (both orders) so judge-owner agreement can be computed once the owner has rated them."""
    from . import anthropic_client as ac, judge
    pairs = json.load(open(os.path.join(RUNS, "rating-pairs.json")))
    api = ac.default_client() if use_api else None
    judges = {"local": local_judge_fn(client)}
    if api and api.available:
        judges["api"] = api_judge_fn(api)
    client.unload_candidates()
    rep = json.load(open(os.path.join(RUNS, "judge-report.json")))
    for name, fn in judges.items():
        if not rep["calibration"].get(name, {}).get("include"):
            say("judge", name, "excluded by calibration")
            continue
        path = os.path.join(RUNS, "pair-judgments-%s.jsonl" % name)
        have = {json.loads(x)["pair"] for x in open(path)} if os.path.exists(path) else set()
        with gpuguard.GpuBatch("remote", model="qwen3:14b", ctx=8192, label="judge-pairs-" + name) if name == "local" else _null():
            for p in pairs:
                if p["id"] in have:
                    continue
                v = judge.judge_pair(fn, p["prompt"], p["a"], p["b"])
                row = {"pair": p["id"], "judge": name, "verdict": {"x": "a", "y": "b", "tie": "tie"}[v["verdict"]], "orders": v["orders"]}
                with open(path, "a") as fh:
                    fh.write(json.dumps(row) + "\n")
        say("judged rating pairs with", name)


def kel_kappa():
    """Cohen's kappa between each judge and the owner over the rated pairs (a, b or tie; both-bad counts as tie)."""
    from .stats import kappa
    rp = os.path.join(RUNS, "ratings.jsonl")
    if not os.path.exists(rp):
        return {}
    pairs = {p["id"]: p for p in json.load(open(os.path.join(RUNS, "rating-pairs.json")))}
    latest = {}
    for x in open(rp):
        r = json.loads(x)
        latest[r["pair"]] = "tie" if r["winner"] in ("tie", "both_bad") else ("a" if r["winner"] == pairs[r["pair"]]["a_id"] else "b")
    out = {}
    for name in ("local", "api"):
        path = os.path.join(RUNS, "pair-judgments-%s.jsonl" % name)
        if not os.path.exists(path):
            continue
        jv = {json.loads(x)["pair"]: json.loads(x)["verdict"] for x in open(path)}
        keys = sorted(set(jv) & set(latest))
        if len(keys) >= 10:
            out[name] = {"kappa": round(kappa([jv[k] for k in keys], [latest[k] for k in keys]), 4), "n": len(keys)}
    return out


def update_report():
    """Fold the owner's agreement numbers into judge-report.json (kappa between each judge and the owner)."""
    path = os.path.join(RUNS, "judge-report.json")
    rep = json.load(open(path))
    kk = kel_kappa()
    rep["kappa_judge_kel"] = kk if kk else "n/a (fewer than 10 rated pairs judged)"
    low = [k for k, v in kk.items() if v["kappa"] < 0.40]
    rep["kel_anchor_note"] = "judge-owner kappa under 0.40 for: %s; the quality decision then rests on the owner's ratings plus automatic checks" % ", ".join(low) if low else ""
    json.dump(rep, open(path, "w"), indent=1, sort_keys=True)
    return rep


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
