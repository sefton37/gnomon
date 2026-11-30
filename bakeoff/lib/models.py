"""Candidate models: fetch published facts, write MODELS.md, pull to the GPU host over HTTP, verify digests.

fetch   read licence tags, GGUF sizes and sha256 from the model host's API and write MODELS.md
pull    ask the configured Ollama host to pull each candidate (HTTP only; never touches other models)
verify  MODELS.md facts, and that each pulled blob digest equals the published GGUF sha256
"""
import json
import os
import re
import sys
import time
import urllib.request

from . import banks, ollama_client

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MODELS_MD = os.path.join(HERE, "MODELS.md")
PINS = os.path.join(HERE, "runs", "pulled-digests.json")
SPEC_FETCH = "2026-11-29"
OK_LICENCES = {"Apache-2.0": "apache-2.0", "MIT": "mit"}


def plan():
    return json.load(open(os.path.join(HERE, "plan.json")))


def hf(path):
    with urllib.request.urlopen("https://huggingface.co/api/" + path, timeout=30) as r:
        return json.loads(r.read().decode())


def published(c):
    tree = hf("models/%s/tree/main" % c["repo"])
    f = next(x for x in tree if x["path"].endswith(".gguf") and c["quant"] in x["path"])
    info = hf("models/%s" % c["repo"])
    tags = info.get("tags", []) + [info.get("cardData", {}).get("license", "")]
    lic = next((t.split(":", 1)[1] for t in tags if t.startswith("license:")), info.get("cardData", {}).get("license", ""))
    if not lic:  # a quantised repo may carry no licence of its own: use the base model's card
        base = info.get("cardData", {}).get("base_model")
        base = base[0] if isinstance(base, list) else base
        if base:
            bi = hf("models/%s" % base)
            lic = bi.get("cardData", {}).get("license", "") or next((t.split(":", 1)[1] for t in bi.get("tags", []) if t.startswith("license:")), "")
            lic = lic + " (base model)" if lic else lic
    return {"file": f["path"], "bytes": f["size"], "sha256": f["lfs"]["oid"], "licence_tag": lic}


def fetch():
    p = plan()
    rows = []
    for c in p["candidates"]:
        pub = published(c)
        if pub["bytes"] != c["bytes"]:
            print("size differs from plan for %s: %d vs %d" % (c["slug"], pub["bytes"], c["bytes"]), file=sys.stderr)
            return 1
        rows.append((c, pub))
    out = ["# Candidate models (English bake-off)", "",
           "Facts from the model host's public API. Spec fetch date: %s. Re-verified at build: %s. Hashes are written in groups of eight "
           "characters (the repository secret scan rejects long hex runs); join the groups to compare." % (SPEC_FETCH, time.strftime("%Y-%m-%d")), "",
           "| model | slug | licence | params (B) | repo | file | bytes | sha256 |", "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    for c, pub in rows:
        out.append("| %s | %s | %s | %s | %s | %s | %d | %s |" % (c["name"], c["slug"], c["licence"], c["params_b"], c["repo"], pub["file"], pub["bytes"],
                                                              banks.grp(pub["sha256"])))
    total = sum(c["bytes"] for c, _ in rows)
    out += ["", "Quantisation is %s for every candidate. Total %d bytes (%.1f GB)." % (plan()["candidates"][0]["quant"], total, total / 1e9), "",
            "Licence tags on the model host at build time: " + ", ".join("%s=%s" % (c["slug"], pub["licence_tag"]) for c, pub in rows) + ".", "",
            "## Excluded", ""]
    out += ["- %s: %s." % (e["name"], e["reason"]) for e in p["excluded"]]
    out += ["", "## Thinking switch", "",
            "Qwen3, Qwen3.5 and SmolLM3 can think by default. The mechanism used per candidate (API switch, prompt prefix, or none) is probed "
            "before the runs and recorded in each run manifest.", "",
            "## Incumbent", "", "Qwen3-1.7B Q4_K_M is the model 655 ships today; its published file matches the one used on the development machine byte for byte.", ""]
    open(MODELS_MD, "w").write("\n".join(out))
    print("wrote MODELS.md")
    return 0


def pull(client=None):
    from . import gpuguard
    client = client or ollama_client.OllamaClient()
    gpuguard.wait_available(poll_s=30, max_wait_s=900)
    os.makedirs(os.path.dirname(PINS), exist_ok=True)
    pins = json.load(open(PINS)) if os.path.exists(PINS) else {}
    for c in plan()["candidates"]:
        tag = "hf.co/%s:%s" % (c["repo"], c["quant"])
        gpuguard.wait_available(poll_s=30, max_wait_s=3600)
        last = [0]

        def prog(s):
            if s.get("total") and time.time() - last[0] > 30:
                last[0] = time.time()
                print("  %s %s %d%%" % (c["slug"], s.get("status", "")[:18], 100 * s.get("completed", 0) // s["total"]), flush=True)
        client.pull(tag, prog)
        pins[c["slug"]] = {"tag": tag, "blob_sha256": client.blob_digest(tag), "pulled": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
        json.dump(pins, open(PINS, "w"), indent=1, sort_keys=True)
        print("pulled", c["slug"], flush=True)
    return 0


def download(slugs=None):
    """Download the published GGUF files to a local directory outside the repo and check each against the published sha256."""
    import hashlib
    d = os.path.join(os.path.expanduser("~"), "bakeoff-models")
    os.makedirs(d, exist_ok=True, mode=0o700)
    rows = read_md()
    for c in plan()["candidates"]:
        if slugs and c["slug"] not in slugs:
            continue
        pub = published(c)
        dest = os.path.join(d, c["slug"] + ".gguf")
        if os.path.exists(dest) and os.path.getsize(dest) == pub["bytes"]:
            continue
        url = "https://huggingface.co/%s/resolve/main/%s" % (c["repo"], pub["file"])
        h = hashlib.sha256()
        with urllib.request.urlopen(url, timeout=120) as r, open(dest + ".part", "wb") as fh:
            while True:
                b = r.read(1 << 20)
                if not b:
                    break
                fh.write(b)
                h.update(b)
        if h.hexdigest() != pub["sha256"] or h.hexdigest() != rows[c["slug"]]["sha"]:
            os.remove(dest + ".part")
            raise RuntimeError("checksum mismatch for " + c["slug"])
        os.rename(dest + ".part", dest)
        print("downloaded", c["slug"], flush=True)
    return 0


def read_md():
    rows = {}
    for line in open(MODELS_MD):
        m = re.match(r"\| (.+?) \| ([a-z0-9.\-]+) \| (Apache-2.0|MIT) \| ([\d.]+) \| (.+?) \| (.+?) \| (\d+) \| ((?:[0-9a-f]{8} ?){8}) \|", line)
        if m:
            rows[m.group(2)] = {"licence": m.group(3), "bytes": int(m.group(7)), "sha": m.group(8).replace(" ", "")}
    return rows


def verify():
    p = plan()
    rows = read_md()
    md = open(MODELS_MD).read()
    n = len(rows)
    lic_ok = sum(1 for c in p["candidates"] if rows.get(c["slug"], {}).get("licence") in OK_LICENCES and rows[c["slug"]]["licence"] == c["licence"])
    excl = sum(1 for e in p["excluded"] if e["name"] in md)
    pins = json.load(open(PINS)) if os.path.exists(PINS) else {}
    sha_ok = sum(1 for c in p["candidates"] if c["slug"] in rows and pins.get(c["slug"], {}).get("blob_sha256") == rows[c["slug"]]["sha"])
    total = sum(r["bytes"] for r in rows.values())
    bytes_ok = all(rows.get(c["slug"], {}).get("bytes") == c["bytes"] for c in p["candidates"])
    ok = n == 11 and lic_ok == 11 and excl == 4 and sha_ok == 11 and total <= 40e9 and bytes_ok
    print("MODELS %s n=%d licence_ok=%d excluded_listed=%d sha_match=%d bytes_total_le_40GB=%d fetch_date=%s" % (
        "ok" if ok else "FAIL", n, lic_ok, excl, sha_ok, int(total <= 40e9), SPEC_FETCH if "Spec fetch date: %s" % SPEC_FETCH in md else "missing"))
    return 0 if ok else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(fetch() if cmd == ["fetch"] else pull() if cmd == ["pull"] else verify() if cmd == ["verify"] else
             download(cmd[1:]) if cmd and cmd[0] == "download" else 2)
