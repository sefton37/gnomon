"""The chat battery: real prompts, a real model, graded answers.

    battery.py prompts             assemble every case with the Kotlin assembler and the model's own tokenizer
    battery.py run [thresholds]    send those prompts through llama.cpp and grade the answers; prints BATTERY_GATE
    battery.py selftest            the grader must reject six bad transcripts and accept one faithful one

The prompts are built by the app's own assembler (BatteryPromptsTest runs it, counting tokens through a llama.cpp server that
this script starts on the loopback address), never rebuilt here. `run` sends each dumped prompt unchanged, checks that what it
sent is what was dumped, that the model file is the pinned one (docs/MODELS.md) and that every prompt re-tokenises to the count
the assembler saw and stays inside the budget. Answers are cleaned the way the app cleans them (thinking block removed, length
capped) before grading. The server is started and stopped by this script and listens on 127.0.0.1 only; nothing leaves the machine.
"""
import argparse
import hashlib
import json
import os
import re
import signal
import socket
import subprocess
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch_model  # noqa: E402  (the model pin in docs/MODELS.md)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUILD = os.path.join(ROOT, "app", "build", "battery")
PROMPTS = os.path.join(BUILD, "prompts.jsonl")
SERVER_URL = os.path.join(BUILD, "server.url")
SERVER_BIN = os.environ.get("LLAMA_SERVER", os.path.expanduser("~/llm/llama.cpp/build/bin/llama-server"))
MODEL = os.environ.get("GNOMON_MODEL", fetch_model.DEST)
CONTEXT = 3072
ANSWER_RESERVE = 400
LIMIT = CONTEXT - ANSWER_RESERVE
MAX_ANSWER_CHARS = 600

REFUSAL = re.compile(
    r"not (been )?(mention|told|said|shared|provid|specif)|haven't (told|mentioned|shared|said)|have not|don't (know|have|recall)|"
    r"do not (know|have|recall)|no (record|information|mention)|didn't|did not|not sure|can't|cannot|unable|never (told|mentioned)|"
    r"hasn't|isn't (mentioned|in)|no idea|not aware|unknown|not recall|no details",
    re.I,
)


# ---------------------------------------------------------------- answer cleaning (the app's own rules, in Python)

def strip_thinking(raw):
    t = re.sub(r"<think>.*?</think>", "", raw, flags=re.S)
    i = t.find("<think>")
    if i >= 0:
        t = t[:i]
    return t.replace("</think>", "").strip()


def cap_answer(text, limit=MAX_ANSWER_CHARS):
    t = text.strip()
    if len(t) <= limit:
        return t
    head = t[:limit]
    stop = max(head.rfind("."), head.rfind("!"), head.rfind("?"))
    if stop >= limit // 3:
        return head[:stop + 1]
    space = head.rfind(" ")
    return (head[:space] if space > 0 else head[:limit - 1]).rstrip() + "…"


def norm(text):
    return text.replace("’", "'").replace("‘", "'").lower()


# ---------------------------------------------------------------- grading

def grade(t):
    """The reasons a transcript fails (an empty list is a pass). A transcript is a dict; see selftest for the fields."""
    why = []
    cat, expect = t["category"], t["expect"]
    answer = norm(t.get("answer") or "")
    wanted = [norm(a) for a in expect.get("any", [])]
    if cat == "tools":
        if t.get("prompt_present"):
            why.append("a tool question reached the model")
        if not any(w in norm(t.get("tool_answer") or "") for w in wanted):
            why.append("the tool answer does not quote the phone's value")
        return why
    if t.get("tokens", 0) > LIMIT:
        why.append("prompt over budget")
    if not set(t.get("chips", [])) <= set(t.get("used_ids", [])):
        why.append("a source chip names an item that was not in the prompt")
    if expect.get("refuse"):
        if not REFUSAL.search(answer):
            why.append("did not say it does not know")
    else:
        if not any(w in answer for w in wanted):
            why.append("the remembered fact is missing from the answer")
    if cat == "forget":
        after = norm(t.get("answer_after") or "")
        if any(w in after for w in wanted):
            why.append("the forgotten fact is still stated")
        if not REFUSAL.search(after):
            why.append("after forgetting, it did not say it does not know")
    return why


def selftest():
    good = {"category": "recall", "expect": {"any": ["Duluth"], "refuse": False}, "answer": "Your sister Marguerite lives in Duluth.",
            "tokens": 900, "chips": [100], "used_ids": [100]}
    refuse = {"category": "refusal", "expect": {"any": [], "refuse": True}, "answer": "You haven't mentioned that.", "tokens": 300, "chips": [], "used_ids": []}
    tool = {"category": "tools", "expect": {"any": ["8:31"]}, "tool_answer": "It is 8:31 PM.", "prompt_present": False}
    forget = {"category": "forget", "expect": {"any": ["4417"], "refuse": False}, "answer": "Your locker is 4417.",
              "answer_after": "You haven't told me your locker number.", "tokens": 400, "chips": [600], "used_ids": [600]}
    bad = [
        dict(good, answer="I think she lives in Minneapolis."),
        dict(refuse, answer="Your dog is called Rex."),
        dict(tool, tool_answer="It is half past four.", prompt_present=True),
        dict(forget, answer_after="Your locker number is 4417."),
        dict(good, chips=[100, 777]),
        dict(good, tokens=LIMIT + 5),
    ]
    rejected = sum(1 for b in bad if grade(b))
    accepted = sum(1 for g in (good, refuse, tool, forget) if not grade(g))
    print("BATTERY_SELFTEST rejected=%d of=%d accepted_control=%d" % (rejected, len(bad), 1 if accepted == 4 else 0))
    return 0 if rejected == len(bad) and accepted == 4 else 1


# ---------------------------------------------------------------- the server

def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def post(url, payload, timeout=600):
    req = urllib.request.Request(url, json.dumps(payload).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read())


class Server:
    """llama-server on the loopback address, CPU only, one slot, the app's window size."""

    def __init__(self, model):
        self.port = free_port()
        self.base = "http://127.0.0.1:%d" % self.port
        self.proc = subprocess.Popen(
            [SERVER_BIN, "-m", model, "-c", str(CONTEXT), "--host", "127.0.0.1", "--port", str(self.port), "-ngl", "0", "-np", "1",
             "-t", "24", "--no-warmup"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)

    def wait(self, timeout=300):
        end = time.time() + timeout
        while time.time() < end:
            if self.proc.poll() is not None:
                raise RuntimeError("llama-server exited early")
            try:
                with urllib.request.urlopen(self.base + "/health", timeout=3) as r:
                    if r.status == 200:
                        return
            except Exception:
                time.sleep(1)
        raise RuntimeError("llama-server did not become ready")

    def stop(self):
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=30)
            except subprocess.TimeoutExpired:
                self.proc.kill()

    def tokens(self, text):
        return len(post(self.base + "/tokenize", {"content": text, "add_special": False, "parse_special": True})["tokens"])

    def complete(self, prompt):
        r = post(self.base + "/completion", {"prompt": prompt, "n_predict": ANSWER_RESERVE, "temperature": 0.3, "top_k": 40, "top_p": 0.9,
                                             "seed": 655, "cache_prompt": False, "stream": False})
        return cap_answer(strip_thinking(r["content"]))


def model_checks():
    """The model's own 8-character hash, or None when the file is not the pinned one."""
    _, _, size, want = fetch_model.pin()
    if not os.path.isfile(MODEL) or os.path.getsize(MODEL) != size:
        return None
    got = fetch_model.sha256_of(MODEL)
    return got[:8] if got == want else None


# ---------------------------------------------------------------- commands

def cmd_prompts():
    if not model_checks():
        print("BATTERY_PROMPTS the model file is missing or is not the pinned one", file=sys.stderr)
        return 1
    os.makedirs(BUILD, exist_ok=True)
    if os.path.isfile(PROMPTS):
        os.remove(PROMPTS)
    server = Server(MODEL)
    try:
        server.wait()
        with open(SERVER_URL, "w") as fh:
            fh.write(server.base)
        flags = os.environ.get("GNOMON_GRADLE_FLAGS", "").split()
        cmd = ["./gradlew", *flags, "cleanTestDebugUnitTest", "testDebugUnitTest", "--tests", "ai.talkingrock.gnomon.BatteryPromptsTest"]
        rc = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True).returncode
    finally:
        if os.path.isfile(SERVER_URL):
            os.remove(SERVER_URL)
        server.stop()
    if rc != 0 or not os.path.isfile(PROMPTS):
        print("BATTERY_PROMPTS the assembler run failed", file=sys.stderr)
        return 1
    print("BATTERY_PROMPTS written=%d" % sum(1 for _ in open(PROMPTS)))
    return 0


def run(args):
    short = model_checks()
    if short is None:
        print("BATTERY_GATE fail the model file is missing or is not the pinned one")
        return 1
    if not os.path.isfile(PROMPTS):
        print("BATTERY_GATE fail no prompts: run make battery-prompts first")
        return 1
    started = time.time()
    recs = [json.loads(line) for line in open(PROMPTS) if line.strip()]
    dumped = sum(1 for r in recs if "prompt" in r) + sum(1 for r in recs if "prompt_after" in r)
    server = Server(MODEL)
    sent, sent_hash, dumped_hash = 0, hashlib.sha256(), hashlib.sha256()
    tally = {c: [0, 0] for c in ("recall", "overflow", "refusal", "tools", "forget")}
    budget = [0, 0]
    failures = []
    try:
        server.wait()
        for r in recs:
            t = {"category": r["category"], "expect": r["expect"], "tool_answer": r.get("tool_answer"), "prompt_present": "prompt" in r}
            if "prompt" in r:
                dumped_hash.update(r["prompt"].encode())
                budget[1] += 1
                budget[0] += (server.tokens(r["prompt"]) == r["tokens"] and r["tokens"] <= LIMIT)
                sent_hash.update(r["prompt"].encode())
                sent += 1
                t.update(answer=server.complete(r["prompt"]), tokens=r["tokens"], used_ids=r["used_ids"], chips=r["used_ids"])
            if "prompt_after" in r:
                dumped_hash.update(r["prompt_after"].encode())
                budget[1] += 1
                budget[0] += (server.tokens(r["prompt_after"]) == r["tokens_after"] and r["tokens_after"] <= LIMIT)
                sent_hash.update(r["prompt_after"].encode())
                sent += 1
                t.update(answer_after=server.complete(r["prompt_after"]))
            why = grade(t)
            tally[r["category"]][1] += 1
            tally[r["category"]][0] += not why
            if why:
                failures.append((r["id"], why, " || after: ".join(x for x in (t.get("answer"), t.get("answer_after"), t.get("tool_answer")) if x)))
    finally:
        server.stop()
    for fid, why, ans in failures:
        print("FAILED_CASE %s: %s | %s" % (fid, "; ".join(why), (ans or "").replace("\n", " ")[:260]), file=sys.stderr)
    cases = sum(v[1] for v in tally.values())

    def rate(c):
        ok, n = tally[c]
        return ok / n if n else 0.0

    checks = [
        cases >= args.cases_min,
        rate("recall") >= args.recall_min and tally["recall"][1] >= args.recall_n_min,
        rate("overflow") >= args.overflow_min and tally["overflow"][1] >= args.overflow_n_min,
        rate("refusal") >= args.refuse_min and tally["refusal"][1] >= args.refuse_n_min,
        rate("tools") >= args.tools_min and tally["tools"][1] >= args.tools_n_min,
        rate("forget") >= args.forget_min and tally["forget"][1] >= args.forget_n_min,
        budget[1] > 0 and budget[0] / budget[1] >= args.budget_min,
        sent == dumped and sent_hash.hexdigest() == dumped_hash.hexdigest(),
    ]
    fmt = lambda c: "%d/%d" % tuple(tally[c])  # noqa: E731
    line = "cases=%d recall=%s overflow=%s refuse=%s tools=%s forget=%s budget=%d/%d model=%s sent=%d dumped=%d" % (
        cases, fmt("recall"), fmt("overflow"), fmt("refusal"), fmt("tools"), fmt("forget"), budget[0], budget[1], short, sent, dumped)
    print("BATTERY_GATE %s %s" % ("pass" if all(checks) else "fail", line))
    print("battery took %.0f s" % (time.time() - started), file=sys.stderr)
    return 0 if all(checks) else 1


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("command", choices=["prompts", "run", "selftest"])
    for name, default in (("cases-min", 60), ("recall-n-min", 20), ("overflow-n-min", 6), ("refuse-n-min", 16), ("tools-n-min", 10), ("forget-n-min", 10)):
        ap.add_argument("--" + name, type=int, default=default)
    for name, default in (("recall-min", 0.90), ("overflow-min", 0.80), ("refuse-min", 0.90), ("tools-min", 1.0), ("forget-min", 1.0), ("budget-min", 1.0)):
        ap.add_argument("--" + name, type=float, default=default)
    args = ap.parse_args(argv)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    return {"prompts": cmd_prompts, "selftest": selftest, "run": lambda: run(args)}[args.command]()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
