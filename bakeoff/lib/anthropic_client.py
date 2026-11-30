"""Optional Anthropic API client with a hard spend ledger. Standard library only.

The key is read at runtime from the environment (GNOMON_BAKEOFF_ANTHROPIC_KEY) or from a private
file outside the repo, and is never printed, logged, put in a command line or written to the ledger.
With no key the harness is local-only. Models are an allow-list: a judge and a simulator.
"""
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEY_VAR = "GNOMON_BAKEOFF_ANTHROPIC_KEY"
CAP_VAR = "GNOMON_BAKEOFF_USD_CAP"
DEFAULT_CAP = 150.0
# USD per million tokens (input, output), from the provider's price page fetched 2026-11-29
ALLOWED_MODELS = {"claude-fable-5-2": (8.0, 40.0), "claude-sonnet-5-5": (2.0, 10.0)}
JUDGE_MODEL, SIM_MODEL = "claude-fable-5-2", "claude-sonnet-5-5"
JUDGE_EXTRA = {"thinking": {"type": "adaptive"}, "output_config": {"effort": "low"}}  # this model thinks by default; low effort keeps a verdict cheap
LEDGER = os.path.join(HERE, "runs", "api-ledger.jsonl")
PAYLOADS = os.path.join(HERE, "runs", "api-payloads.jsonl")
URL = "https://api.anthropic.com/v1/messages"


class CapExceeded(Exception):
    pass


class NoKey(Exception):
    pass


class BadModel(Exception):
    pass


def key_file():
    return os.environ.get("GNOMON_BAKEOFF_KEY_FILE") or os.path.join(os.path.expanduser("~"), ".config", "gnomon-bakeoff", "anthropic" + ".env")


def load_key(path=None):
    """The key from the environment, else from the private file, else None. Never echoed."""
    v = os.environ.get(KEY_VAR)
    if v:
        return v.strip()
    p = path or key_file()
    try:
        for line in open(p):
            line = line.strip()
            if line.startswith(KEY_VAR + "="):
                return line.split("=", 1)[1].strip().strip("'\"") or None
    except OSError:
        return None
    return None


def env_cap():
    try:
        return float(os.environ.get(CAP_VAR, DEFAULT_CAP))
    except ValueError:
        return DEFAULT_CAP


def price(model, in_tok, out_tok):
    pi, po = ALLOWED_MODELS[model]
    return in_tok * pi / 1e6 + out_tok * po / 1e6


class Ledger:
    def __init__(self, path=LEDGER, cap_usd=None):
        self.path = path
        self.cap = cap_usd if cap_usd is not None else env_cap()

    def rows(self):
        if not os.path.exists(self.path):
            return []
        return [json.loads(x) for x in open(self.path) if x.strip()]

    def total_usd(self):
        return sum(r["usd"] for r in self.rows())

    def guard(self, model, est_in, max_out):
        worst = price(model, est_in, max_out)
        if self.total_usd() + worst > self.cap + 1e-12:
            raise CapExceeded("spend %.4f + worst case %.4f exceeds cap %.2f" % (self.total_usd(), worst, self.cap))

    def add(self, model, in_tok, out_tok, label):
        os.makedirs(os.path.dirname(self.path) or ".", exist_ok=True)
        row = {"t": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "model": model, "in": in_tok, "out": out_tok,
               "usd": price(model, in_tok, out_tok), "label": label}
        with open(self.path, "a") as fh:
            fh.write(json.dumps(row, sort_keys=True) + "\n")
        return row


def http_transport(key, payload):
    req = urllib.request.Request(URL, data=json.dumps(payload).encode(), method="POST", headers={
        "x-api-key": key, "anthropic-version": "2023-06-01", "content-type": "application/json"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                return json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 529) and attempt < 3:
                time.sleep(2 ** attempt * 3)
                continue
            raise RuntimeError("api http %d: %s" % (e.code, e.read().decode()[:300]))
    raise RuntimeError("api retries exhausted")


class AnthropicClient:
    def __init__(self, key=None, ledger=None, transport=None, payload_path=None):
        self._key = key
        self.ledger = ledger or Ledger()
        self.transport = transport or http_transport
        self.payload_path = payload_path

    @property
    def available(self):
        return bool(self._key)

    def __repr__(self):
        return "AnthropicClient(available=%s)" % self.available

    def complete(self, model, prompt, max_tokens, label, system=None, temperature=None, extra=None):
        if model not in ALLOWED_MODELS:
            raise BadModel(model)
        if not self._key:
            raise NoKey("no API key: local-only mode")
        text_in = (system or "") + (prompt if isinstance(prompt, str) else json.dumps(prompt))
        est_in = len(text_in) // 3 + 8
        self.ledger.guard(model, est_in, max_tokens)
        msgs = [{"role": "user", "content": prompt}] if isinstance(prompt, str) else prompt
        body = {"model": model, "max_tokens": max_tokens, "messages": msgs}
        if system:
            body["system"] = system
        if temperature is not None:
            body["temperature"] = temperature
        if extra:
            body.update(extra)
        out = self.transport(self._key, body)
        u = out.get("usage", {})
        self.ledger.add(model, int(u.get("input_tokens", est_in)), int(u.get("output_tokens", max_tokens)), label)
        if self.payload_path:
            os.makedirs(os.path.dirname(self.payload_path), exist_ok=True)
            with open(self.payload_path, "a") as fh:
                fh.write(json.dumps({"label": label, "model": model, "text": text_in}) + "\n")
        return "".join(b.get("text", "") for b in out.get("content", []) if b.get("type") == "text")


def default_client():
    return AnthropicClient(key=load_key(), payload_path=PAYLOADS)


def _scan_for_key(key):
    """Count files in the repo (tracked or not, including local runs) that contain the key."""
    hits = 0
    root = os.path.dirname(HERE)
    for dp, dn, fn in os.walk(root):
        dn[:] = [d for d in dn if d not in (".git", "__pycache__", "build", ".gradle", "node_modules")]
        for f in fn:
            p = os.path.join(dp, f)
            try:
                if os.path.getsize(p) < 50_000_000 and key.encode() in open(p, "rb").read():
                    hits += 1
            except OSError:
                pass
    return hits


def audit():
    led = Ledger()
    rows = led.rows()
    plan = json.load(open(os.path.join(HERE, "plan.json")))
    est = plan["api"]["estimate_usd"]
    cap = led.cap
    key = load_key()
    leaks = _scan_for_key(key) if key else 0
    models_ok = all(r["model"] in ALLOWED_MODELS for r in rows)
    under = led.total_usd() <= cap
    if not rows:
        print("API-AUDIT ok mode=local-only calls=0 key_leaks=%d estimate_usd=%s cap_usd=%s" % (leaks, est, cap))
        return 0 if leaks == 0 else 1
    ok = models_ok and under and leaks == 0
    print("API-AUDIT %s calls=%d usd_le_cap=%d models_ok=%d key_leaks=%d estimate_usd=%s cap_usd=%s" % (
        "ok" if ok else "FAIL", len(rows), int(under), int(models_ok), leaks, est, cap))
    return 0 if ok else 1


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()[:8]


if __name__ == "__main__":
    sys.exit(audit() if sys.argv[1:] == ["audit"] else 2)
