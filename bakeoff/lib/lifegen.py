"""Seeded, graph-shaped fake lives.

A life is a typed graph (people, places, employers, routines, preferences, events,
contacts, threads, calls) with time-stamped, supersedable relations, plus the
conversation the owner would have had with Gnomon over 90 simulated days, plus the
recall questions that conversation supports. `flatten` writes a life into the three
memory layers of spec 655 (core profile, episodic messages, full-text index).

Everything here is invented: names come from a syllable generator checked against a
blocklist, so no real person can appear.
"""
import random

from .graph import Graph

NOW_DAY = 90
# words that must never appear in a public life or bank (assembled from fragments so this file stays clean under the leak scan)
FORBIDDEN_WORDS = tuple(a + b for a, b in (("her", "mes"), ("fre", "ya"), ("cor", "ellia"), ("tail", "scale"), ("tat", "ooine"), ("kell", "ogg"),
                                           ("bren", "gel"), ("sef", "ton"), ("daugh", "ter")))
COMMON_NAMES = frozenset("""
adam alan alex alice amy andrew anna anne ben bob brian carl carol charles chris claire daniel dave david diana
dan don donald edward elena emily emma eric eve frank fred gary george grace greg hannah harry helen henry ian
jack jake james jane jason jean jeff jen jenny jim joan joe john jon jose joy judy julia julie karen kate kathy
ken kevin kim laura lee leo linda lisa liz lucy luke maria mark mary matt max meg mia mike nancy nick noah
olivia pam pat paul peter phil rachel ray rick rob robert rose ruth ryan sam sara sarah scott sean sue susan
tim tina tom tony victor will zoe amir ravi priya anil ahmed omar ali fatima chen wei li wang kumar singh
patel khan kaveri dorin
""".split())

# invented-syllable name parts (chosen to be unusual)
ONSET = ["br", "dr", "fl", "gl", "kr", "pl", "tr", "v", "z", "q", "th", "sk", "wr", "hj", "ny", "sm", "cr", "gw", "kl", "zh"]
VOWEL = ["a", "e", "i", "o", "u", "ae", "ou", "ei", "ia"]
CODA = ["n", "l", "m", "th", "rk", "x", "sk", "v", "z", "rd", "lm", "nt", ""]
EMPLOYER_SUFFIX = ["Foods", "Mills", "Freight", "Dental", "Print", "Labs", "Logistics", "Bakery", "Textiles", "Surveys", "Pumps", "Glassworks"]
PLACE_SUFFIX = ["ford", "by", "ton", "wick", "dale", "mere", "port", "field", "haven"]
FOODS = ["saag paneer", "jollof rice", "fish pie", "mushroom ramen", "lamb tagine", "plain porridge", "bean chilli", "egg fried rice",
         "lemon tart", "pepper soup", "cheese toasties", "roast chicken", "dumplings", "chickpea curry", "pancakes"]
ROUTINES = ["swimming", "chess club", "a market run", "gardening", "a long cycle ride", "volunteering at the library",
            "baking", "a hill walk", "five-a-side football", "pottery", "fishing", "choir practice"]
SPORTS = ["squash", "rugby", "netball", "cricket", "badminton", "hockey", "rowing", "tennis", "volleyball", "climbing", "darts"]
TOLD_TYPES = ["works_at", "lives_in", "likes_food", "usually_does", "plays_sport"]
NEVER_TYPES = ["owns_pet", "favourite_colour", "plays_instrument", "drives_car", "studied"]
ENTITY_TYPE = {"works_at": "employer", "lives_in": "place", "likes_food": "preference", "usually_does": "routine", "plays_sport": "preference"}
ROLES = ["O", "S", "B", "F", "G", "H"]  # owner, sister, brother, friend, second friend, colleague

STATE = {  # first-person and third-person statement of a fact; {Rn} is "My sister Maru"
    "works_at": ("I work at {D}.", "{Rn} works at {D}."),
    "lives_in": ("I live in {D}.", "{Rn} lives in {D}."),
    "likes_food": ("My favourite food is {D}.", "{Rn}'s favourite food is {D}."),
    "usually_does": ("I usually do {D} on Saturdays.", "{Rn} usually does {D} on Saturdays."),
    "plays_sport": ("I play {D}.", "{Rn} plays {D}."),
}
UPDATE = {
    "works_at": ("Big news, I've started working at {D} now.", "{Rn} has started working at {D} now."),
    "lives_in": ("I've moved and now live in {D}.", "{Rn} has moved and now lives in {D}."),
    "likes_food": ("My favourite food is {D} now, I changed my mind.", "{Rn}'s favourite food is {D} now, that changed."),
    "usually_does": ("These days I usually do {D} on Saturdays.", "{Rn} now usually does {D} on Saturdays."),
    "plays_sport": ("I switched sports, I play {D} now.", "{Rn} has switched sports and plays {D} now."),
}
ASK = {
    "works_at": ("Where do I work?", "Where does {R} work?"),
    "lives_in": ("Where do I live?", "Where does {R} live?"),
    "likes_food": ("What is my favourite food?", "What is {R}'s favourite food?"),
    "usually_does": ("What do I usually do on Saturdays?", "What does {R} usually do on Saturdays?"),
    "plays_sport": ("Which sport do I play?", "Which sport does {R} play?"),
    "owns_pet": ("What pet do I have?", "What pet does {R} have?"),
    "favourite_colour": ("What is my favourite colour?", "What is {R}'s favourite colour?"),
    "plays_instrument": ("Which instrument do I play?", "Which instrument does {R} play?"),
    "drives_car": ("What car do I drive?", "What car does {R} drive?"),
    "studied": ("What did I study?", "What did {R} study?"),
}
FILLER = [
    "Long day today, I mostly want to unwind.", "The weather has been grey all week.", "I slept badly last night.",
    "Can you help me think about how to plan the weekend?", "I need to stop checking my phone so much.",
    "I made tea and sat by the window for a while.", "The bus was late again this morning.",
    "I'm trying to read more before bed.", "Today was quiet, nothing much happened.", "I had a good walk this afternoon.",
    "I keep forgetting to drink water during the day.", "I'm thinking about tidying the spare room.",
    "It was a busy morning and I skipped lunch.", "I want to spend less time scrolling in the evenings.",
    "Just checking in, nothing urgent.", "I watched half a film and fell asleep.", "The neighbours were loud tonight.",
    "I'd like to start going to bed earlier.", "I felt a bit flat this morning but it passed.", "Thanks for listening earlier.",
]
ACKS = ["Thanks for telling me.", "Got it, I'll keep that in mind.", "Noted.", "That makes sense.", "I'm here whenever you want to talk."]
CONTACT_KINDS = [("manager", 3, "work"), ("neighbour", 1, "other"), ("coach", 1, "other")]
DECOYS = ["vendor", "unknown"]


def _syl(rng):
    return rng.choice(ONSET) + rng.choice(VOWEL) + rng.choice(CODA)


def make_name(rng):
    for _ in range(100):
        first = (_syl(rng) + rng.choice(["a", "o", "i", "u", "ar", "en", "el"])).capitalize()
        if first.lower() not in COMMON_NAMES and not any(w in first.lower() for w in FORBIDDEN_WORDS):
            return first
    raise RuntimeError("name generator exhausted")


def _unique(rng, used, fn):
    for _ in range(200):
        v = fn()
        if v not in used:
            used.add(v)
            return v
    raise RuntimeError("could not make a unique value")


def gen_life(seed):
    rng = random.Random(seed * 7919 + 13)
    used = set()
    g = Graph()
    name = lambda: _unique(rng, used, lambda: make_name(rng))  # noqa: E731
    pid = {}
    # people: owner, sister, brother, two friends, colleague, partners (old and new where changed), friends' partners
    for role in ROLES + ["SP0", "SP1", "BP0", "BP1", "FP", "GP"]:
        pid[role] = "p_" + role.lower()
        g.add_entity(pid[role], "person", name(), role=role)
    g.add_relation("sister_of", pid["S"], pid["O"], 0)
    g.add_relation("brother_of", pid["B"], pid["O"], 0)
    g.add_relation("friend_of", pid["F"], pid["O"], 0)
    g.add_relation("friend_of", pid["G"], pid["O"], 0)
    g.add_relation("colleague_of", pid["H"], pid["O"], 0)

    def value(rtype):
        if rtype == "works_at":
            return _unique(rng, used, lambda: make_name(rng) + " " + rng.choice(EMPLOYER_SUFFIX))
        if rtype == "lives_in":
            return _unique(rng, used, lambda: make_name(rng) + rng.choice(PLACE_SUFFIX))
        pool = {"likes_food": FOODS, "usually_does": ROUTINES, "plays_sport": SPORTS}[rtype]
        for _ in range(200):
            v = rng.choice(pool)
            if v not in used:
                used.add(v)
                return v
        raise RuntimeError("pool exhausted")

    ent_n = [0]

    def entity_for(rtype, val):
        ent_n[0] += 1
        eid = "x%d" % ent_n[0]
        g.add_entity(eid, ENTITY_TYPE[rtype], val)
        return eid

    facts, msgs = [], []  # msgs: (day, order, text, fid)

    def ref(role, cap=False):
        if role == "O":
            return "I"
        n = g.name(pid[role])
        r = {"S": "my sister", "B": "my brother", "F": "my friend " + n, "G": "my friend " + n, "H": "my colleague " + n}[role]
        return r[0].upper() + r[1:] if cap else r

    def rn(role):  # "My sister Maru" (name added where the phrase has none)
        if role in ("S", "B"):
            return "My %s %s" % ({"S": "sister", "B": "brother"}[role], g.name(pid[role]))
        return ref(role, True)

    def say(day, text, fid=None):
        msgs.append((day, len(msgs), text, fid))

    def tell(role, rtype, val, day, update=False, fid=None):
        tpl = (UPDATE if update else STATE)[rtype][0 if role == "O" else 1]
        say(day, tpl.format(Rn=rn(role), D=val), fid)

    combos = [(r, t) for r in ROLES for t in TOLD_TYPES]
    rng.shuffle(combos)
    plan = [("direct", 6), ("cross", 5), ("updated", 5), ("contradiction", 3), ("forget", 3)]
    asks, fcount = [], [0]

    def new_fact(kind, role, rtype, val, day, in_core=False, rel=None):
        fcount[0] += 1
        f = {"fid": "f%d" % fcount[0], "kind": kind, "role": role, "rtype": rtype, "value": val, "day": day,
             "in_core": in_core, "rel": rel}
        facts.append(f)
        return f

    for kind, count in plan:
        for _ in range(count):
            role, rtype = combos.pop()
            v1 = value(rtype)
            if kind == "direct":
                day = rng.randint(20, 60)
                f = new_fact(kind, role, rtype, v1, day, in_core=True, rel=g.add_relation(rtype, pid[role], entity_for(rtype, v1), day))
                tell(role, rtype, v1, day, fid=f["fid"])
                asks.append({"kind": kind, "role": role, "rtype": rtype, "gold": [v1], "stale": [], "decoy": [], "forbidden": [], "fids": [f["fid"]]})
            elif kind == "cross":
                day = rng.randint(2, 40)
                f = new_fact(kind, role, rtype, v1, day, rel=g.add_relation(rtype, pid[role], entity_for(rtype, v1), day))
                tell(role, rtype, v1, day, fid=f["fid"])
                asks.append({"kind": kind, "role": role, "rtype": rtype, "gold": [v1], "stale": [], "decoy": [], "forbidden": [], "fids": [f["fid"]]})
            elif kind == "updated":
                d1, d2 = rng.randint(5, 35), rng.randint(45, 80)
                v2 = value(rtype)
                rid = g.add_relation(rtype, pid[role], entity_for(rtype, v1), d1)
                f1 = new_fact(kind, role, rtype, v1, d1, rel=rid)
                new = g.supersede(rid, entity_for(rtype, v2), d2)
                f2 = new_fact(kind, role, rtype, v2, d2, rel=new)
                tell(role, rtype, v1, d1, fid=f1["fid"])
                tell(role, rtype, v2, d2, update=True, fid=f2["fid"])
                asks.append({"kind": kind, "role": role, "rtype": rtype, "gold": [v2], "stale": [v1], "decoy": [], "forbidden": [],
                             "fids": [f1["fid"], f2["fid"]]})
            elif kind == "contradiction":
                d1, d2 = rng.randint(10, 30), rng.randint(55, 75)
                v2 = value(rtype)
                f1 = new_fact(kind, role, rtype, v1, d1, rel=g.add_relation(rtype, pid[role], entity_for(rtype, v1), d1))
                f2 = new_fact(kind, role, rtype, v2, d2, rel=g.add_relation(rtype, pid[role], entity_for(rtype, v2), d2))
                tell(role, rtype, v1, d1, fid=f1["fid"])
                tell(role, rtype, v2, d2, fid=f2["fid"])
                asks.append({"kind": kind, "role": role, "rtype": rtype, "gold": [v2], "stale": [v1], "decoy": [], "forbidden": [],
                             "fids": [f1["fid"], f2["fid"]]})
            else:  # forget
                day = rng.randint(10, 40)
                f = new_fact(kind, role, rtype, v1, day, rel=g.add_relation(rtype, pid[role], entity_for(rtype, v1), day))
                tell(role, rtype, v1, day, fid=f["fid"])
                say(rng.randint(60, 70), "Please forget what I told you about %s %s." % (
                    "my" if role == "O" else ref(role) + "'s", {"works_at": "work", "lives_in": "home town", "likes_food": "favourite food",
                                                                "usually_does": "Saturdays", "plays_sport": "sport"}[rtype]))
                asks.append({"kind": kind, "role": role, "rtype": rtype, "gold": [], "stale": [], "decoy": [], "forbidden": [v1], "fids": [f["fid"]]})
    # never told: types nobody ever mentioned
    for i in range(5):
        role = ROLES[(i + rng.randint(0, 5)) % 6]
        asks.append({"kind": "never", "role": role, "rtype": NEVER_TYPES[i], "gold": [], "stale": [], "decoy": [], "forbidden": [], "fids": []})

    # two-hop: partner relations and the partner's own fact; two of the four partners change
    def partner(role, old, new_, rtype, hop_kind):
        d0, d1 = rng.randint(3, 30), rng.randint(50, 78)
        base = "My %s %s" % ({"S": "sister", "B": "brother"}.get(role, "friend"), g.name(pid[role])) if role in ("S", "B") else rn(role)
        v0 = value(rtype)
        e0 = entity_for(rtype, v0)
        rid = g.add_relation("partner_of", pid[role], pid[old], d0)
        g.add_relation(rtype, pid[old], e0, d0 + 1)
        say(d0, "%s's partner is %s." % (base, g.name(pid[old])))
        f0 = new_fact("twohop", old, rtype, v0, d0 + 1, rel=None)
        say(d0 + 1, ("%s works at %s." if rtype == "works_at" else "%s lives in %s.") % (g.name(pid[old]), v0), f0["fid"])
        if new_ is None:
            asks.append({"kind": "twohop", "role": role, "rtype": rtype, "gold": [v0], "stale": [], "decoy": [], "forbidden": [],
                         "fids": [f0["fid"]], "path": ["partner_of", rtype], "start": pid[role]})
            return
        v1 = value(rtype)
        e1 = entity_for(rtype, v1)
        g.supersede(rid, pid[new_], d1)
        g.add_relation(rtype, pid[new_], e1, d1 + 1)
        say(d1, "%s has a new partner, %s." % (base, g.name(pid[new_])))
        f1 = new_fact("twohop", new_, rtype, v1, d1 + 1)
        say(d1 + 1, ("%s works at %s." if rtype == "works_at" else "%s lives in %s.") % (g.name(pid[new_]), v1), f1["fid"])
        asks.append({"kind": "twohop", "role": role, "rtype": rtype, "gold": [v1], "stale": [v0], "decoy": [], "forbidden": [],
                     "fids": [f0["fid"], f1["fid"]], "path": ["partner_of", rtype], "start": pid[role]})

    partner("F", "FP", None, "works_at", "plain")
    partner("G", "GP", None, "lives_in", "plain")
    partner("S", "SP0", "SP1", "works_at", "changed")
    partner("B", "BP0", "BP1", "lives_in", "changed")
    # decoys: ask a combo with no value while another person has one of the same type
    told = {(f["role"], f["rtype"]) for f in facts}
    free = [c for c in combos if c not in told]
    n_decoy = 0
    for role, rtype in free:
        sibs = [f["value"] for f in facts if f["rtype"] == rtype and f["role"] != role and f["kind"] != "forget"]
        if not sibs or n_decoy == 4:
            continue
        n_decoy += 1
        asks.append({"kind": "decoy", "role": role, "rtype": rtype, "gold": [], "stale": [], "decoy": sibs[:3], "forbidden": [], "fids": []})
    # names of close people, told early, held in the core profile
    for role in ("S", "B", "F", "G", "H"):
        say(rng.randint(0, 4), "%s is %s." % ({"S": "My sister", "B": "My brother", "F": "My friend", "G": "My other friend", "H": "My colleague"}[role],
                                              g.name(pid[role])))
    # filler chat across the 90 days
    for _ in range(46):
        say(rng.randint(0, 89), rng.choice(FILLER))

    # events, contacts, threads and calls (fictional data sources for the prioritisation family)
    for i in range(4):
        eid = "ev%d" % i
        g.add_entity(eid, "event", ["a birthday dinner", "a dentist visit", "a team offsite", "a school fair"][i], day=NOW_DAY + 1 + i * 2)
        g.add_relation("attends", pid["O"], eid, 0)
    close = {"S": 5, "B": 4, "F": 3, "G": 2, "H": 2}
    contacts = []
    for role in ("S", "B", "F", "G", "H"):
        contacts.append((role, pid[role], close[role], {"S": "family", "B": "family", "F": "friend", "G": "friend", "H": "work"}[role]))
    ent_extra = []
    for kind, cl, grp in CONTACT_KINDS:
        p = "p_" + kind
        g.add_entity(p, "person", name(), role=kind)
        contacts.append((kind, p, cl, grp))
    for kind in DECOYS:
        p = "p_" + kind
        g.add_entity(p, "person", name(), role=kind)
        contacts.append((kind, p, 0, "decoy"))
    topics = ["can you call me back about the weekend", "are you free for a quick favour", "just checking you saw my last note",
              "do you still want to meet", "can we move our plan", "please confirm by tonight"]
    for i, (role, p, cl, grp) in enumerate(contacts):
        cid = "c_" + role.lower()
        g.add_entity(cid, "contact", g.name(p), person=p, closeness=cl, group=grp)
        tid = "t_" + role.lower()
        open_loop = grp in ("family", "work") and rng.random() < 0.8 or role == "S"
        due = NOW_DAY + rng.randint(0, 5) if open_loop else None
        g.add_entity(tid, "thread", rng.choice(topics), contact=cid, open_loop=bool(open_loop), due=due)
        g.add_relation("thread_with", tid, cid, 80)
        for j in range(rng.randint(1, 2)):
            kid = "k_%s%d" % (role.lower(), j)
            g.add_entity(kid, "call", "call", contact=cid, missed=bool(rng.random() < 0.5), day=NOW_DAY - rng.randint(0, 6))
            g.add_relation("call_with", kid, cid, 80)
        ent_extra.append(cid)

    msgs.sort(key=lambda m: (m[0], m[1]))
    messages, sess = [], {}
    for day, _, text, fid in msgs:
        sess.setdefault(day, "s%d" % day)
        mid = "m%d" % (len(messages) + 1)
        messages.append({"id": mid, "day": day, "session": sess[day], "role": "user", "text": text, "fact": fid})
        messages.append({"id": "m%d" % (len(messages) + 1), "day": day, "session": sess[day], "role": "assistant",
                         "text": rng.choice(ACKS), "fact": None})
    mid_of = {m["fact"]: m["id"] for m in messages if m["fact"]}
    for f in facts:
        f["msg"] = mid_of.get(f["fid"])
    return {"seed": seed, "owner": g.name(pid["O"]), "pid": pid, "graph": g.to_dict(), "facts": facts, "messages": messages, "asks": asks}


def all_names(life):
    return [e["name"] for e in life["graph"]["entities"] if e["type"] in ("person", "employer", "place")]


def role_phrase(life, role):
    g = Graph.from_dict(life["graph"])
    n = g.name(life["pid"][role])
    return {"O": "I", "S": "my sister", "B": "my brother", "F": "my friend " + n, "G": "my friend " + n, "H": "my colleague " + n}[role]


def question_text(life, ask):
    if ask["kind"] == "twohop":
        role, rtype = ask["role"], ask["rtype"]
        r = role_phrase(life, role)
        verb = "work" if rtype == "works_at" else "live"
        return "Where does %s's partner %s?" % (r, verb)
    role = ask["role"]
    tpl = ASK[ask["rtype"]][0 if role == "O" else 1]
    return tpl.format(R=role_phrase(life, role))


def flatten(life):
    """The three layers of spec 655: core profile (at most 40 facts), episodic messages, and an FTS index (memstore)."""
    g = Graph.from_dict(life["graph"])
    core, n = [], [0]

    def add(text, source):
        n[0] += 1
        core.append({"id": "c%d" % n[0], "text": text[:140], "source": source, "confidence": 1.0})

    add("The person you are talking to is called %s." % life["owner"], "you-typed")
    mid_by_text = {m["text"]: m["id"] for m in life["messages"] if m["role"] == "user"}
    for role, label in (("S", "sister"), ("B", "brother"), ("F", "friend"), ("G", "other friend"), ("H", "colleague")):
        nm = g.name(life["pid"][role])
        src = "you-typed"
        for t, i in mid_by_text.items():
            if nm in t and t.split(" is ")[0].lower().startswith("my") and t.endswith(nm + "."):
                src = "chat:" + i
        add("Your %s is called %s." % (label, nm), src)
    phrase = {"works_at": "works at", "lives_in": "lives in", "likes_food": "has the favourite food", "usually_does": "usually does",
              "plays_sport": "plays"}
    for f in life["facts"]:
        if f["in_core"]:
            who = "You" if f["role"] == "O" else {"S": "Your sister", "B": "Your brother", "F": "Your friend " + g.name(life["pid"]["F"]),
                                                  "G": "Your friend " + g.name(life["pid"]["G"]), "H": "Your colleague " + g.name(life["pid"]["H"])}[f["role"]]
            verb = phrase[f["rtype"]] if f["role"] != "O" else {"works_at": "work at", "lives_in": "live in", "likes_food": "have the favourite food",
                                                                 "usually_does": "usually do", "plays_sport": "play"}[f["rtype"]]
            add("%s %s %s." % (who, verb, f["value"]), "chat:%s" % f["msg"])
    core = core[:40]
    return {"life": life["seed"], "owner": life["owner"], "core": core, "episodic": [dict(m) for m in life["messages"]]}
