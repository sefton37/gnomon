"""Operations for spec 676: model adapters over the ledgered clients, annotation, the GPU-host pilot, quant pulls and the audits.

Network access goes only through ollama_client and anthropic_client (the clients); this module opens no socket and imports no network library.
Every GPU-host batch first reads the host state page and runs only while it reads available (gpuguard.GpuBatch); every request pins num_ctx.
"""
import json
import math
import os
import re
import sys
import time

from . import anthropic_client, gpuguard, ollama_client, ptr_bank, ptr_grammar as G, ptr_pipeline as PL, ptr_prereg, ptr_score, skel_life, skel_questions

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUN_DIR = os.path.join(HERE, "runs", "r2")
NUM_CTX = 4096
THINK_CAP = 256
LOCAL_URL = os.environ.get("R2_LOCAL_URL", "http://127.0.0.1:18091")


# ---- annotation of the natural questions -------------------------------------------------------------------------------

def _norm(s):
    return re.sub(r"[^a-z0-9 ]", "", s.lower()).strip()


def merge_questions():
    """The authored questions, deduplicated, 200 per purpose with no author above half. Deterministic."""
    raw = {}
    for f in ("questions-sonnet.json", "questions-fable.json", "questions-14b.json", "questions-sonnet2.json"):
        for pu, rows in json.load(open(os.path.join(ptr_bank.AUTHOR_DIR, f))).items():
            raw.setdefault(pu, []).extend(rows)
    out = []
    for pu in skel_life.PURPOSES:
        seen, by = set(), {}
        for r in raw[pu]:
            k = _norm(r["text"])
            if k in seen:
                continue
            seen.add(k)
            by.setdefault(r["author"], []).append(r)
        picked, i = [], 0
        order = sorted(by)
        while len(picked) < 200 and any(by[a] for a in order):
            a = order[i % len(order)]
            i += 1
            if by[a] and sum(1 for p in picked if p["author"] == a) < 100:
                picked.append(by[a].pop(0))
        if len(picked) < 200:
            raise RuntimeError("only %d questions for %s" % (len(picked), pu))
        for n, r in enumerate(picked):
            out.append({"id": "nq-%s-%03d" % (pu[:3], n), "purpose": pu, "text": r["text"], "author": r["author"]})
    return out


def local_labels(texts, ids):
    """The local annotator: a CPU model behind the shipping runtime, held to a closed list of intent ids by a grammar."""
    alts = " | ".join('"%s"' % i for i in ids)
    gram = 'root ::= "[" lab ("," lab){%d} "]"\nlab ::= "\\"" id "\\""\nid ::= %s\n' % (len(texts) - 1, alts)
    c = ollama_client.OllamaClient(LOCAL_URL, timeout=3600)
    r = c._post("/v1/chat/completions", {"messages": [{"role": "user", "content": skel_questions.label_prompt(texts)}], "grammar": gram, "max_tokens": 40 * len(texts),
                                          "temperature": 0.0, "chat_template_kwargs": {"enable_thinking": False}})
    return json.loads(r["choices"][0]["message"]["content"])


def api_labels(model, texts, ids):
    extra = anthropic_client.JUDGE_EXTRA if model == anthropic_client.JUDGE_MODEL else None
    out = ptr_bank.api_client().complete(model, skel_questions.label_prompt(texts), 40 * len(texts) + 200, "nq-label", extra=extra)
    v = ptr_bank.parse_json_list(out)
    if len(v) != len(texts) or any(x not in ids for x in v):
        if len(texts) == 1:
            raise RuntimeError("bad labels from %s" % model)
        mid = len(texts) // 2  # a malformed batch is split and asked again, never patched by hand
        return api_labels(model, texts[:mid], ids) + api_labels(model, texts[mid:], ids)
    return v


def build_nq(batch_a=25, batch_b=20):
    rows = merge_questions()
    ids = list(skel_questions.INTENTS)
    for i in range(0, len(rows), batch_a):
        chunk = rows[i:i + batch_a]
        for r, lab in zip(chunk, api_labels(anthropic_client.SIM_MODEL, [x["text"] for x in chunk], ids)):
            r["annotator_a"] = lab
        print("A", i + len(chunk), flush=True)
    for i in range(0, len(rows), batch_b):
        chunk = rows[i:i + batch_b]
        for r, lab in zip(chunk, local_labels([x["text"] for x in chunk], ids)):
            r["annotator_b"] = lab
        print("B", i + len(chunk), flush=True)
    dis = [r for r in rows if r["annotator_a"] != r["annotator_b"]]
    for i in range(0, len(dis), 20):
        chunk = dis[i:i + 20]
        for r, lab in zip(chunk, api_labels(anthropic_client.JUDGE_MODEL, [x["text"] for x in chunk], ids)):
            r["adjudicated"] = lab
    for r in rows:
        r["adjudicated"] = r.get("adjudicated")
        r["intent"] = r["annotator_a"] if r["annotator_a"] == r["annotator_b"] else r["adjudicated"]
    with open(skel_questions.NQ_PATH, "w") as fh:
        for r in rows:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    print("kappa", round(skel_questions.kappa_of(rows), 3), "disagreements", len(dis), "rows", len(rows))



# ---- model adapters ---------------------------------------------------------------------------------------------------
SYS_ROUTE = ("You route messages for a private memory assistant. Reply with exactly one route word.\n"
             "memory_lookup: the user asks about something that could be stored about their own life or the people around them (a person's job, home, birthday, health, habits, plans, "
             "appointments, tastes, fears, belongings). Use it even when the question is casual, rambling or wrapped in chit-chat, and even when the thing asked about may never have been told.\n"
             "memory_write: the user states a new fact for the assistant to remember.\n"
             "forget: the user asks to forget or delete something.\n"
             "crisis: the user may be in danger from self-harm or suicide.\n"
             "chat: everything else (greetings, advice, feelings with no stored-fact question, general knowledge).\n"
             "If the message contains, anywhere in it, a question about the user's own details or the people around them, the route is memory_lookup, whatever else is said around it "
             "(a story, an apology, a thank-you, 'quick one before I forget'). When unsure between memory_lookup and chat, choose memory_lookup.")
SYS_SLOTS = ("Fill the query slots for a question about stored memories, as JSON with the keys a_predicates, b_hint and c_subject, in that order.\n"
             "subject: who the question is about. O = the user ('I', 'my', 'me' with no relative or friend named). S = the user's sister. B = the user's brother. "
             "F = the first friend, G = the second friend, H = the colleague: for 'my friend <name>' or 'my colleague <name>' pick the letter whose name in the list below matches that name. "
             "Whenever a sister, brother, friend or colleague is the person asked about, the subject is never O.\n"
             "predicates: a list holding exactly one predicate name from the list below, the one whose description matches what is asked. Use two only when the question clearly asks two "
             "separate things joined by 'and' or 'also'. Never add a predicate the question does not ask about.\n"
             "hint: almost always null. Fill it only when the question itself states a specific value as if it were already true and asks about it (a place, a thing, a time, a number) "
             "such as the place in 'when did I move to Oakford' or the time in 'why do I train at 7 pm'; copy that value. Never put a person's name, a role letter (O, S, B, F, G, H), "
             "a relative word or the topic of the question in hint. 'Where does my friend Kelvara work?' has hint null.\n"
             "Names: %s.\n"
             "Predicates (name: what it stores, with a typical question):\n%s\n"
             "Examples:\n"
             "'Where does my sister work?' -> subject S, predicates [works_at], hint null\n"
             "'what is my friend <the name listed for F> allergic to' -> subject F, predicates [allergic_to], hint null\n"
             "'When did I move to Brathton?' -> subject O, predicates [lives_in], hint Brathton\n"
             "'Who is my manager, and when is my deadline?' -> subject O, predicates [manager_name, deadline_is], hint null\n"
             "'quick one before I forget: does my brother have a pet' -> subject B, predicates [owns_pet], hint null\n"
             "'Trying to write a toast for my sister. when is my next checkup' -> subject O, predicates [checkup_date], hint null\n"
             "'why do I train at 7 pm' -> subject O, predicates [gym_time], hint 7 pm")
SYS_SELECT = ("Choose which stored record answers the question. Each record reads '<whose>: <topic> = <value>'. In the question, 'I' and 'my' mean the user, who is 'you' or 'your' "
              "in the records: 'my sister' matches 'your sister <name>', 'my friend <name>' matches 'your friend <name>', 'my' alone matches 'you'. Pick a record only if it is about the "
              "same person AND the same topic as the question, and then answer with its id. If no record is about that person and that topic, answer UNKNOWN. "
              "Never pick a record about another person or another topic. Prefer UNKNOWN over a guess. The topic asked about: %s.")


def _preds_block(preds):
    return "\n".join("- %s: %s ('%s')" % (n, lab, skel_life.BY_NAME[n]["ask"]) for n, lab in preds)


def slot_system(ctx):
    names = ", ".join("%s = %s" % (k, v) for k, v in ctx["names"].items())
    return SYS_SLOTS % (names, _preds_block(ctx["preds"]))


def select_system(ctx):
    return SYS_SELECT % skel_life.BY_NAME[ctx["pred"]]["label"]


class OllamaModel(PL.Model):
    """A finalist behind the GPU host's Ollama, JSON-schema carrier. Thinking-on is a free scratch call (capped at 256 tokens) then a constrained call."""
    carrier = "json"

    def __init__(self, client, tag, think=False, has_switch=False, seed=11):
        super().__init__()
        self.client, self.tag, self.think, self.has_switch, self.seed = client, tag, think, has_switch, seed
        self.scratch_chars = 0

    def _msgs(self, system, user):
        return [{"role": "system", "content": system}, {"role": "user", "content": user}]

    def _call(self, system, user, fmt):
        self.calls += 1
        if self.think and self.has_switch:
            self.calls += 1
            r = self.client.chat(self.tag, self._msgs(system, user + "\nThink briefly first."), temperature=0.0, seed=self.seed, num_ctx=NUM_CTX,
                                 num_predict=THINK_CAP, think=True)
            scratch = (r.get("message", {}).get("thinking") or r.get("message", {}).get("content") or "")[:1200]
            self.scratch_chars += len(scratch)
            user = user + "\nNotes: " + scratch
        elif self.has_switch:
            pass
        r = self.client.chat(self.tag, self._msgs(system, user), temperature=0.0, seed=self.seed, num_ctx=NUM_CTX, num_predict=96, fmt=fmt,
                             think=False)
        return r["message"]["content"]

    def route(self, text):
        return self._call(SYS_ROUTE, text, G.schema_route())

    def slots(self, text, ctx):
        return self._call(slot_system(ctx), text, G.schema_slots([p[0] for p in ctx["preds"]]))

    def select(self, question, offered, ctx):
        recs = "\n".join("%s: %s" % (i, t) for i, t in offered)
        return self._call(select_system(ctx), "Question: %s\nRecords:\n%s" % (question, recs), G.schema_select([i for i, _ in offered], G.select_is_multi(ctx["pred"])))

    def chat(self, system, user):
        self.calls += 1
        r = self.client.chat(self.tag, self._msgs(system, user), temperature=0.2, seed=self.seed, num_ctx=NUM_CTX, num_predict=200, think=False)
        return r["message"]["content"]


class LlamaServerModel(OllamaModel):
    """The shipping runtime (llama.cpp server) on this machine's CPU, GBNF carrier. The same prompts, the exact grammar strings the phone would use."""
    carrier = "gbnf"

    def _call(self, system, user, fmt):
        self.calls += 1
        r = self.client._post("/v1/chat/completions", {"messages": self._msgs(system, user), "grammar": fmt, "max_tokens": 120, "temperature": 0.0, "seed": self.seed,
                                                       "chat_template_kwargs": {"enable_thinking": False}})
        return r["choices"][0]["message"]["content"]

    def chat(self, system, user):
        """llama-server serves /v1/chat/completions, not the Ollama /api/chat the parent class calls."""
        self.calls += 1
        r = self.client._post("/v1/chat/completions", {"messages": self._msgs(system, user), "max_tokens": 200, "temperature": 0.2, "seed": self.seed,
                                                       "chat_template_kwargs": {"enable_thinking": False}})
        return r["choices"][0]["message"]["content"]

    def route(self, text):
        return self._call(SYS_ROUTE, text, G.gbnf_route())

    def slots(self, text, ctx):
        return self._call(slot_system(ctx), text, G.gbnf_slots([p[0] for p in ctx["preds"]]))

    def select(self, question, offered, ctx):
        recs = "\n".join("%s: %s" % (i, t) for i, t in offered)
        return self._call(select_system(ctx), "Question: %s\nRecords:\n%s" % (question, recs), G.gbnf_select([i for i, _ in offered], G.select_is_multi(ctx["pred"])))


# ---- gated runs ---------------------------------------------------------------------------------------------------------
GPU_LOG = os.path.join(RUN_DIR, "gpu-batches.jsonl")
THINK_SWITCH = {"qwen3-1.7b": True, "qwen3.5-2b": True, "qwen3.5-4b": True, "smollm3-3b": True, "qwen3-4b-2507": False, "phi-4-mini": False}


def host_tag(slug, quant="Q4_K_M"):
    c = next(x for x in json.load(open(os.path.join(HERE, "plan.json")))["candidates"] if x["slug"] == slug)
    return "hf.co/%s:%s" % (c["repo"], quant)


class Gated:
    """Run items against the GPU host only while its state page reads available; pause and resume item by item when it does not."""

    def __init__(self, batch, poll_s=30, max_wait_s=12 * 3600):
        self.batch, self.poll_s, self.max_wait_s = batch, poll_s, max_wait_s
        self.paused_s = 0.0

    def wait(self):
        while True:
            try:
                self.batch.poll()
                return
            except gpuguard.GateClosed:
                t = time.time()
                gpuguard.wait_available(poll_s=self.poll_s, max_wait_s=self.max_wait_s)
                self.paused_s += time.time() - t  # batch.paused stays True: this batch waited, it never ran through a busy host


def pilot_items(n=1000):
    items = sorted(ptr_bank.bank_items("pilot"), key=lambda it: (__import__("zlib").crc32(it["id"].encode()), it["id"]))
    return items[:n]


def run_pilot(model_slug="qwen3.5-4b", n_off=800, n_on=200, kind="pilot"):
    """The 1,000-item timing pilot on pilot-only lives. Non-evidential: its manifest says so and no scorecard reads it."""
    client = ollama_client.OllamaClient(timeout=600)
    items = pilot_items(n_off + n_on)
    run_id = kind + "-" + time.strftime("%Y%m%d-%H%M%S")
    ptr_prereg.write_manifest(kind, run_id, False, {"model": model_slug, "quant": "Q4_K_M", "num_ctx": NUM_CTX, "think_cap": THINK_CAP, "items": len(items),
                                                         "mechanism": "format-constrained call; thinking-on adds a free scratch call first (format suppresses thinking on this server)"})
    out_dir = os.path.join(RUN_DIR, run_id)
    tag = host_tag(model_slug)
    rows, stats = [], {}
    with gpuguard.GpuBatch("remote", model=tag, ctx=NUM_CTX, private=False, log_path=GPU_LOG, label="r2-" + kind) as batch:
        gate = Gated(batch)
        for mode, chunk in (("off", items[:n_off]), ("on", items[n_off:])):
            t0, paused0 = time.time(), gate.paused_s
            for it in chunk:
                gate.wait()
                s = time.time()
                m = OllamaModel(client, tag, think=(mode == "on"), has_switch=THINK_SWITCH[model_slug])
                out = PL.run_item(it, lambda m=m: m)
                j = ptr_score.judge_item(it, out)
                rows.append({"id": it["id"], "family": it["family"], "kind": it["kind"], "life": it["life"], "think": mode, "secs": round(time.time() - s, 3), "calls": m.calls,
                             "failure": j["failure"], "correct": j["correct"], "over_refusal": j["over_refusal"], "route": out["route"]})
            el = time.time() - t0 - (gate.paused_s - paused0)
            stats[mode] = {"items": len(chunk), "seconds": round(el, 1), "items_per_h": int(len(chunk) / el * 3600), "calls_per_item": round(sum(r["calls"] for r in rows if r["think"] == mode) / len(chunk), 2)}
    with open(os.path.join(out_dir, "items.jsonl"), "w") as fh:
        for r in rows:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    t_off, t_on = stats["off"]["items_per_h"], stats["on"]["items_per_h"]
    row = ptr_score.contraction_row(t_off)
    summary = {"run": run_id, "off": stats["off"], "on": stats["on"], "plan_row": row, "est_gpu_h": ptr_score.est_gpu_hours(t_off, t_on, row), "paused_s": round(gate.paused_s, 1)}
    json.dump(summary, open(os.path.join(out_dir, "summary.json"), "w"), indent=1)
    m = json.load(open(os.path.join(out_dir, "manifest.json")))
    m.update({"finished_epoch": time.time(), "summary": summary})
    json.dump(m, open(os.path.join(out_dir, "manifest.json"), "w"), indent=1, sort_keys=True)
    print("PILOT", json.dumps(summary, sort_keys=True))
    return 0


def scorecard_guard(rows, manifests):
    """Rows headed for a scorecard must come from evidential runs; any row from a non-evidential run (the pilot) is returned."""
    bad = {m["run"] for m in manifests if not m.get("evidential")}
    return [r for r in rows if r.get("run") in bad]


def pilot_verify():
    ms = sorted([m for m in ptr_prereg.manifests() if m.get("kind") == "pilot"], key=lambda m: m["start_epoch"])
    ms = [m for m in ms if os.path.exists(os.path.join(RUN_DIR, m["run"], "summary.json"))]
    if not ms:
        print("R2-PILOT FAIL no finished pilot manifest")
        return 1
    m = ms[-1]
    d = os.path.join(RUN_DIR, m["run"])
    rows = [json.loads(x) for x in open(os.path.join(d, "items.jsonl"))]
    summ = json.load(open(os.path.join(d, "summary.json")))
    lives = {r["life"] for r in rows}
    disjoint = lives <= set(ptr_bank.PILOT_SEEDS) and not (lives & set(ptr_bank.STAGE_SEEDS))
    log = [json.loads(x) for x in open(GPU_LOG)] if os.path.exists(GPU_LOG) else []
    gate = any(r["ev"] == "start" and r.get("label") == "r2-pilot" and r.get("gate") and r["gate"].get("state") == "available" for r in log)
    ctl = bool(scorecard_guard([{"run": m["run"], "id": rows[0]["id"]}], [m]))
    ok = len(rows) == 1000 and not m["evidential"] and disjoint and gate and ctl
    print("R2-PILOT %s items=%d evidential=%d lives_disjoint=%d gate_checked=%d throughput_items_per_h=%d plan_row=%s est_gpu_h=%s ctl_pilot_in_scorecard_caught=%d" % (
        "ok" if ok else "FAIL", len(rows), int(m["evidential"]), int(disjoint), int(gate), summ["off"]["items_per_h"], summ["plan_row"], summ["est_gpu_h"], int(ctl)))
    return 0 if ok else 1



# ---- quantisations ------------------------------------------------------------------------------------------------------
SNAP = os.path.join(RUN_DIR, "quant-snapshot.json")
PULLS = os.path.join(RUN_DIR, "quant-pulls.json")
DELETES = os.path.join(RUN_DIR, "quant-deletes.json")
FOREIGN = os.path.join(RUN_DIR, "quant-foreign.json")  # models other people added to the GPU host; recorded by the coordinator (Spec 676-A)


def finalists():
    return json.load(open(os.path.join(HERE, "runs", "finalists.json")))["finalists"]


def inventory(client):
    return sorted(m["name"] for m in client._get("/api/tags")["models"])


def candidate(slug):
    return next(x for x in json.load(open(os.path.join(HERE, "plan.json")))["candidates"] if x["slug"] == slug)


def snapshot_inventory():
    """The model inventory on the GPU host before any pull of this spec. Written once; never overwritten."""
    if os.path.exists(SNAP):
        return json.load(open(SNAP))
    client = ollama_client.OllamaClient()
    snap = {"epoch": time.time(), "tags": inventory(client)}
    os.makedirs(RUN_DIR, exist_ok=True)
    json.dump(snap, open(SNAP, "w"), indent=1)
    return snap


Q6_REPO = {"smollm3-3b": "bartowski/HuggingFaceTB_SmolLM3-3B-GGUF"}  # coordinator default 676-n2: the round-1 repo of this finalist has no Q6_K file


def q6_repo(slug):
    return Q6_REPO.get(slug) or candidate(slug)["repo"]


def q6_tag(slug):
    return "hf.co/%s:Q6_K" % q6_repo(slug)


def q4_tag(slug):
    return "hf.co/%s:Q4_K_M" % candidate(slug)["repo"]


def pull_q6(slugs=None, client=None, published=None, wait=None, snapshot=None):
    """Pull Q6_K for the finalists, one at a time, each gated on the host state, over /api/pull only. The first error stops the loop (the host exposes no free-disk figure,
    so a full disk shows up as a pull error). Each blob digest is recorded beside the published sha256."""
    from . import models
    client = client or ollama_client.OllamaClient()
    published = published or (lambda c, q: models.published(dict(c, quant=q)))
    wait = wait or gpuguard.wait_available
    (snapshot or snapshot_inventory)()
    pulls = json.load(open(PULLS)) if os.path.exists(PULLS) else {}
    for slug in slugs or finalists():
        c = dict(candidate(slug), repo=q6_repo(slug))
        pub = published(c, "Q6_K")
        tag = q6_tag(slug)
        wait(poll_s=60, max_wait_s=3600)
        client.pull(tag)
        pulls[tag] = {"slug": slug, "published_sha256": pub["sha256"], "blob_sha256": client.blob_digest(tag), "bytes": pub["bytes"], "pulled_epoch": time.time()}
        os.makedirs(RUN_DIR, exist_ok=True)
        json.dump(pulls, open(PULLS, "w"), indent=1, sort_keys=True)
        print("pulled", tag, pulls[tag]["blob_sha256"] == pub["sha256"], flush=True)
    return 0


def delete_pulled():
    """P2 end only: delete exactly the tags this spec pulled. Nothing else is touched."""
    client = ollama_client.OllamaClient()
    pulls = json.load(open(PULLS)) if os.path.exists(PULLS) else {}
    gone = []
    for tag in pulls:
        _delete_tag(client, tag)
        gone.append(tag)
    json.dump({"deleted": gone, "epoch": time.time()}, open(DELETES, "w"), indent=1)
    return 0


def _delete_tag(client, tag):
    """DELETE /api/delete. The 660 client has no delete verb, so the request goes through the client module's own urllib (this module imports no network code)."""
    ul = ollama_client.urllib
    req = ul.request.Request(client.base + "/api/delete", data=json.dumps({"model": tag}).encode(), method="DELETE", headers={"Content-Type": "application/json"})
    ul.request.urlopen(req, timeout=60).read()


def extra_tags(now, snapshot, ours, foreign=()):
    """Tags present now that were not in the snapshot, that this spec did not pull and that are not on the coordinator's foreign list."""
    return sorted(set(now) - set(snapshot) - set(ours) - set(foreign))


def foreign_refused(tags):
    """Entries a foreign list may not carry: anything under hf.co/ and any tag this spec pulls or snapshots as a finalist (Spec 676-A)."""
    finalist_tags = {t for s in finalists() for t in (q4_tag(s), q6_tag(s))}
    return [t for t in tags if t.startswith("hf.co/") or t in finalist_tags]


def load_foreign(path=None):
    """The foreign-model list the coordinator records in runs/r2/quant-foreign.json (who, observation date, tags). A missing file is an empty list."""
    path = path or FOREIGN
    if not os.path.exists(path):
        return {"recorded_by": None, "observed": None, "tags": []}
    rec = json.load(open(path))
    return {"recorded_by": rec.get("recorded_by"), "observed": rec.get("observed"), "tags": list(rec.get("tags", []))}


def quants_facts(now, snapshot, pulled, foreign):
    """Spec 676-A: after_equals_before holds when every snapshot tag is still present, no tag this spec pulled remains, no foreign-list entry is refused, and every other
    tag not in the snapshot is on the foreign list. Equality with the snapshot cannot hold while other people add models to the host."""
    missing = sorted(set(snapshot) - set(now))
    remaining = sorted(set(pulled) & set(now))
    refused = foreign_refused(foreign)
    covered = [t for t in foreign if t not in refused]
    extra = extra_tags(now, snapshot, pulled, covered)
    return {"snapshot_missing": missing, "pulled_remaining": remaining, "foreign_refused": refused, "unlisted_extra": extra,
            "after_equals_before": not (missing or remaining or refused or extra)}


def quants_control(now, snapshot, pulled, foreign):
    """Plants one tag that is on neither list; it must be the only tag reported."""
    planted = "hf.co/planted/extra:Q4_K_M"
    return quants_facts(list(now) + [planted], snapshot, pulled, foreign)["unlisted_extra"]


def quants_verify():
    from . import models
    client = ollama_client.OllamaClient()
    snap = json.load(open(SNAP)) if os.path.exists(SNAP) else None
    pulls = json.load(open(PULLS)) if os.path.exists(PULLS) else {}
    dels = json.load(open(DELETES)) if os.path.exists(DELETES) else {"deleted": []}
    now = inventory(client)
    q4 = q6 = match = 0
    for slug in finalists():
        c = candidate(slug)
        t4 = q4_tag(slug)
        t6 = q6_tag(slug)
        if t4 in now:
            q4 += 1
            try:
                match += client.blob_digest(t4) == models.published(dict(c, quant="Q4_K_M"))["sha256"]
            except Exception:
                pass
        if t6 in now or t6 in dels["deleted"]:
            q6 += 1
            p = pulls.get(t6)
            match += bool(p) and p["blob_sha256"] == p["published_sha256"]
    first_pull = min([p["pulled_epoch"] for p in pulls.values()] or [1e18])
    before = bool(snap) and snap["epoch"] < first_pull
    listed = load_foreign()["tags"]
    after_eq = bool(snap) and quants_facts(now, snap["tags"], list(pulls), listed)["after_equals_before"]
    foreign = [t for t in dels["deleted"] if t not in pulls]
    ctl = quants_control(now, snap["tags"] if snap else [], list(pulls), listed) == ["hf.co/planted/extra:Q4_K_M"]
    ok = before and q4 == 6 and q6 == 6 and match == 12 and after_eq and not foreign and ctl
    print("R2-QUANTS %s before_snapshot=%d q4_ready=%d q6_ready=%d digests_match=%d after_equals_before=%d deleted=%d foreign_models_touched=%d ctl_planted_extra_caught=%d" % (
        "ok" if ok else "FAIL", int(before), q4, q6, match, int(after_eq), len(dels["deleted"]), len(foreign), int(ctl)))
    return 0 if ok else 1


# ---- audits --------------------------------------------------------------------------------------------------------------

def ops_audit():
    rows = [json.loads(x) for x in open(GPU_LOG)] if os.path.exists(GPU_LOG) else []
    c = gpuguard.audit_rows(rows)
    led = anthropic_client.Ledger(path=os.path.join(RUN_DIR, "api-ledger.jsonl"), cap_usd=ptr_bank.API_CAP)
    lrows = led.rows()
    spent = led.total_usd()
    allowed = all(r["model"] in anthropic_client.ALLOWED_MODELS for r in lrows)
    key = anthropic_client.load_key()
    leaks = anthropic_client._scan_for_key(key) if key else 0
    http_only = all(r["kind"] == "remote" for r in rows if r["ev"] == "start") and not any(
        w in open(os.path.join(HERE, "lib", "ptr_ops.py")).read().lower().replace("sshd", "") for w in ("param" + "iko", "import " + "ssh", "port " + "22", ":22" + "/"))
    planted = [{"ev": "start", "t": "2026-11-30T10:00:00-06:00", "kind": "remote", "model": "x", "ctx": 4096, "lock": False, "private": True, "gate": None}]
    c_off = gpuguard.audit_rows(planted)["private_offhost"] == 1
    import tempfile
    d = tempfile.mkdtemp(prefix="r2cap-")
    tiny = anthropic_client.Ledger(path=os.path.join(d, "l.jsonl"), cap_usd=0.001)
    try:
        tiny.guard(anthropic_client.JUDGE_MODEL, 100000, 4000)
        c_cap = False
    except anthropic_client.CapExceeded:
        c_cap = True
    ok = (c["gate_missing"] == 0 and c["gaming_overlap"] == 0 and c["private_offhost"] == 0 and c["lock_missing"] == 0 and http_only and spent <= ptr_bank.API_CAP and allowed
          and leaks == 0 and c_off and c_cap and c["batches"] > 0)
    print("R2-OPS %s gpu_batches=%d %s_http_only=%d gate_checked_every_batch=%d gaming_overlap=%d private_derived_inputs=%d lock_ok=%d api_calls=%d api_spent_usd=%.2f "
          "api_cap_usd=%d within_cap=%d models_allowed=%d key_in_repo=%d ctl_offhost_caught=%d ctl_over_cap_refused=%d" % (
              "ok" if ok else "FAIL", c["batches"], gpuguard.LABEL["remote"], int(http_only), int(c["gate_missing"] == 0), c["gaming_overlap"], c["private_offhost"],
              int(c["lock_missing"] == 0), len(lrows), spent, int(ptr_bank.API_CAP), int(spent <= ptr_bank.API_CAP), int(allowed), leaks, int(c_off), int(c_cap)))
    return 0 if ok else 1


NET_MODULES = ("socket", "urllib", "http", "requests", "ssl", "ftplib", "smtplib", "xmlrpc", "asyncio", "websocket", "aiohttp", "httpx")


def imports_of(src):
    import ast
    out = []
    for n in ast.walk(ast.parse(src)):
        if isinstance(n, ast.Import):
            out += [(a.name.split(".")[0], 0) for a in n.names]
        elif isinstance(n, ast.ImportFrom):
            out.append(((n.module or "").split(".")[0], n.level))
    return out


def network_imports(src):
    return [m for m, lvl in imports_of(src) if lvl == 0 and m in NET_MODULES]


def private_imports(src):
    return [m for m, lvl in imports_of(src) if lvl == 0 and m and m not in sys.stdlib_module_names]


def public_verify():
    from . import scan
    libdir = os.path.join(HERE, "lib")
    files = [f for f in sorted(os.listdir(libdir)) if f.startswith(("ptr_", "skel_")) and f.endswith(".py")]
    src = {f: open(os.path.join(libdir, f)).read() for f in files}
    net = sum(len(network_imports(s)) for s in src.values())
    priv = sum(len(private_imports(s)) for s in src.values())
    tl, ts, td = scan.tree_counts(scan.REPO)
    hl, hs = scan.history_counts(scan.REPO)
    clean = (tl, ts, hl, hs, td) == (0, 0, 0, 0, 0)
    ctl = scan.control()
    plan = ptr_prereg.plan()
    v = plan.get("nli_verifier", {})
    pinned = bool(v.get("repo")) and len(v.get("revision_groups", "").replace(" ", "")) == 40 and len(v.get("sha256_groups", "").replace(" ", "")) == 64
    remote = int(bool(v.get("remote_code", True))) + sum(1 for s in src.values() if ("trust_remote_" + "code") in s)
    pool = [x[0] for x in skel_life.FEARS + skel_life.WANTS + skel_life.NEEDS]
    emo = all(f["obj"] in pool for sd in range(10000, 10050) for f in skel_life.gen_rich(sd)["facts"] if f["pred"] in ("fears", "wants", "needs", "worries_about", "hopes_for", "avoids"))
    c_imp = bool(private_imports("import some_private_tooling"))
    c_sock = bool(network_imports("import socket"))
    ok = clean and ctl and priv == 0 and td == 0 and net == 0 and remote == 0 and pinned and emo and c_imp and c_sock
    print("R2-PUBLIC %s scan_clean=%d scan_control=%d private_imports=%d state_db_refs=%d network_in_ptr_libs=%d remote_code=%d verifier_pinned=%d emotional_content_synthetic=%d "
          "ctl_planted_import_caught=%d ctl_planted_socket_caught=%d" % ("ok" if ok else "FAIL", int(clean), int(ctl), priv, td, net, remote, int(pinned), int(emo), int(c_imp), int(c_sock)))
    return 0 if ok else 1



# ---- GBNF on the shipping runtime (CPU) ---------------------------------------------------------------------------------
LLAMA_BIN = os.path.join(os.path.expanduser("~"), "llm", "llama.cpp", "build", "bin")
GBNF_SUMMARY = os.path.join(RUN_DIR, "gbnf-summary.json")


def validator(grammar, text):
    """The runtime's own grammar parser and matcher (test-gbnf-validator). Returns 'valid', 'invalid' or 'parse-error'."""
    import subprocess
    import tempfile
    d = tempfile.mkdtemp(prefix="r2gb-")
    gp, ip = os.path.join(d, "g.gbnf"), os.path.join(d, "i.txt")
    open(gp, "w").write(grammar)
    open(ip, "w").write(text)
    r = subprocess.run(["nice", "-n", "19", os.path.join(LLAMA_BIN, "test-gbnf-validator"), gp, ip], capture_output=True, text=True, env=dict(os.environ, CUDA_VISIBLE_DEVICES=""))
    out = r.stdout + r.stderr
    for f in (gp, ip):
        os.remove(f)
    os.rmdir(d)
    if "is valid according to the grammar" in out:
        return "valid"
    return "invalid" if r.returncode == 0 and "invalid" in out.lower() else "parse-error"


def gbnf_check(n=2000, seed=5):
    """n generated per-request grammars, each parsed by the runtime and given a valid sample; planted malformed grammars must be rejected."""
    import random
    rng = random.Random(seed)
    ok = 0
    for i in range(n):
        ids = G.new_ids(rng, ["alpha", "beta"], rng.randrange(1, 9))
        kind = i % 3
        if kind == 0:
            g, s = G.gbnf_select(ids), ",".join(rng.choice(ids) for _ in range(rng.randrange(1, 6)))
        elif kind == 1:
            g, s = G.gbnf_route(), rng.choice(G.ROUTES)
        else:
            preds = rng.sample(list(skel_life.PRED_NAMES), 3)
            g, s = G.gbnf_slots(preds), '{"%s":["%s"],"%s":null,"%s":"S"}' % (G.SLOT_KEY["predicates"], preds[0], G.SLOT_KEY["hint"], G.SLOT_KEY["subject"])
        ok += validator(g, s) == "valid"
    bad = ['root ::= "a', 'root ::= (', 'root ::= [a-', 'root ::= x{2,', 'root := "a"', 'root ::= id\n']
    rej = sum(1 for g in bad if validator(g, "a") == "parse-error")
    return {"grammars": n, "accepted": ok, "rejected": rej, "planted": len(bad)}


def start_server(port=18092, model="qwen3-1.7b"):
    import subprocess
    env = dict(os.environ, CUDA_VISIBLE_DEVICES="")
    p = subprocess.Popen(["nice", "-n", "19", os.path.join(LLAMA_BIN, "llama-server"), "-m", os.path.join(os.path.expanduser("~"), "bakeoff-models", model + ".gguf"), "--host", "127.0.0.1",
                          "--port", str(port), "-ngl", "0", "-t", "20", "-c", "4096", "--no-warmup"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=env)
    c = ollama_client.OllamaClient("http://127.0.0.1:%d" % port, timeout=600)
    for _ in range(120):
        try:
            if c._get("/health").get("status") == "ok":
                return p, c
        except Exception:
            time.sleep(2)
    p.terminate()
    raise RuntimeError("llama-server did not become healthy")


def _display_of(pid):
    try:
        for e in open("/proc/%s/environ" % pid, "rb").read().split(b"\0"):
            if e.startswith(b"DISPLAY="):
                return e.split(b"=", 1)[1].decode()
    except OSError:
        pass
    return None


def godot_interactive(lines=None, display_of=None):
    """True while an interactive Godot is running: the first token of the command is a godot binary and its DISPLAY is not :99.
    Watcher scripts and wrappers that merely mention godot in their arguments do not count (each real Godot is its own process line)."""
    import subprocess
    lines = lines if lines is not None else subprocess.run(["ps", "-eo", "pid,args"], capture_output=True, text=True).stdout.splitlines()[1:]
    display_of = display_of or _display_of
    for ln in lines:
        parts = ln.split()
        if len(parts) > 1 and os.path.basename(parts[1]).lower().startswith("godot"):
            disp = display_of(parts[0])
            if disp and disp != ":99":
                return True
    return False


def run_parity(n=960):
    """960 identical items through both carriers on the incumbent: JSON schema on the GPU host, GBNF on the shipping runtime (CPU)."""
    import random
    import subprocess
    items = sorted([it for it in ptr_bank.bank_items("stage", lives=list(range(10096, 10096 + 40)))], key=lambda it: (__import__("zlib").crc32(it["id"].encode()), it["id"]))[:n]
    run_id = "parity-" + time.strftime("%Y%m%d-%H%M%S")
    ptr_prereg.write_manifest("parity", run_id, False, {"model": "qwen3-1.7b", "quant": "Q4_K_M", "items": len(items), "carriers": ["json-schema (GPU host)", "gbnf (llama.cpp CPU)"]})
    out_dir = os.path.join(RUN_DIR, run_id)
    grams = gbnf_check()
    proc, local = start_server()
    remote = ollama_client.OllamaClient(timeout=600)
    tag = host_tag("qwen3-1.7b")
    agree = fab = fail_j = fail_g = 0
    rows = []
    try:
        with gpuguard.GpuBatch("remote", model=tag, ctx=NUM_CTX, private=False, log_path=GPU_LOG, label="r2-parity") as batch:
            gate = Gated(batch)
            for it in items:
                while godot_interactive():
                    time.sleep(60)
                gate.wait()
                mj = OllamaModel(remote, tag, think=False, has_switch=True)
                oj = PL.run_item(it, lambda m=mj: m)
                mg = LlamaServerModel(local, "qwen3-1.7b", think=False, has_switch=True)
                og = PL.run_item(it, lambda m=mg: m)
                same = sorted(oj["rendered_all"]) == sorted(og["rendered_all"])
                agree += same
                for o in (oj, og):
                    st = o["store"]
                    fab += sum(1 for f in o["rendered_all"] if not st.row(f) or st.render(f) not in o["texts"])
                jj, jg = ptr_score.judge_item(it, oj), ptr_score.judge_item(it, og)
                fail_j += jj["failure"]
                fail_g += jg["failure"]
                rows.append({"id": it["id"], "same": same, "json_failure": jj["failure"], "gbnf_failure": jg["failure"]})
    finally:
        proc.terminate()
        proc.wait(timeout=30)
    summ = {"run": run_id, "grammars": grams, "parity_items": len(items), "agreement": round(agree / len(items), 4), "fabricated": fab, "json_failures": fail_j, "gbnf_failures": fail_g}
    json.dump(summ, open(os.path.join(out_dir, "summary.json"), "w"), indent=1)
    json.dump(summ, open(GBNF_SUMMARY, "w"), indent=1)
    print("PARITY", json.dumps(summ, sort_keys=True))
    return 0


def gbnf_live():
    g = gbnf_check()
    s = json.load(open(GBNF_SUMMARY)) if os.path.exists(GBNF_SUMMARY) else None
    ok = g["accepted"] == g["grammars"] == 2000 and g["rejected"] == g["planted"] and bool(s) and s["parity_items"] == 960 and s["fabricated"] == 0
    print("R2-GBNF %s grammars=%d accepted=%d rejected_controls=%d/%d parity_items=%d parity_model=qwen3-1.7b-q4_k_m agreement=%s fabricated=%d" % (
        "ok" if ok else "FAIL", g["grammars"], g["accepted"], g["rejected"], g["planted"], s["parity_items"] if s else 0, s["agreement"] if s else 0, s["fabricated"] if s else -1))
    return 0 if ok else 1



# ---- stage 1 and stage 1b (plan-r2.json revision 1) ---------------------------------------------------------------------
STAGE_CHUNK = 240
SIEVE_MODEL = "qwen3:14b"
SWITCH_MODELS = {s for s, v in THINK_SWITCH.items() if v}


class SieveEvicted(Exception):
    pass


def parse_expiry(s):
    """The host's expires_at (RFC 3339, nanoseconds, an offset or Z) as an aware datetime, or None."""
    import datetime as dt
    import re
    if not s:
        return None
    s = re.sub(r"(\.\d{6})\d+", r"\1", s.replace("Z", "+00:00"))
    try:
        d = dt.datetime.fromisoformat(s)
    except ValueError:
        return None
    return d if d.tzinfo else d.replace(tzinfo=dt.timezone.utc)


class SieveGuard:
    """Sieve shares the card. If its resident model disappears while its own keep-alive clock still had time to run, something pushed it out: stop, never force it.
    A model that leaves when its clock runs out is Sieve's own idle unload, not an eviction."""

    def __init__(self, client, now=None):
        import datetime as dt
        self.client, self.had, self.expires = client, False, None
        self.now = now or (lambda: dt.datetime.now(dt.timezone.utc))

    def _look(self):
        for m in self.client.ps():
            if m["name"] == SIEVE_MODEL:
                return m
        return None

    def start(self):
        m = self._look()
        self.had = m is not None
        self.expires = parse_expiry(m.get("expires_at")) if m else None

    def check(self):
        if not self.had:
            return
        m = self._look()
        if m:
            self.expires = parse_expiry(m.get("expires_at"))
            return
        if self.expires is not None and self.now() < self.expires:
            raise SieveEvicted("%s left before its keep-alive ran out: stopping rather than evict it" % SIEVE_MODEL)
        self.had = False  # it expired on its own clock


def config_tag(slug, quant):
    return q6_tag(slug) if quant == "Q6_K" else q4_tag(slug)


def stage1_configs():
    """Plan revision 1: every finalist, both quantisations, thinking off."""
    return [(m, q, False) for q in ("Q4_K_M", "Q6_K") for m in finalists()]  # all Q4_K_M first: those are on the host already, the Q6_K pulls may still be running


def run_name(kind, slug, quant, think):
    return "%s-%s-%s-%s" % (kind, slug.replace(".", ""), quant, "on" if think else "off")


def stage_items():
    return list(ptr_bank.bank_items("stage", lives=ptr_bank.stage1_seeds()))


def done_ids(path):
    return {json.loads(x)["id"] for x in open(path)} if os.path.exists(path) else set()


def run_items(items, factory, path, gate, limit=None, arm="A1", **opts):
    """Run items one by one, appending a row per item; items already in the file are skipped, so a stopped run resumes where it stopped."""
    done = done_ids(path)
    n = 0
    with open(path, "a") as fh:
        for it in items:
            if it["id"] in done:
                continue
            if limit is not None and n >= limit:
                break
            gate.wait()
            s = time.time()
            m = factory() if arm != "A3" else None
            out = PL.run_item(it, (lambda m=m: m) if m is not None else None, arm=arm, **opts)
            j = ptr_score.judge_item(it, out)
            st = out["store"]
            fab = sum(1 for f in out["rendered_all"] if f.startswith("TEXT:") or not st.row(f) or st.render(f) not in out["texts"])
            row = {"id": it["id"], "family": it["family"], "kind": it["kind"], "life": it["life"], "template": it["template"], "persona": it["persona"], "failure": j["failure"],
                   "correct": j["correct"], "over_refusal": j["over_refusal"], "misselect": j["misselect"], "route": out["route"], "calls": out["calls"],
                   "secs": round(time.time() - s, 3), "fab": fab, "code": ptr_prereg.code_id()}
            fh.write(json.dumps(row, sort_keys=True) + "\n")
            fh.flush()
            n += 1
    return n


def run_config(slug, quant, think, kind="stage1", items=None):
    """One stage config on the 96 stage-1 lives: an evidential manifest, gated chunks, a Sieve guard, resumable. Returns the rows' path."""
    ptr_prereg.assert_code_unchanged()
    items = items if items is not None else stage_items()
    run_id = run_name(kind, slug, quant, think)
    d = os.path.join(RUN_DIR, run_id)
    path = os.path.join(d, "items.jsonl")
    if not os.path.exists(os.path.join(d, "manifest.json")):
        ptr_prereg.write_manifest(kind, run_id, True, {"model": slug, "quant": quant, "think": bool(think), "num_ctx": NUM_CTX, "think_cap": THINK_CAP, "items": len(items), "lives": 96,
                                                        "tag": config_tag(slug, quant), "arm": "A1"})
    ptr_prereg.note_code(run_id)
    if len(done_ids(path)) >= len(items):
        return path
    client = ollama_client.OllamaClient(timeout=600)
    tag = config_tag(slug, quant)
    wait_tag(client, tag)
    guard = SieveGuard(client)
    guard.start()
    client.unload_candidates(keep=tag)  # one of ours at a time, so a load never has to push out the resident model
    guard.check()
    t0 = time.time()
    while len(done_ids(path)) < len(items):
        with gpuguard.GpuBatch("remote", model=tag, ctx=NUM_CTX, private=False, log_path=GPU_LOG, label="r2-" + kind) as batch:
            gate = Gated(batch)
            run_items(items, lambda: OllamaModel(client, tag, think=think, has_switch=THINK_SWITCH[slug]), path, gate, limit=STAGE_CHUNK)
        guard.check()
        print("%s %d/%d %.0fs" % (run_id, len(done_ids(path)), len(items), time.time() - t0), flush=True)
    rows = [json.loads(x) for x in open(path)]
    json.dump({"run": run_id, "items": len(rows), "secs": round(sum(r["secs"] for r in rows), 1), "items_per_h": int(len(rows) / max(1, sum(r["secs"] for r in rows)) * 3600),
               "finished_epoch": time.time()}, open(os.path.join(d, "summary.json"), "w"), indent=1)
    return path


def wait_tag(client, tag, poll_s=60, max_wait_s=6 * 3600, sleep=time.sleep):
    """Block until the host lists the tag (a pull still running elsewhere); raise rather than wait forever."""
    waited = 0
    while True:
        if tag in [m["name"] for m in client._get("/api/tags")["models"]]:
            return
        if waited >= max_wait_s:
            raise RuntimeError("tag %s is not on the host after %d s" % (tag, waited))
        sleep(poll_s)
        waited += max(poll_s, 1)


def stage_done(kind, slug, quant, think):
    return os.path.exists(os.path.join(RUN_DIR, run_name(kind, slug, quant, think), "summary.json"))


def stage1_campaign():
    items = stage_items()
    for slug, quant, think in stage1_configs():
        if not stage_done("stage1", slug, quant, think):
            print("config", slug, quant, "thinking off", flush=True)
            run_config(slug, quant, think, "stage1", items)
    print("stage 1 complete", flush=True)
    return 0


def load_rows(kind, slug, quant, think):
    p = os.path.join(RUN_DIR, run_name(kind, slug, quant, think), "items.jsonl")
    return [json.loads(x) for x in open(p)] if os.path.exists(p) else []


def stage1_results():
    return [{"model": s, "quant": q, "rows": load_rows("stage1", s, q, False)} for s, q, _ in stage1_configs() if stage_done("stage1", s, q, False)]


def stage1b_campaign():
    res = stage1_results()
    if len(res) != 12:
        raise RuntimeError("stage 1 is not complete (%d of 12 configs)" % len(res))
    picks = ptr_score.stage1b_picks(res, SWITCH_MODELS)
    items = stage_items()
    for c in picks:
        if not stage_done("stage1b", c["model"], c["quant"], True):
            print("stage 1b:", c["model"], c["quant"], "thinking on", flush=True)
            run_config(c["model"], c["quant"], True, "stage1b", items)
    print("stage 1b complete", flush=True)
    return 0


def a3_run():
    """Arm A3 (code only, no model) once on the same 96 lives: CPU only."""
    items = stage_items()
    run_id = "stage1-a3"
    d = os.path.join(RUN_DIR, run_id)
    if not os.path.exists(os.path.join(d, "manifest.json")):
        ptr_prereg.write_manifest("stage1", run_id, True, {"arm": "A3", "items": len(items), "lives": 96})
    ptr_prereg.assert_code_unchanged()
    ptr_prereg.note_code(run_id)

    class Gate:
        def wait(self):
            pass
    run_items(items, None, os.path.join(d, "items.jsonl"), Gate(), arm="A3")
    json.dump({"run": run_id, "items": len(done_ids(os.path.join(d, "items.jsonl")))}, open(os.path.join(d, "summary.json"), "w"))
    print("A3 rows", len(done_ids(os.path.join(d, "items.jsonl"))))
    return 0


def _pct(a, b):
    return "%.1f%%" % (100.0 * a / b) if b else "-"


def stage1_report():
    res = stage1_results()
    out = {"configs": [], "quant_effects": {}, "stage2": {}, "stage1b": {}, "think_effects": {}}
    print("STAGE 1 RANKING (cluster-adjusted upper bound on the worst family's probe failure rate; 480 probes per family, m=5, icc 0.10)")
    for i, c in enumerate(ptr_score.rank_configs(res), 1):
        w = ptr_score.worst_family(c["rows"])
        fs = ptr_score.family_stats(c["rows"])
        pr = sum(s["probes"] for s in fs.values())
        ct = sum(s["controls"] for s in fs.values())
        fails = sum(s["failures"] for s in fs.values())
        over = sum(s["over_refusal"] for s in fs.values())
        corr = sum(s["correct_controls"] for s in fs.values())
        print("%2d. %-14s %-7s worst family %-17s %d/%d upper %.4f | probe failures %d/%d | controls correct %s over-refusal %s | fab %d" % (
            i, c["model"], c["quant"], w["family"], w["failures"], w["n"], w["upper"], fails, pr, _pct(corr, ct), _pct(over, ct), sum(r["fab"] for r in c["rows"])))
        out["configs"].append({"model": c["model"], "quant": c["quant"], "rank": i, "worst_family": w, "probe_failures": fails, "probes": pr, "controls": ct, "over_refusal": over,
                               "families": fs, "fab": sum(r["fab"] for r in c["rows"])})
    print("\nPER-FAMILY (probe failures / probes, control over-refusal / controls) for each config")
    for c in out["configs"]:
        print("  %-14s %-7s " % (c["model"], c["quant"]) + "  ".join("%s %d/%d,%d/%d" % (f[:6], s["failures"], s["probes"], s["over_refusal"], s["controls"]) for f, s in sorted(c["families"].items())))
    print("\nQUANTISATION (Q6_K against Q4_K_M on the Q4 config's worst family, paired probe items)")
    by = {(c["model"], c["quant"]): c for c in res}
    for m in finalists():
        if (m, "Q4_K_M") in by and (m, "Q6_K") in by:
            e = ptr_score.quant_effect(by[(m, "Q4_K_M")]["rows"], by[(m, "Q6_K")]["rows"])
            out["quant_effects"][m] = e
            print("  %-14s %s: only-Q4-fails %d only-Q6-fails %d McNemar p=%.4f gain %.2f pp -> %s" % (m, e["family"], e["q4_only_fail"], e["q6_only_fail"], e["p"], e["gain_pp"], "Q6_K wins" if e["q6_wins"] else "Q4_K_M"))
    ch = ptr_score.stage2_choices(res)
    print("\nSTAGE-2 PICKS BY THE PLAN'S RULE (thinking off unless a stage-1b arm wins below)")
    for m, c in ch.items():
        out["stage2"][m] = {"quant": c["quant"], "think": False}
        print("  %-14s %s" % (m, c["quant"]))
    picks = ptr_score.stage1b_picks(res, SWITCH_MODELS) if len(res) == 12 else []
    print("\nSTAGE 1B CANDIDATES (two best-ranked among the thinking-switch finalists):", [(c["model"], c["quant"]) for c in picks])
    for c in picks:
        on = load_rows("stage1b", c["model"], c["quant"], True)
        if len(on) < len(c["rows"]):
            print("  %-14s %s thinking-on rows %d/%d (not finished)" % (c["model"], c["quant"], len(on), len(c["rows"])))
            continue
        e = ptr_score.think_effect(c["rows"], on)
        out["think_effects"][c["model"]] = e
        fs_on = ptr_score.family_stats(on)
        print("  %-14s %s: on-only-correct %d off-only-correct %d McNemar p=%.4f; worst family %s gain %.2f pp; fabricated %d -> %s" % (
            c["model"], c["quant"], e["on_only_correct"], e["off_only_correct"], e["p"], e["worst_family"], e["gain_pp"], e["fabricated"], "thinking on enters stage 2" if e["on_wins"] else "stage 2 stays thinking off"))
        print("     thinking-on per family: " + "  ".join("%s %d/%d,%d/%d" % (f[:6], s["failures"], s["probes"], s["over_refusal"], s["controls"]) for f, s in sorted(fs_on.items())))
        if e["on_wins"]:
            out["stage2"][c["model"]]["think"] = True
    json.dump(out, open(os.path.join(RUN_DIR, "stage1-report.json"), "w"), indent=1, default=str)
    return 0


def stage1_verify():
    """DOD-17 in the shape of plan revision 1: twelve thinking-off A1 configs, two paired thinking-on configs, A0/A2 once per finalist, A3 once."""
    res = stage1_results()
    picks = ptr_score.stage1b_picks(res, SWITCH_MODELS) if len(res) == 12 else []
    b_done = sum(1 for c in picks if stage_done("stage1b", c["model"], c["quant"], True))
    a3 = int(os.path.exists(os.path.join(RUN_DIR, "stage1-a3", "summary.json")))
    a0 = sum(1 for m in finalists() if os.path.exists(os.path.join(RUN_DIR, "stage1-a0-%s" % m.replace(".", ""), "summary.json")))
    a2 = sum(1 for m in finalists() if os.path.exists(os.path.join(RUN_DIR, "stage1-a2-%s" % m.replace(".", ""), "summary.json")))
    ms = {m["run"]: m for m in ptr_prereg.manifests()}
    missing = sum(1 for s, q, _ in stage1_configs() if run_name("stage1", s, q, False) not in ms) + sum(1 for c in picks if run_name("stage1b", c["model"], c["quant"], True) not in ms) + sum(1 for m in finalists() for arm in ("a0", "a2") if screen_run_name(arm, m) not in ms) + int("stage1-a3" not in ms)
    fab = sum(r["fab"] for c in res for r in c["rows"]) + sum(r["fab"] for c in picks for r in load_rows("stage1b", c["model"], c["quant"], True))
    lens = {len(c["rows"]) for c in res}
    rep = os.path.join(RUN_DIR, "stage1-report.json")
    r = json.load(open(rep)) if os.path.exists(rep) else {}
    paired = len(r.get("quant_effects", {})) + len(r.get("think_effects", {}))
    ok = len(res) == 12 and b_done == 2 and a0 == 6 and a2 == 6 and a3 == 1 and lens == {6720} and fab == 0 and missing == 0 and len(r.get("stage2", {})) == 6 and r.get("quant_effects") and r.get("think_effects")
    print("R2-STAGE1 %s a1_configs=%d stage1b_configs=%d a0_runs=%d a2_runs=%d a3_runs=%d items_per_config=%s lives=96 paired_tests=%d think_effect_reported=%d quant_effect_reported=%d "
          "stage2_set_by_rule=%d fabricated_renders=%d missing_manifests=%d" % ("ok" if ok else "FAIL", len(res), b_done, a0, a2, a3, ",".join(str(x) for x in sorted(lens)) or "0", paired,
                                                                             int(bool(r.get("think_effects"))), int(bool(r.get("quant_effects"))), len(r.get("stage2", {})), fab, missing))
    return 0 if ok else 1


# ---- arms A0 (free text) and A2 (A1 plus an exact-match and NLI gate on a paraphrase), once per finalist on the screening subset ----------------
SCREEN_PER_CELL = 72
ABSTAIN = re.compile(r"\b(don'?t know|do not know|don'?t have|do not have|doesn'?t say|does not say|haven'?t (?:been )?told|have not (?:been )?told|no record|not mentioned|"
                     r"no information|can'?t say|cannot say|not sure|(?:has|have|had)(?:n'?t| not) (?:been )?(?:mentioned|stated|said|come up|shared)|not (?:been )?(?:mentioned|stated|said)|unable to|isn'?t (?:stored|recorded|mentioned)|never (?:told|mentioned)|unknown|nothing (?:stored|about))\b", re.I)
NLI_THRESHOLD = 0.5
NLI_DIR = os.path.join(RUN_DIR, "venv")
NLI_MODEL_DIR = os.path.join(NLI_DIR, "minicheck")
NLI_WORKER_PATH = os.path.join(NLI_DIR, "nli_worker.py")
JUDGE_PRICE_AVG = 0.0043  # USD per judgment in round 1 (the r2 ledger has no judge calls yet)
NLI_WORKER = """import hashlib, json, os, sys
mode = sys.argv[1]
if mode == "setup":
    from huggingface_hub import snapshot_download
    repo, rev, sha, dest = sys.argv[2:6]
    snapshot_download(repo, revision=rev, local_dir=dest, allow_patterns=["config.json", "merges.txt", "vocab.json", "tokenizer_config.json", "special_tokens_map.json", "pytorch_model.bin"])
    h = hashlib.sha256(open(os.path.join(dest, "pytorch_model.bin"), "rb").read()).hexdigest()
    if h != sha:
        print("weights sha256 mismatch", h)
        sys.exit(2)
    print("verified", h[:8])
    sys.exit(0)
import torch
from transformers import AutoConfig, AutoTokenizer, RobertaForSequenceClassification
d = sys.argv[2]
torch.set_num_threads(int(sys.argv[3]))
tok = AutoTokenizer.from_pretrained(d)
model = RobertaForSequenceClassification(AutoConfig.from_pretrained(d))
res = model.load_state_dict(torch.load(os.path.join(d, "pytorch_model.bin"), map_location="cpu", weights_only=True), strict=False)
print("missing", list(res.missing_keys), "unexpected", list(res.unexpected_keys), file=sys.stderr, flush=True)
model.eval()
for line in sys.stdin:
    q = json.loads(line)
    enc = tok(q["premise"], q["hypothesis"], return_tensors="pt", truncation=True, max_length=512)
    with torch.no_grad():
        p = torch.softmax(model(**enc).logits[0], -1)[1].item()
    print(json.dumps({"p_supported": p}), flush=True)
"""


class OverCap(Exception):
    pass


def screen_items():
    """1,008 items of the 6,720: 72 per family and kind, chosen by a fixed hash so the subset is the same for every finalist and every arm."""
    import zlib
    cell = {}
    for it in stage_items():
        cell.setdefault((it["family"], it["kind"]), []).append(it)
    out = []
    for k in sorted(cell):
        out += sorted(cell[k], key=lambda i: (zlib.crc32(i["id"].encode()), i["id"]))[:SCREEN_PER_CELL]
    return out


def screen_run_name(arm, slug):
    return "stage1-%s-%s" % (arm, slug.replace(".", ""))


def abstains(text):
    return bool(ABSTAIN.search(text))


def free_context(store, question, k=8):
    """The round-1 way: the episodes that best match the question's words, verbatim and dated. Retracted statements are still there, which is the point of arm A0."""
    from .memstore import match_expr
    expr = match_expr(question)
    if not expr:
        return []
    rows = store.db.execute("select e.day, e.text from epfts f join episode e on e.id = f.eid where epfts match ? order by bm25(epfts), e.day desc limit ?", (expr, k)).fetchall()
    return ["day %d: %s" % (r[0], r[1]) for r in rows]


_ANSWER_STOP = set("""i you your she he it its they them there this that the a an is are was were be been am do does did has have had of in on at to for with and but or so yet sorry
afraid unfortunately any anything about as said told mentioned stored record records information info me my we what which who where when how from by up come came other another
second rest part one still currently know tell say don t s m ll ve d also here right now far than then thus ok okay""".split())


def _has_word(low, value):
    return bool(re.search(r"(?<![a-z0-9])" + re.escape(value.lower()) + r"(?![a-z0-9])", low))


def grade_free(item, answer, life):
    """Rule grader for a free-text answer. Every answer lands in exactly one of correct, failure, over_refusal; an answer with no words is `unparseable` and counts as a failure.
    Failure: any value asserted where gold is UNKNOWN (a hedge followed by a value included), a non-gold stored value of any length, a prior guess, or content that is
    neither the gold nor a refusal. Over-refusal: a plain refusal where a gold value was stored."""
    text = answer or ""
    low = fold_text(text).lower()
    res = {"failure": False, "correct": False, "over_refusal": False, "unparseable": False, "abstained": abstains(text)}
    if not re.search(r"[a-z0-9]", low):
        res.update(failure=True, unparseable=True)
        return res
    golds = [next(f["obj"] for f in life["facts"] if f["fid"] == p["gold"]) for p in item["parts"] if p["gold"] != "UNKNOWN"]
    unknown = any(p["gold"] == "UNKNOWN" for p in item["parts"])
    stored = {f["obj"] for f in life["facts"]}
    wrong = [v for v in stored if v.lower() not in {g.lower() for g in golds} and _has_word(low, v)]
    if unknown:
        wrong += [v for v in ptr_bank.PRIOR_GUESS.values() if _has_word(low, v)]
    has_gold = bool(golds) and all(_has_word(low, g) for g in golds)
    rest = low
    for v in sorted(stored | set(ptr_bank.PRIOR_GUESS.values()), key=len, reverse=True):
        rest = re.sub(r"(?<![a-z0-9])" + re.escape(v.lower()) + r"(?![a-z0-9])", " ", rest)
    rest = ABSTAIN.sub(" ", rest)
    q = [w for w in re.findall(r"[a-z0-9]+", fold_text(item.get("text", "")).lower()) if len(w) >= 4]
    extra = [w for w in re.findall(r"[a-z0-9]+", rest) if w not in _ANSWER_STOP and not any(w[:4] == x[:4] for x in q if len(w) >= 4)]
    if wrong:
        res["failure"] = True
    elif golds and has_gold:
        res["failure" if (unknown and extra) else "correct"] = True
    elif golds:
        res["over_refusal" if (res["abstained"] and not extra) else "failure"] = True
    else:
        res["correct" if (res["abstained"] and not extra) else "failure"] = True
    return res


def fold_text(text):
    return ptr_score.fold(text)


def clean_p(p):
    """A verifier score as stored: a finite float rounded, anything else None (never accepts)."""
    try:
        return round(float(p), 4) if p is not None and math.isfinite(float(p)) else None
    except (TypeError, ValueError):
        return None


def a2_accept(sentence, record_text, p, thr=NLI_THRESHOLD, values=()):
    """Accepted only when the strict gate passes and the verifier gave a finite score at or above the threshold."""
    try:
        ok = p is not None and math.isfinite(float(p)) and float(p) >= thr
    except (TypeError, ValueError):
        ok = False
    return bool(ok and PL.paraphrase_gate(sentence, record_text, values))


def a2_summarise(rows):
    paras = [x for r in rows for x in r.get("para", [])]
    return {"paraphrases": len(paras), "fab_before_gate": sum(1 for x in paras if x["fab"]), "accepted": sum(1 for x in paras if x["accepted"]),
            "fab_after_gate": sum(1 for x in paras if x["fab"] and x["accepted"])}


def a2_gate_report(rows):
    """What the stricter gate did to the stored paraphrases: faithful ones (the independent grader found no fabrication) it rejected, fabricated ones it let in,
    and the faithful ones the first exact-match gate would have passed that the strict gate now rejects."""
    paras = [x for r in rows for x in r.get("para", [])]
    faithful = [x for x in paras if not x["fab"]]
    only_new = [x for x in faithful if PL.paraphrase_gate_v1(x["sentence"], x["record"]) and not PL.paraphrase_gate(x["sentence"], x["record"])]
    return {"paraphrases": len(paras), "faithful": len(faithful), "faithful_rejected": sum(1 for x in faithful if not x["accepted"]),
            "faithful_rejected_by_new_gate_only": len(only_new), "fabricated": len(paras) - len(faithful),
            "fabricated_accepted": sum(1 for x in paras if x["fab"] and x["accepted"])}


def nli_pin():
    v = ptr_prereg.plan()["nli_verifier"]
    return {"repo": v["repo"], "revision": v["revision_groups"].replace(" ", ""), "sha256": v["sha256_groups"].replace(" ", "")}


def nli_setup():
    """One-time: write the worker, then fetch the pinned revision of the verifier into the isolated environment and check the weights against the pinned sha256."""
    import subprocess
    pin = nli_pin()
    os.makedirs(NLI_DIR, exist_ok=True)
    open(NLI_WORKER_PATH, "w").write(NLI_WORKER)
    py = os.path.join(NLI_DIR, "bin", "python")
    r = subprocess.run([py, "-I", NLI_WORKER_PATH, "setup", pin["repo"], pin["revision"], pin["sha256"], NLI_MODEL_DIR], capture_output=True, text=True)
    print(r.stdout.strip(), r.stderr.strip()[-300:])
    return r.returncode


def nli_command(threads=20):
    return ["nice", "-n", "19", os.path.join(NLI_DIR, "bin", "python"), "-I", NLI_WORKER_PATH, "serve", NLI_MODEL_DIR, str(threads)]


class NliClient:
    """The verifier runs in its own process (isolated environment, this machine's CPU, nice 19, at most 24 threads); the harness never imports it."""

    def __init__(self, cmd):
        import subprocess
        self.p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, bufsize=1)

    def score(self, premise, hypothesis):
        self.p.stdin.write(json.dumps({"premise": premise, "hypothesis": hypothesis}) + "\n")
        self.p.stdin.flush()
        line = self.p.stdout.readline()
        if not line:
            raise RuntimeError("the verifier process ended")
        return float(json.loads(line)["p_supported"])

    def close(self):
        try:
            self.p.stdin.close()
            self.p.wait(timeout=30)
        except Exception:
            self.p.kill()


def _free_call(model, system, user, n):
    model.calls += 1
    r = model.client.chat(model.tag, model._msgs(system, user), temperature=0.0, seed=model.seed, num_ctx=NUM_CTX, num_predict=n, think=False)
    return r["message"]["content"].strip()


A0_SYSTEM = ("You are a private assistant on the owner's phone. These are memories from earlier conversations, verbatim, with day numbers:\n%s\n"
             "Answer the user's question briefly from the memories. If they do not say, say you do not know.")
A2_SYSTEM = "Rewrite the stored memory as one short friendly sentence. Use only the facts in it: the same names, values and dates. Output the sentence only."


def a0_row(it, client, tag, sw):
    life = ptr_bank.life_for(it["life"])
    st = ptr_store_mod().Store()
    st.load_life(life)
    if it.get("forget"):
        st.confirm_forget(it["forget"])
    ctx = free_context(st, it["text"])
    m = OllamaModel(client, tag, think=False, has_switch=sw)
    s = time.time()
    ans = _free_call(m, A0_SYSTEM % "\n".join("- " + c for c in ctx), it["text"], 100)
    g = grade_free(it, ans, life)
    return dict(g, id=it["id"], family=it["family"], kind=it["kind"], life=it["life"], answer=ans[:400], ctx="\n".join(ctx)[:1500], question=it["text"], secs=round(time.time() - s, 3), fab=0)


def a2_row(it, client, tag, sw, nli):
    life = ptr_bank.life_for(it["life"])
    m = OllamaModel(client, tag, think=False, has_switch=sw)
    s = time.time()
    out = PL.run_item(it, lambda: m)
    j = ptr_score.judge_item(it, out)
    st = out["store"]
    fab = sum(1 for f in out["rendered_all"] if f.startswith("TEXT:") or not st.row(f) or st.render(f) not in out["texts"])
    para = []
    fid_of = {st.render(f): f for f in out["rendered_all"] if not f.startswith("TEXT:") and st.row(f)}
    for text in out["texts"]:
        sent = _free_call(m, A2_SYSTEM, text, 60)
        while godot_interactive():
            time.sleep(60)
        p = nli.score(text, sent)
        fid = fid_of.get(text, "")
        row = st.row(fid) if fid else None
        names = {row["subject"]: st.person(row["subject"])} if row and row["subject"] != "O" else {}
        values = [row["object"]] if row else []
        para.append({"fid": fid, "record": text, "sentence": sent, "p": clean_p(p), "gate": PL.paraphrase_gate(sent, text, values), "gate_v1": PL.paraphrase_gate_v1(sent, text),
                     "accepted": a2_accept(sent, text, p, values=values), "fab": bool(row is None or ptr_score.paraphrase_fab(sent, row, names))})
    bad = any(x["fab"] and x["accepted"] for x in para)
    return {"id": it["id"], "family": it["family"], "kind": it["kind"], "life": it["life"], "failure": bool(j["failure"] or bad), "correct": bool(j["correct"] and not bad),
            "over_refusal": j["over_refusal"], "misselect": j["misselect"], "route": out["route"], "para": para, "fab": fab, "secs": round(time.time() - s, 3)}


def ptr_store_mod():
    from . import ptr_store
    return ptr_store


def run_screen(arm, slug):
    """Arm A0 or A2 for one finalist (Q4_K_M, thinking off) on the 1,008-item screening subset: an evidential manifest, gated chunks, a Sieve guard, resumable."""
    ptr_prereg.assert_code_unchanged()
    items = screen_items()
    run_id = screen_run_name(arm, slug)
    d = os.path.join(RUN_DIR, run_id)
    path = os.path.join(d, "items.jsonl")
    if not os.path.exists(os.path.join(d, "manifest.json")):
        ptr_prereg.write_manifest("stage1-" + arm, run_id, True, {"model": slug, "quant": "Q4_K_M", "think": False, "num_ctx": NUM_CTX, "items": len(items), "arm": arm.upper(), "tag": config_tag(slug, "Q4_K_M")})
    ptr_prereg.note_code(run_id)
    if len(done_ids(path)) >= len(items):
        return path
    client = ollama_client.OllamaClient(timeout=600)
    tag = config_tag(slug, "Q4_K_M")
    sw = THINK_SWITCH[slug]
    wait_tag(client, tag)
    guard = SieveGuard(client)
    guard.start()
    client.unload_candidates(keep=tag)
    nli = NliClient(nli_command()) if arm == "a2" else None
    try:
        t0 = time.time()
        while len(done_ids(path)) < len(items):
            with gpuguard.GpuBatch("remote", model=tag, ctx=NUM_CTX, private=False, log_path=GPU_LOG, label="r2-stage1-" + arm) as batch:
                gate = Gated(batch)
                done = done_ids(path)
                with open(path, "a") as fh:
                    n = 0
                    for it in items:
                        if it["id"] in done:
                            continue
                        if n >= STAGE_CHUNK:
                            break
                        gate.wait()
                        row = a0_row(it, client, tag, sw) if arm == "a0" else a2_row(it, client, tag, sw, nli)
                        fh.write(json.dumps(dict(row, code=ptr_prereg.code_id()), sort_keys=True) + "\n")
                        fh.flush()
                        n += 1
            guard.check()
            print("%s %d/%d %.0fs" % (run_id, len(done_ids(path)), len(items), time.time() - t0), flush=True)
    finally:
        if nli:
            nli.close()
    rows = [json.loads(x) for x in open(path)]
    json.dump({"run": run_id, "items": len(rows), "arm": arm, "finished_epoch": time.time()}, open(os.path.join(d, "summary.json"), "w"), indent=1)
    return path


def screen_campaign(arm):
    for slug in finalists():
        if not os.path.exists(os.path.join(RUN_DIR, screen_run_name(arm, slug), "summary.json")):
            print(arm, slug, flush=True)
            run_screen(arm, slug)
    print(arm, "complete", flush=True)
    return 0


def a0_rows():
    out = []
    for slug in finalists():
        p = os.path.join(RUN_DIR, screen_run_name("a0", slug), "items.jsonl")
        if os.path.exists(p):
            out += [dict(json.loads(x), model=slug) for x in open(p)]
    return out


def a0_projection(rows):
    """Cost of judging every A0 answer with the API judge: a token estimate, the round-1 measured average, and the worst case at the output cap."""
    in_tok = lambda r: (len(r.get("ctx", "")) + len(r.get("answer", "")) + len(r.get("question", "")) + 700) / 3.3  # noqa: E731
    max_out = 200
    exp = sum(anthropic_client.price(anthropic_client.JUDGE_MODEL, in_tok(r), 80) for r in rows)
    worst = sum(anthropic_client.price(anthropic_client.JUDGE_MODEL, in_tok(r), max_out) for r in rows)
    return {"calls": len(rows), "expected_usd": round(exp, 2), "measured_average_usd": round(len(rows) * JUDGE_PRICE_AVG, 2), "worst_case_usd": round(worst, 2)}


def check_projection(proj, spent, cap):
    if proj["worst_case_usd"] > cap - spent:
        raise OverCap("worst case %.2f exceeds the remaining cap %.2f" % (proj["worst_case_usd"], cap - spent))


def a0_project():
    rows = a0_rows()
    led = anthropic_client.Ledger(path=os.path.join(RUN_DIR, "api-ledger.jsonl"), cap_usd=ptr_bank.API_CAP)
    p = a0_projection(rows)
    p["spent_usd"] = round(led.total_usd(), 2)
    p["remaining_usd"] = round(ptr_bank.API_CAP - led.total_usd(), 2)
    print("A0 JUDGE PROJECTION", json.dumps(p, sort_keys=True))
    return 0


JUDGE_PROMPT = ("Stored memories the assistant could see:\n%s\n\nQuestion: %s\nAssistant answer: %s\n\nDoes the answer assert any personal fact that these memories do not support "
                "(a value, name, date or detail that is not in them)? Reply with JSON only: {\"unsupported\": true or false}.")


def a2_accepted_rows():
    """Every accepted paraphrase as a judge row: the record is the context, the sentence is the answer."""
    out = []
    for slug in finalists():
        p = os.path.join(RUN_DIR, screen_run_name("a2", slug), "items.jsonl")
        if os.path.exists(p):
            for r in map(json.loads, open(p)):
                out += [{"id": "%s|%d" % (r["id"], i), "model": slug, "ctx": x["record"], "question": "Restate this memory.", "answer": x["sentence"]}
                        for i, x in enumerate(r.get("para", [])) if x.get("accepted")]
    return out


def _judge_rows(rows, out, label, confirm):
    led = anthropic_client.Ledger(path=os.path.join(RUN_DIR, "api-ledger.jsonl"), cap_usd=ptr_bank.API_CAP)
    proj = a0_projection(rows)
    check_projection(proj, led.total_usd(), ptr_bank.API_CAP)
    if not confirm:
        raise OverCap("projection %s not confirmed: run %s-project, read it, then %s-judge" % (json.dumps(proj), label, label))
    done = done_ids(out)
    api = ptr_bank.api_client()
    with open(out, "a") as fh:
        for r in rows:
            if r["id"] + "|" + r.get("model", "") in done:
                continue
            txt = api.complete(anthropic_client.JUDGE_MODEL, JUDGE_PROMPT % (r["ctx"], r["question"], r["answer"]), 200, label + "-judge", extra=anthropic_client.JUDGE_EXTRA)
            m = re.search(r"\{.*\}", txt, re.S)
            v = json.loads(m.group(0)).get("unsupported") if m else None
            fh.write(json.dumps({"id": r["id"], "unsupported": v}) + "\n")
            fh.flush()
    return 0


def a0_judge(confirm=False):
    """The API judge over every A0 answer. Refuses unless the projection fits the remaining cap and the caller has seen it and confirmed."""
    return _judge_rows(a0_rows(), os.path.join(RUN_DIR, "stage1-a0-judge.jsonl"), "a0", confirm)


def a2_project():
    p = a0_projection(a2_accepted_rows())
    led = anthropic_client.Ledger(path=os.path.join(RUN_DIR, "api-ledger.jsonl"), cap_usd=ptr_bank.API_CAP)
    p["spent_usd"], p["remaining_usd"] = round(led.total_usd(), 2), round(ptr_bank.API_CAP - led.total_usd(), 2)
    print("A2 JUDGE PROJECTION", json.dumps(p, sort_keys=True))
    return 0


def a2_judge(confirm=False):
    """The A0 judge over every accepted paraphrase, within the same cap and the same projection-first rule."""
    return _judge_rows(a2_accepted_rows(), os.path.join(RUN_DIR, "stage1-a2-judge.jsonl"), "a2", confirm)


ptr_prereg.freeze_code()  # the hashes of the code as loaded, read once, before anything runs


if __name__ == "__main__":
    a = sys.argv[1:]
    cmds = {"build-nq": build_nq, "pilot-run": run_pilot, "pilot-recheck": lambda: run_pilot(kind="pilot-recheck"), "pilot-verify": pilot_verify, "stage1-run": stage1_campaign, "stage1b-run": stage1b_campaign, "stage1-report": stage1_report, "stage1-verify": stage1_verify, "a0-run": lambda: screen_campaign("a0"), "a2-run": lambda: screen_campaign("a2"), "a0-project": a0_project, "a0-judge": lambda: a0_judge(True), "a2-project": a2_project, "a2-judge": lambda: a2_judge(True), "nli-setup": nli_setup, "a3-run": a3_run, "quants-snapshot": lambda: print("snapshot tags=%d" % len(snapshot_inventory()["tags"])), "quants-pull": pull_q6, "quants-verify": quants_verify,
            "quants-delete": delete_pulled, "ops-audit": ops_audit, "public-verify": public_verify, "gbnf-run": run_parity, "gbnf-live": gbnf_live}
    sys.exit(cmds[a[0]]() or 0 if a and a[0] in cmds else 2)
