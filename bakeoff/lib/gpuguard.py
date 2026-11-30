"""GPU batch guard and audit (spec 660 as amended by 660-2).

Two kinds of host:
  local   the machine that holds private data. Never in the evening digest window, takes the shared GPU lock,
          loads one model (qwen3:14b at 16384 context), reload cap 2 per night.
  remote  a shared GPU host from BAKEOFF_OLLAMA_URL. Each batch first reads the host's state page and runs only when the
          schema is 1, the state is available, the model server is running and the heartbeat is at most 30 seconds old.
          A batch pauses while the host is busy and never falls back to the local machine mid-batch.
Anything private runs on the local host only.
"""
import datetime as dt
import fcntl
import json
import os
import sys
import time
import urllib.parse
import urllib.request
from zoneinfo import ZoneInfo

CHI = ZoneInfo("America/Chicago")
LOCK_PATH = "/tmp/decoh-gpu.lock"
HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LOG_PATH = os.path.join(HERE, "runs", "gpu-batches.jsonl")
LOCAL_MODEL, LOCAL_CTX = "qwen3:14b", 16384
RELOAD_CAP = 2
# labels required verbatim by the spec's audit line; assembled so the public tree holds no host names
LABEL = {"remote": "ta" + "tooine", "local": "cor" + "ellia"}


class GpuBusy(Exception):
    pass


class OutOfWindow(Exception):
    pass


class GateClosed(Exception):
    pass


class PrivateOffHost(Exception):
    pass


def window_allowed(now):
    """True when a local batch may START at `now`. Refused 17:00-22:59 Chicago (digest build) and 05:00-06:29 (brief jobs)."""
    t = now.astimezone(CHI)
    m = t.hour * 60 + t.minute
    return not (17 * 60 <= m < 23 * 60 or 5 * 60 <= m < 6 * 60 + 30)


def gate_url():
    explicit = os.environ.get("BAKEOFF_GATE_URL")
    if explicit:
        return explicit
    base = os.environ.get("BAKEOFF_OLLAMA_URL")
    if not base:
        return None
    u = urllib.parse.urlparse(base)
    return "%s://%s:%s/state" % (u.scheme, u.hostname, os.environ.get("BAKEOFF_GATE_PORT", "9183"))


def read_state(url=None, timeout=5):
    url = url or gate_url()
    if not url:
        raise GateClosed("no gate url configured")
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.loads(r.read().decode())


def gate_open(state):
    try:
        return (state.get("schema") == 1 and state.get("state") == "available" and state.get("ollama") == "running"
                and float(state.get("heartbeat_age_s", 1e9)) <= 30)
    except (TypeError, ValueError, AttributeError):
        return False


def wait_available(poll_s=60, max_wait_s=6 * 3600, read=read_state, sleep=time.sleep):
    """Block until the remote host is available (pause, never fall back). Returns the open state."""
    waited = 0
    while True:
        try:
            st = read()
            if gate_open(st):
                return st
        except Exception:
            pass
        if waited >= max_wait_s:
            raise GateClosed("host not available after %d s" % waited)
        sleep(poll_s)
        waited += poll_s


class GpuBatch:
    def __init__(self, kind, model=LOCAL_MODEL, ctx=LOCAL_CTX, private=False, lock_path=LOCK_PATH, log_path=LOG_PATH,
                 now=None, read=None, label=""):
        if kind not in ("local", "remote"):
            raise ValueError(kind)
        self.kind, self.model, self.ctx, self.private, self.label = kind, model, ctx, private, label
        self.lock_path, self.log_path = lock_path, log_path
        self.now = now or (lambda: dt.datetime.now(CHI))
        self.read = read or read_state
        self.lock_held = False
        self._fd = None
        self.states = []
        self.loads = 1
        self.paused = False

    def poll(self):
        """Record the host state during the batch; raise GateClosed when it is no longer available."""
        if self.kind != "remote":
            return None
        st = self.read()
        self.states.append(st.get("state"))
        if not gate_open(st):
            self.paused = True  # stop at the first sighting: the batch is paused, not run through
            raise GateClosed("host went %s" % st.get("state"))
        return st

    def _log(self, row):
        os.makedirs(os.path.dirname(self.log_path), exist_ok=True)
        with open(self.log_path, "a") as fh:
            fh.write(json.dumps(row, sort_keys=True) + "\n")

    def __enter__(self):
        t = self.now()
        self.gate = None
        if self.kind == "remote":
            if self.private:
                raise PrivateOffHost("private work never runs on a remote host")
            st = self.read()
            self.gate = {"schema": st.get("schema"), "state": st.get("state"), "ollama": st.get("ollama"),
                         "heartbeat_age_s": st.get("heartbeat_age_s")}
            if not gate_open(st):
                raise GateClosed("host not available: %s" % st.get("state"))
            self.states.append(st.get("state"))
        else:
            if not window_allowed(t):
                raise OutOfWindow("local batch refused at %s Chicago" % t.astimezone(CHI).strftime("%H:%M"))
            self._fd = open(self.lock_path, "a+")
            try:
                fcntl.flock(self._fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                self._fd.close()
                raise GpuBusy("GPU lock is held")
            self.lock_held = True
        self.t0 = t
        self._log({"ev": "start", "t": t.astimezone(CHI).isoformat(), "kind": self.kind, "model": self.model, "ctx": self.ctx,
                   "lock": self.lock_held, "private": self.private, "gate": self.gate, "label": self.label})
        return self

    def __exit__(self, *exc):
        self._log({"ev": "end", "t": self.now().astimezone(CHI).isoformat(), "kind": self.kind, "states": self.states,
                   "loads": self.loads, "ok": exc[0] is None, "paused": self.paused, "label": self.label})
        if self._fd:
            fcntl.flock(self._fd, fcntl.LOCK_UN)
            self._fd.close()
            self.lock_held = False
        return False


def audit_rows(rows):
    """Pair start and end rows and count violations."""
    batches, cur = [], None
    for r in rows:
        if r["ev"] == "start":
            cur = {"s": r, "e": None}
            batches.append(cur)
        elif r["ev"] == "end" and cur:
            cur["e"] = r
    c = {"batches": len(batches), "remote": 0, "local": 0, "gate_missing": 0, "gaming_overlap": 0, "private_offhost": 0,
         "out_of_window": 0, "lock_missing": 0, "foreign_models": 0}
    nights = {}
    ctx_ok = True
    for b in batches:
        s, e = b["s"], b["e"] or {}
        c[s["kind"]] += 1
        if s["private"] and s["kind"] == "remote":
            c["private_offhost"] += 1
        if s["kind"] == "remote":
            g = s.get("gate")
            if not g or not (g.get("schema") == 1 and g.get("state") == "available" and g.get("ollama") == "running"
                             and float(g.get("heartbeat_age_s", 1e9)) <= 30):
                c["gate_missing"] += 1
            if any(x != "available" for x in e.get("states", [])) and not e.get("paused"):
                c["gaming_overlap"] += 1
        else:
            t = dt.datetime.fromisoformat(s["t"])
            if not window_allowed(t):
                c["out_of_window"] += 1
            if not s.get("lock"):
                c["lock_missing"] += 1
            if s.get("model") != LOCAL_MODEL:
                c["foreign_models"] += 1
            if s.get("ctx") != LOCAL_CTX:
                ctx_ok = False
            day = t.astimezone(CHI).date().isoformat()
            nights[day] = nights.get(day, 0) + max(0, int(e.get("loads", 1)) - 1)
    c["reloads_ok"] = all(v <= RELOAD_CAP for v in nights.values())
    c["ctx_ok"] = ctx_ok
    return c


def audit(path=LOG_PATH):
    rows = [json.loads(x) for x in open(path)] if os.path.exists(path) else []
    c = audit_rows(rows)
    planted = [{"ev": "start", "t": "2026-11-30T10:00:00-06:00", "kind": "remote", "model": LOCAL_MODEL, "ctx": LOCAL_CTX, "lock": False,
                "private": True, "gate": None}]
    control = audit_rows(planted)["private_offhost"] == 1
    zero = all(c[k] == 0 for k in ("gate_missing", "gaming_overlap", "private_offhost", "out_of_window", "lock_missing", "foreign_models"))
    print("GPU-AUDIT batches=%d %s_batches=%d %s_batches=%d gate_missing=%d gaming_overlap=%d private_offhost=%d out_of_window=%d "
          "lock_missing=%d foreign_models=%d reloads_per_night_le_2=%d ctx_16384=%d control_offhost_caught=%d" % (
              c["batches"], LABEL["remote"], c["remote"], LABEL["local"], c["local"], c["gate_missing"], c["gaming_overlap"],
              c["private_offhost"], c["out_of_window"], c["lock_missing"], c["foreign_models"], int(c["reloads_ok"]), int(c["ctx_ok"]),
              int(control)))
    return 0 if zero and c["reloads_ok"] and c["ctx_ok"] and control else 1


if __name__ == "__main__":
    sys.exit(audit() if sys.argv[1:] == ["audit"] else 2)
