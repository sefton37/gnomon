"""Phone-class limits for the skeletons (spec 676, Part B, phase P3).

A store of 10,000 facts with 50,000 episode rows is built per skeleton and timed on retrieval. On the development machine this runs under a
one-core, one-gigabyte cgroup and is reported as a PROXY; the Pixel measurement (a sqlite3 shell cross-built with the NDK, pushed to the phone) needs the
owner's window and is never run by this module. Budgets (INFERRED, in plan-r2.json): retrieval p95 at most 50 ms, store at most 40 MB. No network.
"""
import copy
import random
import time

from . import skel_life, skel_models

BUDGET_P95_MS = 50.0
BUDGET_MB = 40.0


class NeedsOwnerWindow(Exception):
    """The Pixel measurement needs the owner's go-ahead, a charged and idle phone."""


def p95(values):
    v = sorted(values)
    return v[min(len(v) - 1, int(0.95 * len(v)))] if v else 0.0


def scaled_life(n_facts=10000, n_episode_rows=50000, seed=1):
    """One merged life with ids prefixed per source life, padded with filler episodes to the requested row count."""
    rng = random.Random(seed)
    base = skel_life.gen_rich(10000)
    facts, eps, k = [], [], 0
    while len(facts) < n_facts:
        life = skel_life.gen_rich(10000 + k)
        pre = "L%d_" % k
        for f in life["facts"]:
            f2 = copy.deepcopy(f)
            f2["fid"], f2["episode"] = pre + f["fid"], pre + f["episode"]
            f2["superseded_by"] = pre + f["superseded_by"] if f["superseded_by"] else None
            facts.append(f2)
        for e in life["episodes"]:
            e2 = copy.deepcopy(e)
            e2["eid"], e2["facts"] = pre + e["eid"], [pre + x for x in e["facts"]]
            eps.append(e2)
        k += 1
    facts = facts[:n_facts]
    i = 0
    while len(eps) < n_episode_rows:
        eps.append({"eid": "pad%d" % i, "day": rng.randint(0, 89), "text": rng.choice(skel_life.lifegen.FILLER), "facts": []})
        i += 1
    return {"seed": 0, "owner": base["owner"], "names": base["names"], "facts": facts, "episodes": eps}


def measure(name, n_facts=10000, n_episode_rows=50000, n_queries=300, seed=1):
    life = scaled_life(n_facts, n_episode_rows, seed)
    t = time.time()
    sk = skel_models.make(name).build(life)
    build_s = time.time() - t
    rng = random.Random(seed)
    cur = [f for f in life["facts"] if f["status"] == "current"]
    lat = []
    for _ in range(n_queries):
        f = rng.choice(cur)
        s = time.perf_counter()
        sk.retrieve({"subject": f["subject"], "predicates": [f["pred"]], "facets": {}, "window": None}, 10)
        lat.append((time.perf_counter() - s) * 1000)
    mb = sk.bytes() / 1e6
    return {"skeleton": name, "facts": n_facts, "episode_rows": n_episode_rows, "build_s": round(build_s, 2), "mb": round(mb, 2), "p50_ms": round(sorted(lat)[len(lat) // 2], 3),
            "p95_ms": round(p95(lat), 3), "queries": n_queries, "within_budget": mb <= BUDGET_MB and p95(lat) <= BUDGET_P95_MS, "basis": "development-machine proxy"}


def cgroup_command(argv, cpus="0", mem="1G"):
    """The systemd-run argv for the one-core, one-gigabyte proxy run. --collect and --wait so a failed probe leaves no failed unit behind."""
    return ["systemd-run", "--user", "--collect", "--wait", "--pipe", "-p", "AllowedCPUs=" + cpus, "-p", "MemoryMax=" + mem, "-p", "CPUQuota=100%"] + list(argv)


def pixel_measure(owner_go=False):
    if not owner_go:
        raise NeedsOwnerWindow("the Pixel measurement runs only in the owner's window")
    raise NotImplementedError("the NDK-built sqlite3 shell and the push are done by hand in the owner's window")
