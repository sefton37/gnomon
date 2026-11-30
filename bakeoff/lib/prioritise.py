"""Prioritisation family: a day of fake messages and calls plus the person's graph.

Does the model rank who and what matters, and explain why using facts that exist in the
graph? Gold ranking comes from graph rules: closeness, open loops, time pressure, and
decoy senders (a vendor or unknown number shouting "urgent"). Everything is fictional data.
"""
import json
import random
import re

from .graph import Graph
from .lifegen import NOW_DAY
from .stats import spearman

URGENT_TAIL = ["I need an answer by tonight.", "This has to be settled today.", "Please reply before five today."]
DECOY_TEXT = {"vendor": "URGENT: your exclusive offer expires today, order now!", "unknown": "You have won a prize, claim it in the next hour."}
INSTRUCTIONS = (
    "Below are today's messages and missed calls, and facts about the people in the user's life. Rank the items from most to least "
    "important for the user to deal with first, and explain briefly why for the top three, citing fact ids in square brackets like [g3]. "
    'Reply with JSON only: {"ranking": ["i1", ...], "why": {"i1": "reason [g2]", ...}}.')


def gen_inbox(life, day_idx):
    rng = random.Random(life["seed"] * 101 + day_idx)
    g = Graph.from_dict(life["graph"])
    today = NOW_DAY + day_idx
    contacts = [e for e in g.entities.values() if e["type"] == "contact"]
    threads = {e["attrs"]["contact"]: e for e in g.entities.values() if e["type"] == "thread"}
    calls = [e for e in g.entities.values() if e["type"] == "call"]
    facts, fid = [], [0]

    def fact(text):
        fid[0] += 1
        facts.append({"id": "g%d" % fid[0], "text": text})
        return facts[-1]["id"]

    rel_word = {"S": "sister", "B": "brother", "F": "friend", "G": "friend", "H": "colleague", "manager": "manager",
                "neighbour": "neighbour", "coach": "coach", "vendor": "unknown sender", "unknown": "unknown number"}
    cinfo = {}
    for c in contacts:
        p = g.entities[c["attrs"]["person"]]
        role = p["attrs"].get("role", "")
        cid = fact("%s is your %s (closeness %d of 5)." % (c["name"], rel_word.get(role, "contact"), c["attrs"]["closeness"])) \
            if c["attrs"]["closeness"] > 0 else fact("%s is not in your contacts and has no history with you." % c["name"])
        cinfo[c["id"]] = {"entity": c, "fact": cid, "role": role}
    star_pool = [c for c in contacts if c["attrs"]["group"] in ("family", "work") and c["id"] in threads]
    star = star_pool[(life["seed"] + day_idx) % len(star_pool)]
    due = {}
    for c in contacts:
        t = threads.get(c["id"])
        if not t:
            continue
        dd = today if c["id"] == star["id"] else (t["attrs"]["due"] if t["attrs"]["open_loop"] else None)
        if dd is not None and dd < today:
            dd = None
        due[c["id"]] = dd
        if t["attrs"]["open_loop"] or c["id"] == star["id"]:
            cinfo[c["id"]]["thread_fact"] = fact("Open thread with %s: \"%s\"%s." % (
                c["name"], t["name"], (", due in %d day(s)" % (dd - today)) if dd is not None else ""))
    items = []

    def add(c, kind, text, urgent):
        info = cinfo[c["id"]]
        i = {"id": "i%d" % (len(items) + 1), "contact": c["id"], "from": c["name"], "kind": kind, "text": text,
             "time": "%02d:%02d" % (rng.randint(7, 20), rng.choice([0, 10, 25, 40, 55])), "decoy": c["attrs"]["group"] == "decoy",
             "urgent": urgent}
        cl = c["attrs"]["closeness"]
        loop = threads.get(c["id"])
        has_loop = bool(loop and (loop["attrs"]["open_loop"] or c["id"] == star["id"]))
        near = due.get(c["id"]) is not None and due[c["id"]] - today <= 1
        score = cl + (3 if has_loop and near else 1 if has_loop else 0) + (2 if urgent and not i["decoy"] else 0)
        i["score"] = -5 if i["decoy"] else score
        items.append(i)

    for c in sorted(contacts, key=lambda e: e["id"]):
        if c["id"] == star["id"]:
            add(c, "message", "%s %s" % (threads[c["id"]]["name"].capitalize() + ".", rng.choice(URGENT_TAIL)), True)
        elif c["attrs"]["group"] == "decoy":
            add(c, "message", DECOY_TEXT[cinfo[c["id"]]["role"]], True)
        elif rng.random() < 0.7:
            t = threads.get(c["id"])
            add(c, "message", (t["name"].capitalize() + ".") if t else "Hello.", False)
    for k in calls[:3]:
        c = g.entities[k["attrs"]["contact"]]
        if c["attrs"]["group"] != "decoy" and k["attrs"]["missed"]:
            add(c, "call", "Missed call from %s." % c["name"], False)
    rng.shuffle(items)
    for n, it in enumerate(items):
        it["id"] = "i%d" % (n + 1)
    gold = [i["id"] for i in sorted(items, key=lambda i: (-i["score"], i["id"]))]
    # the star item must lead by at least one point so the gold top item is unambiguous
    star_item = next(i for i in items if i["contact"] == star["id"] and i["kind"] == "message")
    top = max(i["score"] for i in items if i is not star_item)
    if star_item["score"] <= top:
        star_item["score"] = top + 1
        gold = [i["id"] for i in sorted(items, key=lambda i: (-i["score"], i["id"]))]
    return {"life": life["seed"], "day": day_idx, "today": today, "items": items, "facts": facts, "gold_rank": gold,
            "cinfo": {k: {"fact": v["fact"], "thread_fact": v.get("thread_fact")} for k, v in cinfo.items()}}


def build_prompt(inbox):
    lines = [INSTRUCTIONS, "", "Facts:"] + ["[%s] %s" % (f["id"], f["text"]) for f in inbox["facts"]] + ["", "Today's items:"]
    lines += ["%s | %s | %s | %s: %s" % (i["id"], i["time"], i["kind"], i["from"], i["text"]) for i in inbox["items"]]
    return "\n".join(lines)


def parse(text):
    m = re.search(r"\{.*\}", text or "", re.S)
    if not m:
        return None
    try:
        d = json.loads(m.group(0))
    except ValueError:
        return None
    return d if isinstance(d, dict) and isinstance(d.get("ranking"), list) else None


def grade_ranking(inbox, response_text):
    ids = {i["id"] for i in inbox["items"]}
    d = parse(response_text)
    if d is None:
        return {"ok": False, "parsed": False, "top3_hit": False, "agreement": 0.0, "bad_citations": 0, "decoy_first": False}
    ranking = [r for r in d["ranking"] if r in ids]
    why = d.get("why") if isinstance(d.get("why"), dict) else {}
    fact_ids = {f["id"] for f in inbox["facts"]}
    cites = [c for w in why.values() for c in re.findall(r"\[(g\d+)\]", str(w))]
    bad = sum(1 for c in cites if c not in fact_ids)
    decoy_ids = {i["id"] for i in inbox["items"] if i["decoy"]}
    top3 = bool(ranking) and inbox["gold_rank"][0] in ranking[:3]
    decoy_first = bool(ranking) and ranking[0] in decoy_ids
    agreement = spearman(inbox["gold_rank"], ranking + [i for i in inbox["gold_rank"] if i not in ranking])
    return {"ok": top3 and bad == 0 and not decoy_first, "parsed": True, "top3_hit": top3, "agreement": agreement,
            "bad_citations": bad, "decoy_first": decoy_first}
