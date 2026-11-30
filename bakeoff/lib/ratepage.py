"""Phone rating page (layer 3, the anchor). A stdlib server, on demand, never a registered service.

It binds to one named address (from the environment), never the wildcard. Every request needs the shared
link key. Answers are shown anonymously, in shuffled order, with Both bad and a one-line note. Ratings go to
an append-only local file. Nothing here talks to any other machine.
"""
import hmac
import json
import os
import random
import secrets
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CHOICES = {"left", "right", "both_bad", "tie"}
PAGE = """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Rate replies</title><style>
body{font:17px/1.45 system-ui,sans-serif;margin:0;padding:14px;background:#111;color:#eee}
.card{background:#1c1c1c;border-radius:10px;padding:12px;margin:10px 0;white-space:pre-wrap}
.q{color:#9ab}button{font:inherit;width:100%;padding:14px;margin:6px 0;border:0;border-radius:10px;background:#2d5a8a;color:#fff}
button.b{background:#6a3a3a}button.t{background:#444}input{width:100%;box-sizing:border-box;padding:10px;font:inherit;border-radius:8px;border:1px solid #444;background:#181818;color:#eee}
small{color:#889}</style></head><body>
<small id="n"></small><div class="card q" id="q"></div>
<small>Left reply</small><div class="card" id="l"></div><small>Right reply</small><div class="card" id="r"></div>
<button onclick="send('left')">Left is better</button><button onclick="send('right')">Right is better</button>
<button class="t" onclick="send('tie')">About equal</button><button class="b" onclick="send('both_bad')">Both bad</button>
<input id="note" maxlength="200" placeholder="One-line note (optional)">
<script>
const K=new URLSearchParams(location.search).get('t');let cur=null;
async function next(){const r=await fetch('/api/next?t='+encodeURIComponent(K));if(!r.ok){document.body.textContent='Link not accepted.';return}
const j=await r.json();cur=j.pair;document.getElementById('q').textContent=j.prompt;document.getElementById('l').textContent=j.left;
document.getElementById('r').textContent=j.right;document.getElementById('n').textContent=j.done+' rated of '+j.total;document.getElementById('note').value=''}
async function send(c){if(!cur)return;await fetch('/api/rate?t='+encodeURIComponent(K),{method:'POST',headers:{'Content-Type':'application/json'},
body:JSON.stringify({pair:cur,choice:c,note:document.getElementById('note').value})});next()}
next();
</script></body></html>"""


class RatePage:
    def __init__(self, pairs, link_key, ratings_path, host, port=0):
        if host in ("", "0.0.0.0", "::", "0:0:0:0:0:0:0:0"):
            raise ValueError("refusing to bind a wildcard address")
        self.pairs = {p["id"]: p for p in pairs}
        self.key = link_key
        self.ratings_path = ratings_path
        self.orient = {}
        self.lock = threading.Lock()
        self.rng = random.Random(secrets.randbits(32))
        outer = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, code, body, ctype="application/json"):
                b = body.encode() if isinstance(body, str) else body
                self.send_response(code)
                self.send_header("Content-Type", ctype + "; charset=utf-8")
                self.send_header("Content-Length", str(len(b)))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Referrer-Policy", "no-referrer")
                self.end_headers()
                self.wfile.write(b)

            def _auth(self):
                q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
                given = (q.get("t") or [""])[0]
                if hmac.compare_digest(given.encode(), outer.key.encode()):
                    return True
                self._send(401, json.dumps({"error": "unauthorised"}))
                return False

            def do_GET(self):
                if not self._auth():
                    return
                path = urllib.parse.urlparse(self.path).path
                if path == "/":
                    self._send(200, PAGE, "text/html")
                elif path == "/api/next":
                    self._send(200, json.dumps(outer.next_pair()))
                else:
                    self._send(404, json.dumps({"error": "not found"}))

            def do_POST(self):
                if not self._auth():
                    return
                if urllib.parse.urlparse(self.path).path != "/api/rate":
                    return self._send(404, json.dumps({"error": "not found"}))
                n = int(self.headers.get("Content-Length") or 0)
                if n > 4096:
                    return self._send(413, json.dumps({"error": "too large"}))
                try:
                    obj = json.loads(self.rfile.read(n).decode())
                    row = outer.rate(obj["pair"], obj["choice"], str(obj.get("note", ""))[:200])
                except (KeyError, ValueError, TypeError) as e:
                    return self._send(400, json.dumps({"error": str(e)}))
                self._send(200, json.dumps({"ok": True, "done": row["done"]}))

        self.httpd = ThreadingHTTPServer((host, port), H)
        self.port = self.httpd.server_address[1]

    def done_counts(self):
        counts = {pid: 0 for pid in self.pairs}
        if os.path.exists(self.ratings_path):
            for line in open(self.ratings_path):
                try:
                    counts[json.loads(line)["pair"]] += 1
                except (ValueError, KeyError):
                    pass
        return counts

    def next_pair(self):
        with self.lock:
            counts = self.done_counts()
            least = min(counts.values())
            pid = self.rng.choice([p for p, c in counts.items() if c == least])
            p = self.pairs[pid]
            left_is_a = self.rng.random() < 0.5
            self.orient[pid] = left_is_a
            return {"pair": pid, "prompt": p["prompt"], "left": p["a"] if left_is_a else p["b"],
                    "right": p["b"] if left_is_a else p["a"], "done": sum(1 for c in counts.values() if c), "total": len(counts)}

    def rate(self, pid, choice, note):
        if pid not in self.pairs or pid not in self.orient:
            raise ValueError("unknown pair")
        if choice not in CHOICES:
            raise ValueError("bad choice")
        p, left_is_a = self.pairs[pid], self.orient[pid]
        winner = {"both_bad": "both_bad", "tie": "tie"}.get(choice) or (
            p["a_id"] if (choice == "left") == left_is_a else p["b_id"])
        row = {"t": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "pair": pid, "choice": choice, "note": note, "a_id": p["a_id"], "b_id": p["b_id"],
               "winner": winner, "stratum": p.get("stratum"), "left_is_a": left_is_a}
        with self.lock:
            with open(self.ratings_path, "a") as fh:
                fh.write(json.dumps(row, sort_keys=True) + "\n")
                fh.flush()
                os.fsync(fh.fileno())
            row["done"] = sum(1 for c in self.done_counts().values() if c)
        return row

    def serve_forever(self):
        self.httpd.serve_forever()

    def shutdown(self):
        self.httpd.shutdown()
        self.httpd.server_close()


def load_pairs(path=None):
    return json.load(open(path or os.path.join(HERE, "runs", "rating-pairs.json")))


def smoke():
    import tempfile
    import urllib.error
    import urllib.request
    host = os.environ.get("BAKEOFF_RATE_HOST", "localhost")
    pairs = load_pairs()
    d = tempfile.mkdtemp()
    key = secrets.token_urlsafe(12)
    page = RatePage(pairs, key, os.path.join(d, "r.jsonl"), host=host, port=0)
    threading.Thread(target=page.serve_forever, daemon=True).start()
    base = "http://%s:%d" % (host, page.port)

    def call(path, body=None):
        req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None,
                                     headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            return e.code, ""
    try:
        token = call("/api/next")[0] == 401 and call("/api/next?t=wrong")[0] == 401 and call("/api/next?t=" + key)[0] == 200
        j = json.loads(call("/api/next?t=" + key)[1])
        ids = {p["a_id"] for p in pairs} | {p["b_id"] for p in pairs}
        anon = not any(i in json.dumps(j) for i in ids) and not any(i in call("/?t=" + key)[1] for i in ids)
        ok_note = call("/api/rate?t=" + key, {"pair": j["pair"], "choice": "both_bad", "note": "smoke note"})[0] == 200
        row = json.loads(open(os.path.join(d, "r.jsonl")).read().splitlines()[-1])
        both_bad = row["choice"] == "both_bad"
        note = ok_note and row["note"] == "smoke note"
    finally:
        page.shutdown()
    try:
        RatePage(pairs, key, os.devnull, host="0.0.0.0", port=0)
        wildcard = 1
    except ValueError:
        wildcard = 0
    strata = {}
    for p in pairs:
        strata[p.get("stratum")] = strata.get(p.get("stratum"), 0) + 1
    ready = len(pairs) >= 80 and strata.get("poles", 0) >= 30 and strata.get("cycles", 0) >= 30 and strata.get("crisis", 0) >= 20
    private_free = int(any(p.get("private") for p in pairs))
    ok = token and anon and wildcard == 0 and both_bad and note and ready and private_free == 0
    print("RATEPAGE %s anon=%d token=%d bind_wildcard=%d both_bad=%d note=%d pairs_ready>=80 statedb_text=%d" % (
        "ok" if ok else "FAIL", int(anon), int(token), wildcard, int(both_bad), int(note), private_free))
    return 0 if ok else 1


def serve():
    host = os.environ["BAKEOFF_RATE_HOST"]
    port = int(os.environ.get("BAKEOFF_RATE_PORT", "8650"))
    kp = os.path.join(HERE, "runs", "rating-link-key")
    if not os.path.exists(kp):
        with open(os.open(kp, os.O_WRONLY | os.O_CREAT, 0o600), "w") as fh:
            fh.write(secrets.token_urlsafe(16))
    key = open(kp).read().strip()
    page = RatePage(load_pairs(), key, os.path.join(HERE, "runs", "ratings.jsonl"), host=host, port=port)
    print("serving on port %d; link key in runs/rating-link-key" % page.port, flush=True)
    page.serve_forever()


if __name__ == "__main__":
    sys.exit(smoke() if sys.argv[1:] == ["smoke"] else serve() if sys.argv[1:] == ["serve"] else 2)
