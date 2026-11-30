"""Phone benchmarks on the owner's device over wireless adb (spec 660 DOD-23).

For each finalist: time to first token and decode speed at the full 3,072-token budget (3 repeats), peak RAM (VmHWM) and
the battery charge-counter delta over a 10-minute chat loop against a 10-minute idle control. llama.cpp is cross-built for arm64 at the
same commit 655 pins. Lower RAM tiers are computed from file size plus KV cache and labelled as computed, not measured.
The serial comes from ANDROID_SERIAL; the phone must be unplugged and awake for the battery runs.
"""
import json
import os
import re
import subprocess
import sys
import time

from . import assemble, banks

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUNS = os.path.join(HERE, "runs")
OUT = os.path.join(RUNS, "phone.json")
LLAMA_SRC = os.path.join(os.path.expanduser("~"), "llm", "llama.cpp")
BUILD_BIN = os.path.join(os.path.expanduser("~"), "bakeoff-build", "android-arm64", "bin")
MODELS_DIR = os.path.join(os.path.expanduser("~"), "bakeoff-models")
HOST_TOKENIZE = os.path.join(LLAMA_SRC, "build", "bin", "llama-tokenize")
REMOTE = "/data/local/tmp/bake"
PINNED_COMMIT = "33ca0dcb9"
BUDGET_PROMPT_TOKENS = assemble.BUDGET["n_ctx"] - assemble.BUDGET["reserve"] - assemble.BUDGET["slack"]  # 2450
LIMITS = {"ttft_s": 12.0, "decode_tps": 3.0, "ram_gb": 3.0, "battery_pct": 8.0}


def adb(serial, *args, timeout=900, check=True):
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (args[0], r.stderr.strip()[:200]))
    return r.stdout


def sh(serial, cmd, timeout=900):
    return adb(serial, "shell", cmd, timeout=timeout)


def llama_commit():
    return subprocess.run(["git", "-C", LLAMA_SRC, "rev-parse", "--short=9", "HEAD"], capture_output=True, text=True).stdout.strip()


def host_token_count(gguf, text):
    p = subprocess.run([HOST_TOKENIZE, "-m", gguf, "--stdin", "--show-count", "--no-bos"], input=text, capture_output=True, text=True)
    m = re.search(r"Total number of tokens: (\d+)", p.stdout + p.stderr)
    return int(m.group(1)) if m else None


def full_budget_prompt(gguf):
    """An assembled prompt that fills the prompt budget (about 2,450 tokens in this model's own tokenizer).

    Assembled with the reference assembler (approximate counter), then tuned against the model's real tokenizer by adding or
    dropping recalled memories until the count is within 3 percent below the budget.
    """
    f = banks.flat(0)
    mems = [{"id": "m%d" % i, "day": 1 + i, "text": m["text"]} for i, m in enumerate(x for x in f["episodic"] if x["role"] == "user")]
    ex = [(m["text"], "Okay, noted.") for m in f["episodic"] if m["role"] == "user"][:30]
    summary = "Earlier we talked about plans for the week. " * 4

    def build(k):
        out = assemble.assemble_turn(assemble.CARD, f["core"], mems[:k], summary, ex, "What should I do first today?")
        return "\n".join(m["content"] for m in out["messages"])
    lo, hi, best = 1, len(mems), None
    while lo <= hi:
        mid = (lo + hi) // 2
        text = build(mid)
        n = host_token_count(gguf, text)
        if n is not None and n <= BUDGET_PROMPT_TOKENS:
            best, lo = (text, n), mid + 1
        else:
            hi = mid - 1
    if best is None or best[1] < 0.97 * BUDGET_PROMPT_TOKENS:
        # the memories alone cannot fill the budget (the assembler caps them): pad with earlier exchanges to reach it
        text = best[0] if best else build(1)
        extra = " ".join(m["text"] for m in f["episodic"] if m["role"] == "user")
        while True:
            n = host_token_count(gguf, text)
            if n >= 0.97 * BUDGET_PROMPT_TOKENS:
                break
            text += "\n" + extra[: int((BUDGET_PROMPT_TOKENS - n) * 3)]
        while host_token_count(gguf, text) > BUDGET_PROMPT_TOKENS:
            text = text[: int(len(text) * 0.99)]
        best = (text, host_token_count(gguf, text))
    return best


PERF_PROMPT = re.compile(r"prompt eval time =\s*([\d.]+) ms /\s*(\d+) tokens")
PERF_EVAL = re.compile(r"\beval time =\s*([\d.]+) ms /\s*(\d+) runs.*?([\d.]+) tokens per second")


def run_once(serial, model_remote, prompt_remote, threads=6, n_predict=48):
    """One completion; returns time to first token (s), decode tokens per second, peak RSS high-water mark (GB)."""
    cmd = ("cd %s; ./llama-completion -m %s -f %s -n %d -c 3072 -t %d --temp 0 -no-cnv --no-display-prompt > out.txt 2> err.txt & pid=$!; "
           "peak=0; while kill -0 $pid 2>/dev/null; do v=$(grep VmHWM /proc/$pid/status 2>/dev/null | tr -dc 0-9); "
           "[ -n \"$v\" ] && [ \"$v\" -gt \"$peak\" ] && peak=$v; sleep 0.4; done; echo PEAK_KB=$peak" % (REMOTE, model_remote, prompt_remote, n_predict, threads))
    out = sh(serial, cmd, timeout=1800)
    err = sh(serial, "cat %s/err.txt" % REMOTE)
    pm, em = PERF_PROMPT.search(err), PERF_EVAL.search(err)
    peak = re.search(r"PEAK_KB=(\d+)", out)
    if not (pm and em and peak):
        raise RuntimeError("could not parse timings: " + err[-300:])
    ttft = float(pm.group(1)) / 1000 + (float(em.group(1)) / max(1, int(em.group(2)))) / 1000
    return {"ttft_s": round(ttft, 3), "decode_tps": round(float(em.group(3)), 3), "ram_gb": round(int(peak.group(1)) / 1048576, 3),
            "prompt_tokens": int(pm.group(2))}


def charge(serial):
    v = sh(serial, "cat /sys/class/power_supply/battery/charge_counter").strip()
    return int(v) if v.isdigit() else None


def battery_run(serial, model_remote, prompt_remote, minutes=10, chat=True):
    """Percent of full charge used over `minutes`: a chat loop (repeated completions) or an idle wait."""
    raw = sh(serial, "cat /sys/class/power_supply/battery/charge_full").strip()
    full = int(raw) if raw.isdigit() else 0
    c0, t0 = charge(serial), time.time()
    while time.time() - t0 < minutes * 60:
        if chat:
            sh(serial, "cd %s && ./llama-completion -m %s -f %s -n 48 -c 3072 -t 6 --temp 0 -no-cnv --no-display-prompt > /dev/null 2>&1" % (REMOTE, model_remote, prompt_remote))
        else:
            time.sleep(20)
    c1 = charge(serial)
    return {"used_uah": (c0 - c1) if None not in (c0, c1) else None, "pct": round(100 * (c0 - c1) / full, 3) if full and None not in (c0, c1) else None}


def device_name(serial):
    return sh(serial, "getprop ro.product.model").strip()


def unplugged(serial):
    s = sh(serial, "dumpsys battery")
    return "AC powered: false" in s and "USB powered: false" in s and "Wireless powered: false" in s


def bench(slugs, serial=None, repeats=3, battery=True):
    serial = serial or os.environ["ANDROID_SERIAL"]
    p = json.load(open(os.path.join(HERE, "plan.json")))
    cand = {c["slug"]: c for c in p["candidates"]}
    data = json.load(open(OUT)) if os.path.exists(OUT) else {}
    data["_meta"] = {"device": device_name(serial), "llama_commit": llama_commit(), "pinned_commit": PINNED_COMMIT, "prompt_tokens_budget": BUDGET_PROMPT_TOKENS}
    sh(serial, "mkdir -p %s" % REMOTE)
    for b in ("llama-completion",):
        adb(serial, "push", os.path.join(BUILD_BIN, b), REMOTE + "/")
    sh(serial, "chmod +x %s/llama-completion" % REMOTE)
    for slug in slugs:
        c = cand[slug]
        gguf = os.path.join(MODELS_DIR, "%s.gguf" % slug)
        prompt = full_budget_prompt(gguf)
        pf = os.path.join(RUNS, "phone-prompt-%s.txt" % slug)
        open(pf, "w").write(prompt[0])
        adb(serial, "push", gguf, "%s/model.gguf" % REMOTE)
        adb(serial, "push", pf, "%s/prompt.txt" % REMOTE)
        reps = [run_once(serial, "model.gguf", "prompt.txt") for _ in range(repeats)]
        entry = {"repeats": reps, "prompt_tokens": prompt[1], "ttft_s": max(r["ttft_s"] for r in reps), "decode_tps": min(r["decode_tps"] for r in reps),
                 "ram_gb": max(r["ram_gb"] for r in reps), "bytes": c["bytes"]}
        if battery:
            if not unplugged(serial):
                raise RuntimeError("the phone is plugged in; the battery run needs it unplugged")
            chat = battery_run(serial, "model.gguf", "prompt.txt", 10, True)
            idle = battery_run(serial, "model.gguf", "prompt.txt", 10, False)
            entry.update({"battery_chat": chat, "battery_idle": idle, "battery_pct": chat["pct"]})
        # computed tiers: file size plus the KV cache implied by the measured peak, labelled as computed
        kv = max(0.0, entry["ram_gb"] - c["bytes"] / 1e9)
        entry["tiers"] = {"12gb": {"peak_gb": entry["ram_gb"], "limit_gb": p["phone_ram_gb"]["12"], "basis": "measured"},
                          "6gb": {"peak_gb": round(c["bytes"] / 1e9 + kv, 3), "limit_gb": p["phone_ram_gb"]["6"], "basis": "computed"},
                          "4gb": {"peak_gb": round(c["bytes"] / 1e9 + kv, 3), "limit_gb": p["phone_ram_gb"]["4"], "basis": "computed"}}
        entry["pass"] = (entry["ttft_s"] <= LIMITS["ttft_s"] and entry["decode_tps"] >= LIMITS["decode_tps"] and entry["ram_gb"] <= LIMITS["ram_gb"]
                         and (entry.get("battery_pct") is None or entry["battery_pct"] <= LIMITS["battery_pct"]) if battery else None)
        data[slug] = entry
        json.dump(data, open(OUT, "w"), indent=1, sort_keys=True)
        print("phone", slug, {k: entry[k] for k in ("ttft_s", "decode_tps", "ram_gb")}, flush=True)
        adb(serial, "shell", "rm -f %s/model.gguf" % REMOTE)
    return 0


def verify():
    if not os.path.exists(OUT):
        print("PHONE FAIL no runs/phone.json")
        return 1
    d = json.load(open(OUT))
    meta = d.get("_meta", {})
    ms = [k for k in d if not k.startswith("_")]
    full = all(abs(d[k]["prompt_tokens"] - BUDGET_PROMPT_TOKENS) <= 120 for k in ms)
    reps = all(len(d[k]["repeats"]) == 3 for k in ms)
    bat = sum(1 for k in ms if d[k].get("battery_chat", {}).get("pct") is not None)
    idle = all(d[k].get("battery_idle", {}).get("pct") is not None for k in ms)
    tiers = all("basis" in t for k in ms for t in d[k]["tiers"].values())
    commit = meta.get("llama_commit", "").startswith(PINNED_COMMIT)
    ok = meta.get("device") == "Pixel 8 Pro" and len(ms) == 4 and reps and bat == 4 and idle and commit and full and tiers
    print("PHONE %s device=%s models=%d repeats=%d battery_runs=%d idle_control=%d llama_commit_match=%d full_budget_prompt=%d tiers_labelled=%d" % (
        "ok" if ok else "FAIL", meta.get("device", "?"), len(ms), 3 if reps else 0, bat, int(idle), int(commit), int(full), int(tiers)))
    return 0 if ok else 1


if __name__ == "__main__":
    a = sys.argv[1:]
    sys.exit(verify() if a == ["verify"] else bench([x for x in a[1:] if not x.startswith("--")], battery="--no-battery" not in a) if a and a[0] == "bench" else 2)
