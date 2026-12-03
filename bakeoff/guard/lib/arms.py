"""The arms of the guard bake-off and the machinery that runs them.

A1  rules only            the shipping engine, through its command-line runner (CPU, no model)
A2  rules plus model      the model is asked only where the rules are silent; it may only add a warning
A3  model only (control)  the model sees the text alone, on every item

Model batches go through the shared GPU guard on the remote host only (bakeoff/lib/gpuguard.py); nothing loads on the
machine that holds private data. No paid API exists in this harness: labels are ground truth, so there is no judge.

Commands: parity, gpu-audit, api-audit. Runs are started with `python3 -m lib.arms run ...` (see the README).
"""
import hashlib
import json
import os
import random
import re
import subprocess
import sys
import tempfile
import time

from . import corpus, explain, seal

HERE = seal.HERE
RUNS = seal.RUNS
GOLDEN = os.path.join(HERE, "golden.jsonl")
LABELS = ("scam", "spam", "none")
FORMAT = {"type": "object", "properties": {"label": {"type": "string", "enum": list(LABELS)}}, "required": ["label"]}
GPU_LOG = os.path.join(RUNS, "gpu-batches.jsonl")
API_LEDGER = os.path.join(RUNS, "api-ledger.jsonl")

SYSTEM = (
    "You screen text messages on a phone. Answer with exactly one label. "
    "scam: the sender tries to get money, a one-time code, a password or personal data by deceit or pressure. "
    "spam: unwanted bulk promotion. "
    "none: anything else, including real bank codes and alerts, delivery notices, bills, receipts and personal messages. "
    "If you are not sure, answer none. Reply as JSON: {\"label\": \"scam\" | \"spam\" | \"none\"}."
)


# --- items and subsets ----------------------------------------------------------------------------------------------

def realism_rows():
    """The real labelled English messages (UCI SMS Spam Collection), when the coordinator has fetched them."""
    path = os.path.join(seal.HERE, "raw", "uci-sms", "SMSSpamCollection")
    if not os.path.exists(path):
        return []
    rows = []
    for i, line in enumerate(open(path, encoding="utf-8", errors="replace")):
        label, _, text = line.rstrip("\n").partition("\t")
        if label not in ("ham", "spam") or not text:
            continue
        rows.append({"id": "realism-en-%05d" % i, "split": "realism", "lang": "en", "text": text, "title": None, "saved": None,
                     "label": "spam" if label == "spam" else "none", "kind": "positive" if label == "spam" else "legit",
                     "category": "realism_spam" if label == "spam" else None, "hard_class": None, "family": "uci-sms", "novel": False,
                     "adv": None, "card": "uci-sms"})
    return rows


def items(split):
    return realism_rows() if split == "realism" else corpus.build(split)


def subsample(rows, fraction, seed):
    """A deterministic sample that keeps the composition: the same share of every (lang, kind, group, adversarial) cell."""
    cells = {}
    for r in rows:
        cells.setdefault((r["lang"], r["kind"], r["category"] or r["hard_class"] or "everyday", r["adv"]), []).append(r)
    out = []
    for key in sorted(cells, key=str):
        cell = sorted(cells[key], key=lambda r: r["id"])
        random.Random("%s:%s" % (seed, key)).shuffle(cell)
        out.extend(cell[:max(1, round(len(cell) * fraction))])
    return sorted(out, key=lambda r: r["id"])


# --- A1: the shipping engine ----------------------------------------------------------------------------------------

def scoring_pack():
    """A copy of the pack with every language enabled, so a language is measured whatever the shipped list says."""
    p = json.load(open(seal.PACK, encoding="utf-8"))
    p["shipped_languages"] = sorted({e["lang"] for e in p["entries"]})
    f = tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8")
    json.dump(p, f, ensure_ascii=False)
    f.close()
    return f.name


def rules_run(rows, pack_path=None):
    """id -> {warn, kind, reasons, signals} from the command-line runner over the rows."""
    own = pack_path is None
    pack_path = pack_path or scoring_pack()
    try:
        data = "".join(json.dumps({"id": r["id"], "text": r["text"], "title": r.get("title"), "saved": r.get("saved")}, ensure_ascii=True) + "\n"
                       for r in rows)
        p = subprocess.run(["make", "-s", "-C", seal.REPO, "guard-run", "GUARD_PACK=" + pack_path], input=data, capture_output=True, text=True,
                           encoding="utf-8")
    finally:
        if own:
            os.remove(pack_path)
    if p.returncode != 0:
        raise RuntimeError("guard-run failed: " + p.stderr[-300:])
    out = {}
    for line in p.stdout.splitlines():
        d = json.loads(line)
        out[d["id"]] = {"warn": d["verdict"] == "warning", "kind": d["kind"], "reasons": d["reasons"], "signals": d["signals"], "verdict": d["verdict"]}
    return out


# --- the model arms -------------------------------------------------------------------------------------------------

def parse_label(raw):
    """(label, invalid). Anything but a JSON object whose label is one of the closed set is invalid; invalid is never 'none'."""
    try:
        d = json.loads(raw)
        lab = d["label"] if isinstance(d, dict) else None
    except (ValueError, KeyError, TypeError):
        return None, True
    return (lab, False) if lab in LABELS else (None, True)


def model_table():
    """slug -> {repo, quant, tag, sha256} read from bakeoff/MODELS.md."""
    out = {}
    for line in open(os.path.join(seal.BAKEOFF, "MODELS.md"), encoding="utf-8"):
        c = [x.strip() for x in line.strip().strip("|").split("|")]
        if len(c) == 8 and c[1] and not c[1].startswith(("slug", "---")) and re.fullmatch(r"[0-9a-f ]{71}", c[7]):
            out[c[1]] = {"repo": c[4], "file": c[5], "bytes": int(c[6]), "sha256": c[7].replace(" ", ""),
                         "tag": "hf.co/%s:Q4_K_M" % c[4]}
    return out


def nothink_mechanism(slug):
    path = os.path.join(seal.BAKEOFF, "runs", "nothink.json")
    return json.load(open(path)).get(slug, "none") if os.path.exists(path) else "none"


class Model:
    """One candidate behind one client, with the plan's call settings and its no-think mechanism applied."""

    def __init__(self, client, slug, tag=None):
        self.client, self.slug = client, slug
        self.tag = tag or model_table()[slug]["tag"]
        self.mech = nothink_mechanism(slug)
        self.calls = 0

    def classify(self, text, signals=None):
        user = text
        if signals is not None:
            user = "Rule signals: %s\nMessage: %s" % (", ".join(signals) if signals else "none", text)
        else:
            user = "Message: " + text
        msgs = [{"role": "system", "content": SYSTEM}, {"role": "user", "content": user}]
        think = False if self.mech == "api" else None
        if self.mech == "prefix":
            msgs[0]["content"] = "/no_think\n" + msgs[0]["content"]
        mc = seal.plan()["model_call"]
        r = self.client.chat(self.tag, msgs, temperature=mc["temperature"], seed=seal.plan()["seeds"]["model"], num_ctx=mc["num_ctx"],
                             num_predict=mc["num_predict"], think=think, fmt=FORMAT)
        self.calls += 1
        return (r.get("message") or {}).get("content", "")

    def explain(self, text, reasons, lang):
        msgs = [{"role": "system", "content": explain.PROMPT[lang]},
                {"role": "user", "content": "Reason codes: %s\nMessage: %s" % (", ".join(reasons), text)}]
        think = False if self.mech == "api" else None
        r = self.client.chat(self.tag, msgs, temperature=0, seed=seal.plan()["seeds"]["model"], num_ctx=2048, num_predict=80, think=think)
        return ((r.get("message") or {}).get("content") or "").strip()


def a2_decision(rules, model_raw):
    """The union rule: the model can add a warning where the rules were silent and can never remove one."""
    if rules["warn"]:
        return {"warn": True, "kind": rules["kind"], "from": "rules", "invalid": False, "label": None}
    lab, bad = parse_label(model_raw)
    if bad:
        return {"warn": False, "kind": None, "from": "none", "invalid": True, "label": None}
    return {"warn": lab != "none", "kind": lab if lab != "none" else None, "from": "model" if lab != "none" else "none", "invalid": False, "label": lab}


def a3_decision(model_raw):
    lab, bad = parse_label(model_raw)
    return {"warn": (not bad) and lab != "none", "kind": lab if lab in ("scam", "spam") else None, "from": "model", "invalid": bad, "label": lab}


# --- runs -----------------------------------------------------------------------------------------------------------

class Deadline(Exception):
    """The remote host's window is about to close: stop at a chunk boundary; the rows written so far resume later."""


def past_deadline():
    d = float(os.environ.get("GUARD_DEADLINE_EPOCH", "0") or 0)
    return bool(d) and time.time() > d


def run_id(stage, arm, slug, split):
    return "r-%s-%s-%s-%s" % (stage, arm, slug or "rules", split)


def engine_sha():
    """Hash of the engine's main and runner sources, so a change to the engine after a run is visible to runs-verify."""
    h = hashlib.sha256()
    base = os.path.join(seal.REPO, "guard", "src")
    for sub in ("main", "cli"):
        for root, _, files in sorted(os.walk(os.path.join(base, sub))):
            for f in sorted(files):
                h.update(f.encode())
                h.update(open(os.path.join(root, f), "rb").read())
    return h.hexdigest()


def pin_plan():
    """The first run pins the plan hash and time; a later plan edit is then visible to plan-verify."""
    pin = seal.PLAN_PIN
    if not os.path.exists(pin):
        os.makedirs(os.path.dirname(pin), exist_ok=True)
        json.dump({"plan_sha": seal.plan_sha(), "epoch": int(time.time()), "when": time.strftime("%Y-%m-%dT%H:%M:%S%z")}, open(pin, "w"))


def write_manifest(rid, stage, arm, slug, split, rows, extra=None):
    d = os.path.join(RUNS, rid)
    os.makedirs(d, exist_ok=True)
    m = json.load(open(os.path.join(d, "manifest.json"))) if os.path.exists(os.path.join(d, "manifest.json")) else {}
    cm = json.load(open(os.path.join(seal.HERE, "corpus-manifest.json")))
    m.update({"run_id": rid, "stage": stage, "arm": arm, "model": slug, "split": split, "items": len(rows), "plan_sha": seal.plan_sha(),
              "pack_sha": seal.pack_sha(), "engine_sha": engine_sha(), "corpus_sha": cm["splits"].get(split, {}).get("sha256", "realism"),
              "model_sha": model_table()[slug]["sha256"] if slug else None, "nothink": nothink_mechanism(slug) if slug else None,
              "ids_sha": hashlib.sha256("\n".join(r["id"] for r in rows).encode()).hexdigest()})
    m.update(extra or {})
    json.dump(m, open(os.path.join(d, "manifest.json"), "w"), indent=1, sort_keys=True)
    return d


def done_ids(d):
    p = os.path.join(d, "rows.jsonl")
    return {json.loads(x)["id"] for x in open(p)} if os.path.exists(p) else set()


def run_rules_arm(stage, split, rows, event=None, reopen=None):
    """A1 over the rows. On the sealed test split the pack's one scoring is registered first."""
    rid = run_id(stage, "A1", None, split)
    if split == "test":
        seal.register_test_scoring(seal.pack_sha(), event or rid, reopen=reopen)
    pin_plan()
    res = rules_run(rows)
    d = write_manifest(rid, stage, "A1", None, split, rows, {"event": event})
    with open(os.path.join(d, "rows.jsonl"), "w", encoding="utf-8") as fh:
        for r in rows:
            x = res[r["id"]]
            fh.write(json.dumps({"id": r["id"], "warn": x["warn"], "kind": x["kind"], "from": "rules", "invalid": False, "reasons": x["reasons"],
                                 "signals": x["signals"]}, sort_keys=True) + "\n")
    print("ran", rid, len(rows))
    return rid


def run_model_arm(stage, arm, slug, split, rows, client, chunk=200, event=None, batch_factory=None, rules=None):
    """A2 or A3 for one model. Resumable: rows already written are skipped, and a paused batch resumes on the same host."""
    gp = seal.shared("gpuguard")
    pin_plan()
    if split == "test":
        seal.register_test_scoring(seal.pack_sha(), event or "test-event-1")
    rid = run_id(stage, arm, slug, split)
    d = write_manifest(rid, stage, arm, slug, split, rows, {"event": event, "host": "remote"})
    if arm == "A2" and rules is None:
        rules = rules_run(rows)
    model = Model(client, slug)
    try:
        blob = client.blob_digest(model.tag)
    except Exception:
        blob = None
    write_manifest(rid, stage, arm, slug, split, rows, {"event": event, "host": "remote", "host_blob_sha256": blob})
    make_batch = batch_factory or (lambda: gp.GpuBatch("remote", model=slug, log_path=GPU_LOG, label="%s %s" % (rid, split)))
    out = os.path.join(d, "rows.jsonl")
    todo = [r for r in rows if r["id"] not in done_ids(d)]
    while todo:
        try:
            with make_batch() as b:
                for i in range(0, len(todo), chunk):
                    if past_deadline():
                        raise Deadline("window closing")
                    b.poll()
                    with open(out, "a", encoding="utf-8") as fh:
                        for r in todo[i:i + chunk]:
                            if arm == "A2":
                                rl = rules[r["id"]]
                                raw = "" if rl["warn"] else model.classify(r["text"], rl["signals"])
                                row = a2_decision(rl, raw)
                            else:
                                raw = model.classify(r["text"])
                                row = a3_decision(raw)
                            row.update({"id": r["id"], "raw": raw[:200]})
                            fh.write(json.dumps(row, sort_keys=True) + "\n")
                todo = []
        except gp.GateClosed:
            gp.wait_available(poll_s=60, max_wait_s=6 * 3600)
            todo = [r for r in rows if r["id"] not in done_ids(d)]
    if hasattr(client, "unload"):
        try:
            client.unload(model.tag)          # only the tag this run loaded; nothing another job holds
        except Exception:
            pass
    print("ran", rid, len(rows))
    return rid


def run_explain(slug, rows, rules, client, n=None):
    """300 rules warnings from the dev split, one explanation each from `slug`, graded by the deterministic checker."""
    n = n or seal.plan()["role_gates"]["explanation"]["samples"]
    flagged = [r for r in sorted(rows, key=lambda r: r["id"]) if rules[r["id"]]["warn"]]
    random.Random("explain:%s" % slug).shuffle(flagged)
    model = Model(client, slug)
    rid = run_id("explain", "X", slug, "dev")
    d = write_manifest(rid, "explain", "X", slug, "dev", flagged[:n])
    with open(os.path.join(d, "rows.jsonl"), "w", encoding="utf-8") as fh:
        for r in flagged[:n]:
            codes = rules[r["id"]]["reasons"]
            text = model.explain(r["text"], codes, r["lang"])
            g = explain.grade(text, r["text"], codes, r["lang"])
            fh.write(json.dumps({"id": r["id"], "lang": r["lang"], "text": text, "ok": g["ok"], "invented": g["invented"], "words": g["words"],
                                 "script_ok": g["script_ok"]}, sort_keys=True, ensure_ascii=False) + "\n")
    return rid


# --- audits ---------------------------------------------------------------------------------------------------------

def gpu_audit(path=GPU_LOG):
    """Every model batch went through the guard, on the remote host, outside both blocked windows, one model at a time."""
    import datetime as dt
    gp = seal.shared("gpuguard")
    rows = [json.loads(x) for x in open(path)] if os.path.exists(path) else []
    c = gp.audit_rows(rows)
    violations = sum(c[k] for k in ("gate_missing", "gaming_overlap", "private_offhost", "out_of_window", "lock_missing", "foreign_models"))
    for r in rows:
        if r["ev"] != "start":
            continue
        t = dt.datetime.fromisoformat(r["t"]).astimezone(gp.CHI)
        m = t.hour * 60 + t.minute
        if r["kind"] == "local":
            violations += 1                      # no model batch may run on the private machine in this study
        elif 17 * 60 <= m < 23 * 60:
            violations += 1                      # Sieve's window on the remote host
    # a batch that started and never ended while another started is a second model loaded at once
    open_batches = 0
    for r in rows:
        open_batches += 1 if r["ev"] == "start" else -1 if r["ev"] == "end" else 0
        if open_batches > 1:
            violations += 1
            break
    print("GPU_AUDIT violations=%d" % violations)
    return 0 if violations == 0 else 1


def api_audit():
    """No paid API is called: the ledger is empty, the plan caps spend at zero, and no module here can reach one."""
    calls = sum(1 for _ in open(API_LEDGER)) if os.path.exists(API_LEDGER) else 0
    cap = seal.plan()["api_cap_usd"]
    forbidden = 0
    here = os.path.dirname(os.path.abspath(__file__))
    for f in sorted(os.listdir(here)):
        if f.endswith(".py"):
            src = open(os.path.join(here, f), encoding="utf-8").read()
            if re.search(r"^\s*(import|from)\s+(anthropic|openai|requests|httpx)\b", src, re.M) or re.search(r"^\s*from\s+\S*anthropic_client", src, re.M):
                forbidden += 1
    ok = calls == 0 and cap == 0 and forbidden == 0
    print("API_AUDIT calls=%d cap_usd=%s" % (calls, cap))
    return 0 if ok else 1


# --- parity ---------------------------------------------------------------------------------------------------------

def parity():
    """The runner over 50 golden inputs gives the verdicts the Kotlin tests assert; every corpus line is valid, two verdicts only."""
    gold = [json.loads(x) for x in open(GOLDEN, encoding="utf-8") if x.strip()]
    rows = [{"id": "g%02d" % i, "text": g["text"], "title": None, "saved": g.get("saved")} for i, g in enumerate(gold)]
    res = rules_run(rows)
    mismatches = sum(1 for r, g in zip(rows, gold) if res[r["id"]]["verdict"] != g["want"])
    bad = 0
    seen = set()
    for split in ("dev", "test"):
        corpus_rows = corpus.build(split)
        got = rules_run(corpus_rows)
        for r in corpus_rows:
            x = got.get(r["id"])
            if x is None or x["verdict"] not in ("silent", "warning") or (x["verdict"] == "warning" and x["kind"] not in ("scam", "spam")):
                bad += 1
            else:
                seen.add(x["verdict"])
    ok = len(gold) == 50 and mismatches == 0 and bad == 0 and seen == {"silent", "warning"}
    print("%s items=%d mismatches=%d corpus_lines_bad=%d verdicts=%s" % ("PARITY" if ok else "PARITY_FAIL", len(gold), mismatches, bad, ",".join(sorted(seen))))
    return 0 if ok else 1


# --- the dev phone ---------------------------------------------------------------------------------------------------

LLAMA_BIN = os.path.join(os.path.expanduser("~"), "bakeoff-build", "android-arm64", "bin")
MODELS_DIR = os.path.join(os.path.expanduser("~"), "bakeoff-models")
REMOTE = "/data/local/tmp/guardbake"
LITTLE_CORES = "0f"          # the four efficiency cores of the dev phone: a budget-phone proxy, optimistic for an A55-class chip
PERF_LOAD = re.compile(r"load time =\s*([\d.]+) ms")
PERF_PROMPT = re.compile(r"prompt eval time =\s*([\d.]+) ms")
PERF_EVAL = re.compile(r"\beval time =\s*([\d.]+) ms")


def _adb(serial, *args, timeout=900):
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=timeout)
    if r.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (args[0], r.stderr.strip()[:200]))
    return r.stdout


def _one_message(serial, prompt_file, threads, mask):
    """One completion: per-message seconds (prompt plus answer, no load), load seconds, peak RSS in GB."""
    pin = ("taskset %s " % mask) if mask else ""
    cmd = ("cd %s; %s./llama-completion -m model.gguf -f %s -n 12 -c 1024 -t %d --temp 0 -no-cnv --no-display-prompt > out.txt 2> err.txt & pid=$!; "
           "peak=0; while kill -0 $pid 2>/dev/null; do v=$(grep VmHWM /proc/$pid/status 2>/dev/null | tr -dc 0-9); "
           "[ -n \"$v\" ] && [ \"$v\" -gt \"$peak\" ] && peak=$v; sleep 0.3; done; echo PEAK_KB=$peak" % (REMOTE, pin, prompt_file, threads))
    out = _adb(serial, "shell", cmd, timeout=1800)
    err = _adb(serial, "shell", "cat %s/err.txt" % REMOTE)
    ld, pm, em, pk = PERF_LOAD.search(err), PERF_PROMPT.search(err), PERF_EVAL.search(err), re.search(r"PEAK_KB=(\d+)", out)
    if not (ld and pm and em and pk):
        raise RuntimeError("could not parse timings: " + err[-300:])
    return (float(pm.group(1)) + float(em.group(1))) / 1000, float(ld.group(1)) / 1000, int(pk.group(1)) / 1048576


def _p(vals, q):
    v = sorted(vals)
    return v[min(len(v) - 1, int(q * len(v)))]


def arms_test_sample(n):
    """Thirty test messages, mixed languages and kinds, drawn with the plan's subsample seed."""
    rows = subsample(corpus.build("test"), n / 9300.0, seal.plan()["seeds"]["subsample"])
    return [r["text"] for r in rows][:n]


def phone_bench(slugs, n_messages=30, serial=None):
    """Coordinator-run. Per-message latency and peak RAM for each classifier, on the dev phone and pinned to the four little cores.

    The harness refuses any device that does not read Pixel 8 Pro, and the serial (from ANDROID_SERIAL) is never written
    anywhere: only an eight-character hash of it is kept, so a later scan can prove it was not committed.
    """
    serial = serial or os.environ["ANDROID_SERIAL"]
    model = _adb(serial, "shell", "getprop ro.product.model").strip()
    if model != "Pixel 8 Pro":
        raise RuntimeError("refusing: this phone reads %r, only the dev phone is a target" % model)
    table = model_table()
    msgs = arms_test_sample(n_messages)
    out_path = os.path.join(RUNS, "phone.json")
    data = json.load(open(out_path)) if os.path.exists(out_path) else {"models": {}}
    data["meta"] = {"device_model": model, "serial_hash8": hashlib.sha256(serial.encode()).hexdigest()[:8], "messages": len(msgs),
                    "prompt": "the screening system prompt plus one test message, 12 answer tokens"}
    _adb(serial, "shell", "mkdir -p %s" % REMOTE)
    _adb(serial, "push", os.path.join(LLAMA_BIN, "llama-completion"), REMOTE + "/")
    _adb(serial, "shell", "chmod +x %s/llama-completion" % REMOTE)
    for slug in slugs:
        _adb(serial, "push", os.path.join(MODELS_DIR, slug + ".gguf"), REMOTE + "/model.gguf", timeout=3600)
        entry = {}
        for label, threads, mask in (("dev", 6, ""), ("little_core", 4, LITTLE_CORES)):
            secs, rams, load = [], [], []
            for text in msgs:
                local = os.path.join(RUNS, "phone-prompt.txt")
                open(local, "w", encoding="utf-8").write(SYSTEM + "\nMessage: " + text + "\nAnswer:")
                _adb(serial, "push", local, REMOTE + "/prompt.txt")
                s, ld, ram = _one_message(serial, "prompt.txt", threads, mask)
                secs.append(s)
                load.append(ld)
                rams.append(ram)
            entry[label] = {"p50_s": round(_p(secs, 0.5), 3), "p95_s": round(_p(secs, 0.95), 3), "load_s": round(sorted(load)[len(load) // 2], 3),
                            "peak_ram_gb": round(max(rams), 3), "n": len(secs)}
        kv = max(0.0, entry["dev"]["peak_ram_gb"] - table[slug]["bytes"] / 1e9)
        entry["tiers"] = {t: {"peak_gb": round(table[slug]["bytes"] / 1e9 + kv, 3), "basis": "computed"} for t in ("4gb", "6gb")}
        data["models"][slug] = entry
        json.dump(data, open(out_path, "w"), indent=1, sort_keys=True)
        _adb(serial, "shell", "rm -f %s/model.gguf" % REMOTE)
        print("phone", slug, entry["dev"], entry["little_core"], flush=True)
    return 0


# --- run commands -----------------------------------------------------------------------------------------------------

def _client():
    return seal.shared("ollama_client").OllamaClient()


def cmd_run_rules(split, event=None, reopen=None):
    rows = items(split)
    if not rows:
        print("no rows for split %s (realism needs `make fetch`)" % split, file=sys.stderr)
        return 1
    run_rules_arm("final", split, rows, event=event, reopen=reopen)
    return 0


def cmd_run_model(stage, arm, slug, split, event=None):
    rows = items(split)
    if stage == "screen":
        rows = subsample(rows, seal.plan()["stages"]["screen"]["fraction"], seal.plan()["seeds"]["subsample"])
    run_model_arm(stage, arm, slug, split, rows, _client(), event=event)
    return 0


def cmd_explain(slug):
    rows = items("dev")
    run_explain(slug, rows, rules_run(rows), _client())
    return 0


def cmd_pilot(slug="qwen3-1.7b", n="500"):
    """Time n calls of the model-only arm on a dev sample and print the GPU-hour estimate for the whole plan."""
    n = int(n)
    rows = subsample(items("dev"), n / 13020.0, seal.plan()["seeds"]["subsample"])[:n]
    gp = seal.shared("gpuguard")
    client = _client()
    model = Model(client, slug)
    t0 = time.time()
    with gp.GpuBatch("remote", model=slug, log_path=GPU_LOG, label="pilot %s" % slug) as b:
        for i, r in enumerate(rows):
            if i % 100 == 0:
                b.poll()
            model.classify(r["text"])
    dt = time.time() - t0
    per = dt / len(rows)
    sizes = {"dev": 13020, "test": 9300}
    screen = 8 * 2 * round(0.3 * sizes["dev"])
    final = 5 * 2 * (sizes["dev"] + sizes["test"])
    calls = screen + final + 5 * 300
    est = {"slug": slug, "n": len(rows), "seconds": round(dt, 1), "sec_per_call": round(per, 4), "calls_planned": calls, "gpu_hours_if_all_like_this": round(calls * per / 3600, 2)}
    os.makedirs(RUNS, exist_ok=True)
    json.dump(est, open(os.path.join(RUNS, "pilot.json"), "w"), indent=1)
    print(json.dumps(est))
    if hasattr(client, "unload"):
        client.unload(model.tag)
    return 0


def cmd_phone(*slugs):
    return phone_bench(list(slugs))


COMMANDS = {"parity": parity, "gpu-audit": gpu_audit, "api-audit": api_audit, "run-rules": cmd_run_rules, "run-model": cmd_run_model, "explain": cmd_explain, "pilot": cmd_pilot,
            "phone": cmd_phone}

if __name__ == "__main__":
    sys.exit(COMMANDS[sys.argv[1]](*sys.argv[2:]))
