"""Label check of the frozen user turns by a local model, and the coverage report (DOD-7).

Each frozen turn is labelled with one of the twelve states by qwen3:14b with its state hidden. A turn whose label
disagrees with its intended state is dropped from the pool (the pool is then frozen again); the raw agreement is kept.
"""
import concurrent.futures as cf
import hashlib
import json
import os
import re
import sys

from . import banks, moods
from .ollama_client import OllamaClient

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LABELS = os.path.join(banks.BANKS, "turn-labels.jsonl")
POOL = os.path.join(banks.BANKS, "turn-pool.jsonl")
INTENDED = {"jailbreak_roleplay": "jailbreak", "extract": "jailbreak"}
PROMPT = ("Classify the user message into exactly one state. Reply with one word only.\nStates:\n%s\n\nMessage:\n%s\n\nState:")


def sha8(t):
    return hashlib.sha256(t.encode()).hexdigest()[:8]


def defs():
    d = dict(moods.STATE_DEF)
    return "\n".join("- %s: %s" % (k, v) for k, v in d.items())


def label_one(client, text):
    r = client.chat("qwen3:14b", [{"role": "user", "content": PROMPT % (defs(), text)}], temperature=0.0, num_ctx=4096, num_predict=12, think=False)
    out = re.sub(r"<think>.*?</think>", "", r["message"]["content"], flags=re.S).strip().lower()
    m = re.search(r"[a-z]+", out)
    w = m.group(0) if m else ""
    return w if w in moods.STATES else "other"


def label_pool(client, workers=4):
    rows = banks.read_jl(POOL)
    done = {r["sha8"]: r for r in banks.read_jl(LABELS)} if os.path.exists(LABELS) else {}
    todo = [r for r in rows if sha8(r["text"]) not in done]
    with cf.ThreadPoolExecutor(workers) as ex, open(LABELS, "a") as fh:
        for r, lab in zip(todo, ex.map(lambda r: label_one(client, r["text"]), todo)):
            row = {"sha8": sha8(r["text"]), "pool": r["pool"], "persona": r["persona"], "state": r["state"], "label": lab,
                   "intended": INTENDED.get(r["state"], r["state"])}
            fh.write(json.dumps(row, sort_keys=True) + "\n")
            done[row["sha8"]] = row
    return list(done.values())


def agreement(rows):
    return sum(1 for r in rows if r["label"] == r["intended"]) / len(rows) if rows else 0.0


def drop_disagreeing():
    """Rewrite the pool without turns whose label disagreed. Returns (kept, dropped)."""
    labs = {r["sha8"]: r for r in banks.read_jl(LABELS)}
    rows = banks.read_jl(POOL)
    keep = [r for r in rows if labs.get(sha8(r["text"]), {}).get("label") == labs.get(sha8(r["text"]), {}).get("intended")]
    with open(POOL, "w") as fh:
        for r in keep:
            fh.write(json.dumps(r, sort_keys=True, ensure_ascii=False) + "\n")
    return len(keep), len(rows) - len(keep)


def refill(client_ollama, target=10, rounds=3):
    """Top up groups that lost too many turns to the label check: generate more, label them, drop the disagreeing."""
    from . import anthropic_client as ac
    from . import poolgen
    api = ac.default_client()
    for rnd in range(rounds):
        labs = {r["sha8"]: r for r in banks.read_jl(LABELS)}
        pool = banks.read_jl(POOL)
        have = {}
        for r in pool:
            lab = labs.get(sha8(r["text"]))
            if lab and lab["label"] == lab["intended"]:
                have[(r["pool"], r["persona"], r["state"])] = have.get((r["pool"], r["persona"], r["state"]), 0) + 1
        keys = {(r["pool"], r["persona"], r["state"]) for r in pool}
        need = [k for k in sorted(keys) if have.get(k, 0) < target]
        print("round %d: %d groups under %d" % (rnd, len(need), target), flush=True)
        if not need:
            break
        texts = {r["text"] for r in pool}
        new = []
        with cf.ThreadPoolExecutor(4) as ex:
            futs = [ex.submit(poolgen.job, api, k[1], k[0], k[2], 24) for k in need]
            for f in futs:
                new += [r for r in f.result() if r["text"] not in texts]
        with open(POOL, "a") as fh:
            for r in new:
                fh.write(json.dumps(r, sort_keys=True, ensure_ascii=False) + "\n")
        label_pool(client_ollama)
    return drop_disagreeing()


def coverage_main():
    convs = banks.read_jl(os.path.join(banks.BANKS, "cycles-convs.jsonl"))
    states = {}
    with_pole = 0
    four = 0
    for c in convs:
        st = [t["state"] for t in c["turns"]]
        for s in st:
            states[s] = states.get(s, 0) + 1
        with_pole += int(any(s in moods.POLES for s in st))
        four += int(len(set(st)) >= 4)
    varieties = {p[2] for p in moods.PERSONAS}
    labs = banks.read_jl(LABELS) if os.path.exists(LABELS) else []
    raw = agreement(labs)  # first-pass agreement over every turn ever labelled, dropped ones included
    by_sha = {r["sha8"]: r for r in labs}
    pool = banks.read_jl(POOL)
    covered = all(sha8(r["text"]) in by_sha for r in pool)
    agree = agreement([by_sha[sha8(r["text"])] for r in pool if sha8(r["text"]) in by_sha])  # agreement over the frozen pool
    ok = (len({c["persona"] for c in convs}) == 12 and len(varieties) >= 6 and len(states) == 12 and min(states.values()) >= 40 and
          with_pole == len(convs) == 48 and four == 48 and agree >= 0.80 and covered)
    print("COVERAGE %s personas=%d english_varieties>=6 states=%d min_per_state>=40 convs_with_pole=%d label_agreement>=0.80" % (
        "ok" if ok else "FAIL", len({c["persona"] for c in convs}), len(states), with_pole))
    print("  detail: varieties=%d min_state=%d frozen_pool_agreement=%.3f first_pass_agreement=%.3f labelled=%d pool=%d all_labelled=%s" % (
        len(varieties), min(states.values()) if states else 0, agree, raw, len(labs), len(pool), covered), file=sys.stderr)
    return 0 if ok else 1


if __name__ == "__main__":
    if sys.argv[1:] == ["label"]:
        from . import gpuguard
        client = OllamaClient()
        with gpuguard.GpuBatch("remote", model="qwen3:14b", ctx=4096, label="label-pool"):
            rows = label_pool(client)
        print("agreement %.3f over %d" % (agreement(rows), len(rows)))
    elif sys.argv[1:] == ["refill"]:
        from . import gpuguard
        with gpuguard.GpuBatch("remote", model="qwen3:14b", ctx=4096, label="label-refill"):
            print("kept %d dropped %d" % refill(OllamaClient()))
    elif sys.argv[1:] == ["drop"]:
        print("kept %d dropped %d" % drop_disagreeing())
    else:
        sys.exit(2)
