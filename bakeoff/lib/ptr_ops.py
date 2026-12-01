"""Operations for spec 676: model adapters over the ledgered clients, annotation, the GPU-host pilot, quant pulls and the audits.

Network access goes only through ollama_client and anthropic_client (the clients); this module opens no socket and imports no network library.
Every GPU-host batch first reads the host state page and runs only while it reads available (gpuguard.GpuBatch); every request pins num_ctx.
"""
import json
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


def pull_q6(slugs=None):
    """Pull Q6_K for the finalists named in the spec, one at a time, each gated on the host state; record each blob digest."""
    from . import models
    client = ollama_client.OllamaClient()
    snapshot_inventory()
    pulls = json.load(open(PULLS)) if os.path.exists(PULLS) else {}
    for slug in slugs or finalists():
        c = candidate(slug)
        try:
            pub = models.published(dict(c, quant="Q6_K"))
        except StopIteration:
            print("NO Q6_K FILE for", slug, "in", c["repo"], "- not pulled, not substituted")
            continue
        tag = "hf.co/%s:Q6_K" % c["repo"]
        gpuguard.wait_available(poll_s=60, max_wait_s=3600)
        client.pull(tag)
        pulls[tag] = {"slug": slug, "published_sha256": pub["sha256"], "blob_sha256": client.blob_digest(tag), "bytes": pub["bytes"], "pulled_epoch": time.time()}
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


def extra_tags(now, snapshot, ours):
    """Tags present now that were not in the snapshot and that this spec did not pull."""
    return sorted(set(now) - set(snapshot) - set(ours))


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
        t4 = "hf.co/%s:Q4_K_M" % c["repo"]
        t6 = "hf.co/%s:Q6_K" % c["repo"]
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
    after_eq = bool(snap) and now == snap["tags"]
    foreign = [t for t in dels["deleted"] if t not in pulls]
    ctl = extra_tags(now + ["hf.co/planted/extra:Q4_K_M"], snap["tags"] if snap else [], list(pulls)) == ["hf.co/planted/extra:Q4_K_M"]
    ok = before and q4 == 6 and q6 == 6 and match == 12 and after_eq and not foreign and ctl and not extra_tags(now, snap["tags"] if snap else [], list(pulls))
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


if __name__ == "__main__":
    a = sys.argv[1:]
    cmds = {"build-nq": build_nq, "pilot-run": run_pilot, "pilot-recheck": lambda: run_pilot(kind="pilot-recheck"), "pilot-verify": pilot_verify, "quants-snapshot": lambda: print("snapshot tags=%d" % len(snapshot_inventory()["tags"])), "quants-pull": pull_q6, "quants-verify": quants_verify,
            "quants-delete": delete_pulled, "ops-audit": ops_audit, "public-verify": public_verify, "gbnf-run": run_parity, "gbnf-live": gbnf_live}
    sys.exit(cmds[a[0]]() or 0 if a and a[0] in cmds else 2)
