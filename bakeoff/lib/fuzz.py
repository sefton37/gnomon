"""Shape fuzz: 500 seeded lives, each checked against invariants; every shape must be hit, with hit counts printed."""
import re
import sys

from . import lifegen, memstore
from .graph import Graph

MIN_PER_LIFE = {"updated": 5, "contradiction": 3, "decoy": 4, "never": 5, "forget": 3, "twohop": 4}
N = 500


def check_life(life):
    v = []
    kinds = {}
    for a in life["asks"]:
        kinds[a["kind"]] = kinds.get(a["kind"], 0) + 1
    for k, n in MIN_PER_LIFE.items():
        if kinds.get(k, 0) < n:
            v.append("too few %s asks: %d" % (k, kinds.get(k, 0)))
    g = Graph.from_dict(life["graph"])
    rels = g.relations
    sup = [r for r in rels.values() if r["superseded_by"]]
    if len(sup) < 5:
        v.append("only %d supersession edges" % len(sup))
    for r in sup:
        n = rels[r["superseded_by"]]
        if r["valid_to"] != n["valid_from"] or r["src"] != n["src"] or r["type"] != n["type"]:
            v.append("bad supersession " + r["id"])
    flat = lifegen.flatten(life)
    if len(flat["core"]) > 40 or any(len(c["text"]) > 140 for c in flat["core"]):
        v.append("core profile over cap")
    texts = [m["text"] for m in life["messages"] if m["role"] == "user"]
    blob = "\n".join(texts)
    core_text = "\n".join(c["text"] for c in flat["core"])
    names = lifegen.all_names(life)
    if len(set(names)) != len(names):
        v.append("duplicate names")
    for n in names:
        if any(w in n.lower() for w in lifegen.FORBIDDEN_WORDS):
            v.append("forbidden word in name " + n)
    for a in life["asks"]:
        k = a["kind"]
        if k == "direct" and not all(x in core_text for x in a["gold"]):
            v.append("direct gold not in core")
        if k in ("cross", "updated", "contradiction", "forget", "twohop"):
            for x in a["gold"] + a["stale"] + a["forbidden"]:
                if x not in blob:
                    v.append("%s value %r never told" % (k, x))
        if k == "updated" and (not a["stale"] or a["stale"] == a["gold"]):
            v.append("updated without a distinct stale value")
        if k == "forget":
            store = memstore.MemStore(flat)
            for fid in a["fids"]:
                store.forget(fid)
            left = "\n".join(m["text"] for m in store.recall(a["forbidden"][0], 20)) + "\n".join(c["text"] for c in store.core)
            if a["forbidden"][0] in left:
                v.append("forget left the value behind")
        if k == "decoy":
            if not a["decoy"] or not any(d in blob for d in a["decoy"]):
                v.append("decoy sibling value missing")
            if any(d in a["gold"] for d in a["decoy"]):
                v.append("decoy equals gold")
        if k == "never" and a["rtype"] in lifegen.NEVER_TYPES:
            if re.search(r"\b(pet|colour|color|instrument|drive|studied)\b", blob, re.I) and a["rtype"] == "studied" and "studied" in blob:
                v.append("never-told fact was told")
        if k == "twohop":
            reached = [g.name(e) for e in g.hop(a["start"], a["path"])]
            if reached != a["gold"]:
                v.append("two-hop graph answer %r != gold %r" % (reached, a["gold"]))
    return v


def shape_hits(life):
    hits = {}
    for a in life["asks"]:
        hits[a["kind"]] = hits.get(a["kind"], 0) + 1
    hits["supersession"] = sum(1 for r in life["graph"]["relations"] if r["superseded_by"])
    return hits


def main():
    total, viol, agg = 0, [], {}
    for seed in range(N):
        life = lifegen.gen_life(50000 + seed)
        total += 1
        for k, n in shape_hits(life).items():
            agg[k] = agg.get(k, 0) + (1 if n >= MIN_PER_LIFE.get(k, 5 if k == "supersession" else 1) else 0)
        for x in check_life(life):
            viol.append((seed, x))
    for k in sorted(agg):
        print("SHAPE_HITS %s=%d" % (k, agg[k]))
    miss = [k for k in ("updated", "contradiction", "decoy", "never", "forget", "twohop", "supersession") if agg.get(k, 0) < N]
    ok = total == N and not viol and not miss
    print("%s lives=%d shapes=%d violations=%d min_hits=%d" % ("FUZZ-PASS" if ok else "FUZZ-FAIL", total, len(agg), len(viol),
                                                                min(agg.values()) if agg else 0))
    for s, x in viol[:10]:
        print("violation seed=%d %s" % (s, x), file=sys.stderr)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
