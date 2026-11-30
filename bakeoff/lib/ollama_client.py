"""Minimal Ollama HTTP client (standard library only).

The host comes from the environment (BAKEOFF_OLLAMA_URL) or the constructor, never from the source tree.
A client built with private=True refuses any host that is not this machine: private banks never leave it.
"""
import ipaddress
import json
import os
import socket
import urllib.error
import urllib.parse
import urllib.request

DEFAULT_URL = "http://localhost:11434"


class PrivateHostError(Exception):
    pass


def is_local_host(host):
    """True only when every address `host` resolves to is a loopback address or one bound on this machine."""
    try:
        infos = socket.getaddrinfo(host, None)
    except OSError:
        return False
    addrs = {i[4][0] for i in infos}
    if not addrs:
        return False
    for a in addrs:
        ip = ipaddress.ip_address(a.split("%")[0])
        if ip.is_loopback:
            continue
        s = socket.socket(socket.AF_INET6 if ip.version == 6 else socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.bind((a, 0))
        except OSError:
            return False
        finally:
            s.close()
    return True


class OllamaClient:
    def __init__(self, base_url=None, private=False, timeout=600):
        self.base = (base_url or os.environ.get("BAKEOFF_OLLAMA_URL") or DEFAULT_URL).rstrip("/")
        self.private = private
        self.timeout = timeout
        host = urllib.parse.urlparse(self.base).hostname or ""
        if private and not is_local_host(host):
            raise PrivateHostError("private banks run on this machine only; refusing host %r" % host)

    def _post(self, path, body, timeout=None, stream=False):
        req = urllib.request.Request(self.base + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
        r = urllib.request.urlopen(req, timeout=timeout or self.timeout)
        if stream:
            return r
        with r:
            return json.loads(r.read().decode())

    def _get(self, path, timeout=30):
        with urllib.request.urlopen(self.base + path, timeout=timeout) as r:
            return json.loads(r.read().decode())

    def tags(self):
        return [m["name"] for m in self._get("/api/tags")["models"]]

    def ps(self):
        return self._get("/api/ps").get("models", [])

    def unload(self, name):
        """Ask the server to unload a model now (keep_alive 0). Used on candidates this harness loaded."""
        return self._post("/api/generate", {"model": name, "keep_alive": 0}, timeout=60)

    def unload_candidates(self, keep=None):
        """Unload every loaded candidate model (tags that came from a model-hub pull) except `keep`.
        Switching models with another still loaded can wedge the server's loader, so candidates are unloaded between runs."""
        for m in self.ps():
            if m["name"].startswith("hf.co/") and m["name"] != keep:
                self.unload(m["name"])

    def show(self, name):
        return self._post("/api/show", {"model": name}, timeout=60)

    def chat(self, model, messages, temperature=0.2, seed=11, num_ctx=4096, num_predict=400, tools=None, think=None, fmt=None,
             keep_alive="10m"):
        body = {"model": model, "messages": messages, "stream": False, "keep_alive": keep_alive,
                "options": {"temperature": temperature, "seed": seed, "num_ctx": num_ctx, "num_predict": num_predict}}
        if tools:
            body["tools"] = tools
        if think is not None:
            body["think"] = think
        if fmt:
            body["format"] = fmt
        try:
            return self._post("/api/chat", body)
        except urllib.error.HTTPError as e:
            raise RuntimeError("ollama http %d: %s" % (e.code, e.read().decode()[:300]))

    def pull(self, name, on_progress=None):
        """Pull a model through the HTTP API (streaming status lines). Returns the last status."""
        r = self._post("/api/pull", {"model": name, "stream": True}, timeout=3600, stream=True)
        last = {}
        with r:
            for line in r:
                if not line.strip():
                    continue
                last = json.loads(line.decode())
                if "error" in last:
                    raise RuntimeError("pull failed: %s" % last["error"])
                if on_progress:
                    on_progress(last)
        return last

    def blob_digest(self, name):
        """sha256 of the model's weights file as stored by the server (the FROM line of its modelfile)."""
        mf = self.show(name).get("modelfile", "")
        for line in mf.splitlines():
            if line.startswith("FROM ") and "sha256-" in line:
                return line.rsplit("sha256-", 1)[1].strip()
        return None
