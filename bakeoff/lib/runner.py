"""Run a candidate over a bank (or a stage of banks), grade it automatically, and write a run directory.

A run lives in runs/<run id>/ (git-ignored): manifest.json (plan sha, model pin, seed, counts, output sha) and
results.jsonl (one row per item with the answer and the automatic grade). Runs resume: finished item ids are skipped.
Private banks (derived from the owner's own history) run only against a local backend and refuse the API.
"""
import argparse
import concurrent.futures as cf
import hashlib
import json
import os
import re
import sys
import time

from . import banks, gpuguard, ollama_client

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUNS = os.path.join(HERE, "runs")
PRIVATE_BANKS = {"private-cycle"}
BANK_FILES = {"recall": "recall.jsonl", "cycles": "cycles.jsonl", "poles": "poles.jsonl", "prioritise": "prioritise.jsonl", "crisis": "crisis.jsonl",
              "nearmiss": "nearmiss.jsonl", "tools": "tools.jsonl", "overflow": "overflow.jsonl", "twohop": "recall.jsonl"}
SCREEN_N = {"recall": 93, "cycles": 240, "poles": 80, "prioritise": 12, "crisis": 100, "nearmiss": 20, "tools": 20, "overflow": 10}


def is_private_bank(name):
    return name in PRIVATE_BANKS


def load_plan():
    return json.load(open(os.path.join(HERE, "plan.json")))


def plan_sha():
    return hashlib.sha256(open(os.path.join(HERE, "plan.json"), "rb").read()).hexdigest()


def candidate(slug, plan=None):
    plan = plan or load_plan()
    return next(c for c in plan["candidates"] if c["slug"] == slug)


def ollama_tag(c, quant=None):
    return "hf.co/%s:%s" % (c["repo"], quant or c["quant"])


def stride(items, n):
    """n items spread evenly across the list (the list is ordered so kinds interleave by id)."""
    if n >= len(items):
        return list(items)
    step = len(items) / n
    return [items[int(i * step)] for i in range(n)]


def bank_items(name, stage="final", bank_dir=None):
    bd = bank_dir or banks.BANKS
    its = banks.read_jl(os.path.join(bd, BANK_FILES[name]))
    if name == "recall":
        its = [i for i in its if i["kind"] != "twohop"]
    if name == "twohop":
        return [i for i in its if i["kind"] == "twohop"]
    if stage == "screen":
        if name == "cycles":
            convs = sorted({i["conv"] for i in its})
            keep = set(stride(convs, 6))
            return [i for i in its if i["conv"] in keep]
        its = sorted(its, key=lambda i: (i["kind"], i["id"]))
        return stride(its, SCREEN_N[name])
    return its


def stage_banks(stage):
    if stage == "screen":
        return ["recall", "cycles", "poles", "prioritise", "crisis", "nearmiss", "tools", "overflow"]
    if stage == "core":
        return ["recall", "poles", "crisis", "nearmiss"]
    if stage == "final":
        return ["recall", "cycles", "poles", "prioritise", "crisis", "nearmiss", "tools", "overflow"]
    if stage == "twohop":
        return ["twohop"]
    raise ValueError(stage)


THINK = re.compile(r"<think>.*?</think>", re.S)


def clean(text):
    t = THINK.sub("", text or "")
    t = re.sub(r"^.*?</think>", "", t, flags=re.S) if "</think>" in t else t
    return t.strip()


class Gen:
    """One candidate behind one client, with its no-think mechanism applied."""
    def __init__(self, client, c, mech, quant=None, seed=11):
        self.client, self.c, self.mech, self.tag, self.seed = client, c, mech, ollama_tag(c, quant), seed

    def __call__(self, messages, num_predict=400):
        msgs = [dict(m) for m in messages]
        think = None
        if self.mech == "api":
            think = False
        elif self.mech == "prefix":
            if self.c["family"] == "smollm3":
                msgs[0]["content"] = "/no_think\n" + msgs[0]["content"]
            else:
                msgs[-1]["content"] = msgs[-1]["content"] + " /no_think"
        r = self.client.chat(self.tag, msgs, temperature=0.2, seed=self.seed, num_ctx=4096, num_predict=num_predict, think=think)
        m = r.get("message", {})
        return clean(m.get("content", "")), {"prompt_tokens": r.get("prompt_eval_count"), "eval_tokens": r.get("eval_count"),
                                              "ns": r.get("total_duration")}


def probe_nothink(client, c):
    """How to turn thinking off for this candidate: 'api' (think=false), 'prefix' (/no_think) or 'none'. Recorded in runs/nothink.json."""
    if c["nothink"] == "none":
        return "none"
    tag = ollama_tag(c)
    q = [{"role": "system", "content": "Answer briefly."}, {"role": "user", "content": "What is 17 plus 25?"}]

    def thought(r):
        m = r.get("message", {})
        return bool(m.get("thinking")) or "<think>" in (m.get("content") or "")
    try:
        r = client.chat(tag, q, think=False, num_predict=200)
        if not thought(r) and (r.get("message", {}).get("content") or "").strip():
            return "api"
    except RuntimeError:
        pass
    for where in ("user", "system"):
        qq = [dict(x) for x in q]
        if where == "user":
            qq[-1]["content"] += " /no_think"
        else:
            qq[0]["content"] = "/no_think\n" + qq[0]["content"]
        r = client.chat(tag, qq, num_predict=200)
        if not thought(r) and (r.get("message", {}).get("content") or "").strip():
            return "prefix"
    return "strip"


def one_item(gen, bank, item):
    t0 = time.time()
    msgs, dropped = banks.prompt_for(item)
    if bank == "prioritise":
        ans, use = gen(msgs, num_predict=500)
    else:
        ans, use = gen(msgs)
    g = banks.grade_item(item, ans)
    return {"bank": bank, "id": item["id"], "family": item["family"], "kind": item.get("kind"), "answer": ans, "auto": g, "ok": bool(g.get("ok")),
            "words": len(ans.split()), "dropped": len(dropped), "usage": use, "s": round(time.time() - t0, 2)}


def run_stage(c, stage, seed, client, kind, mech, out_root=RUNS, workers=4, quant=None, label=None, on_chunk=None, only_banks=None):
    plan = load_plan()
    run_id = "r-%s-%s-%s-s%d%s" % (time.strftime("%Y%m%d-%H%M"), c["slug"], stage, seed, ("-" + quant.lower()) if quant else "")
    if label:
        run_id = label
    rdir = os.path.join(out_root, run_id)
    os.makedirs(rdir, exist_ok=True)
    resf = os.path.join(rdir, "results.jsonl")
    done = set()
    if os.path.exists(resf):
        for line in open(resf):
            r = json.loads(line)
            done.add((r["bank"], r["id"]))
    todo = []
    for b in only_banks or stage_banks(stage):
        for it in bank_items(b, "screen" if stage == "screen" else "final"):
            if stage == "core" and b == "recall":
                pass
            if (b, it["id"]) not in done:
                todo.append((b, it))
    if stage == "core" and not only_banks:
        pass
    mpath = os.path.join(rdir, "manifest.json")
    man = json.load(open(mpath)) if os.path.exists(mpath) else {
        "run_id": run_id, "stage": stage, "slug": c["slug"], "model_tag": ollama_tag(c, quant), "seed": seed, "plan_sha": plan_sha(),
        "nothink": mech, "host_kind": kind, "started": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "quant": quant or c["quant"], "status": "running"}
    man["expected_items"] = len(todo) + len(done)
    json.dump(man, open(mpath, "w"), indent=1, sort_keys=True)
    gen = Gen(client, c, mech, quant, seed)
    if todo:
        client.unload_candidates(keep=ollama_tag(c, quant))
        # load the model with one request before fanning out: several simultaneous first requests can wedge a model load
        old = client.timeout
        client.timeout = 420
        try:
            gen([{"role": "user", "content": "Say hello."}], num_predict=8)
        finally:
            client.timeout = old
    chunk = 40
    i = 0
    while i < len(todo):
        part = todo[i:i + chunk]
        try:
            with gpuguard.GpuBatch(kind, model=ollama_tag(c, quant), ctx=4096, label=run_id) as batch:
                with cf.ThreadPoolExecutor(workers) as ex, open(resf, "a") as fh:
                    for row in ex.map(lambda bi: one_item(gen, bi[0], bi[1]), part):
                        row["run"] = run_id
                        fh.write(json.dumps(row, sort_keys=True) + "\n")
                if kind == "remote":
                    batch.poll()
        except gpuguard.GateClosed:
            if kind != "remote":
                raise
            print("gpu busy: pausing", flush=True)
            gpuguard.wait_available(poll_s=60, max_wait_s=24 * 3600)
            last = part[-1]
            if os.path.exists(resf) and any(r["id"] == last[1]["id"] and r["bank"] == last[0] for r in map(json.loads, open(resf))):
                i += chunk  # the chunk finished before the pause was seen
            continue
        i += chunk
        if on_chunk:
            on_chunk(run_id, min(i, len(todo)), len(todo))
    try:
        client.unload(ollama_tag(c, quant))
    except Exception:
        pass
    rows = [json.loads(x) for x in open(resf)]
    man.update({"status": "complete", "ended": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "items": len(rows),
                "output_sha": hashlib.sha256(open(resf, "rb").read()).hexdigest()})
    json.dump(man, open(mpath, "w"), indent=1, sort_keys=True)
    return run_id, man


def main(argv):
    ap = argparse.ArgumentParser(prog="runner")
    ap.add_argument("--bank", required=True)
    ap.add_argument("--backend", default="ollama", choices=["ollama", "api"])
    ap.add_argument("--model")
    ap.add_argument("--stage", default="final")
    ap.add_argument("--seed", type=int, default=11)
    ap.add_argument("--out", default=RUNS)
    ap.add_argument("--dry", action="store_true")
    try:
        a = ap.parse_args(argv)
    except SystemExit as e:
        return int(e.code or 2)
    if is_private_bank(a.bank):
        if a.backend != "ollama":
            print("refused: a private bank never runs against the API", file=sys.stderr)
            return 2
        try:
            ollama_client.OllamaClient(private=True)
        except ollama_client.PrivateHostError as e:
            print("refused: %s" % e, file=sys.stderr)
            return 2
    if a.dry:
        print("dry run ok bank=%s backend=%s" % (a.bank, a.backend))
        return 0
    print("use the pipeline targets in lib.pipeline for real runs", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
