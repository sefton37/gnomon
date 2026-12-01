"""Eight memory skeletons behind one interface (spec 676, Part B).

S-flat (typed-fact table, the baseline), S-hier (domain, subdomain, fact), S-graph (typed entities and relations, at most two
hops), S-facet (a matrix over six axes: place, time, people, activity, role, motive), S-time (time-first episodes with linked
facts), and three hybrids fixed in advance: H-graphfacet, H-hiertime, H-flatfacet. All use the same confirmed fact table
(`ptr_store`) and register their derived tables with it, so one forget transaction cascades through every structure and one database
file set holds everything (no side index). Interface: build(life, method), schema(), retrieve(slots, cap), write(statement), forget(ids),
bytes(), axes. No network.
"""
import copy
import random
import re
import zlib

from . import ptr_store as ST, skel_life

SKELETONS = {"S-flat": ("flat",), "S-hier": ("hier",), "S-graph": ("graph",), "S-facet": ("facet",), "S-time": ("time",),
             "H-graphfacet": ("graph", "facet"), "H-hiertime": ("hier", "time"), "H-flatfacet": ("flat", "facet")}
AXES_OF = {"flat": (), "hier": (), "graph": ("people", "place"), "facet": skel_life.AXES, "time": ("time",)}
FIELDS = {"flat": 0, "hier": 2, "graph": 2, "facet": 6, "time": 1}
EXTRA = {"flat": 0, "hier": 2, "graph": 1, "facet": 1, "time": 1}
P_ERR = {"model": 0.2, "rule": 0.0}


class CatchAll(Exception):
    pass


def lint_schema(preds):
    """A schema with a catch-all predicate (other, misc, general ...) is rejected so coverage cannot be bought."""
    for p in preds:
        if p in skel_life.CATCHALL or re.search(r"(^|_)(other|misc|general|catchall|etc|anything)(_|$)", p):
            raise CatchAll(p)


def make(name, drop_axis=None, drop_supersession=False, drop_time=False):
    return Skeleton(name, SKELETONS[name], drop_axis, drop_supersession, drop_time)


# ---- tags -------------------------------------------------------------------------------------------------------------
_PLACE = [("home", r"home|house|spare room|kitchen|hall|shed|cellar|attic|porch|bedroom"), ("work", r"work|office|depot|shift|manager|project|deadline"),
          ("away", r"holiday|trip|visit|travel|born in|grew up"), ("out", r"shop|market|gym|clinic|cafe|park|station|library|allotment|bank")]
_MOTIVE = [("security", r"money|house|safe|savings|roof|hospital|heights|water|sleep|car"), ("relatedness", r"friend|family|call|alone|lonely|ignored|neighbour|touch|walk"),
           ("competence", r"learn|course|fail|race|meeting|training|forget|names|crowd|bad parent|time"), ("autonomy", r"quiet|rota|boat|coast|told what|lift|shed|lost|alone")]


def rule_tags(text):
    """Lexicon-derived tags from a statement alone (the cheap build method)."""
    t = text.lower()
    place = next((v for v, rx in _PLACE if re.search(rx, t)), "none")
    time = ("weekend" if re.search(r"saturday|sunday|weekend", t) else "weekday" if re.search(r"monday|tuesday|wednesday|thursday|friday|weekday", t)
            else "morning" if re.search(r"morning|dawn|jog|8 am|9 am", t) else "evening" if re.search(r"evening|night|bedtime|o'clock|7 pm|6 pm", t)
            else "yearly" if re.search(r"january|february|march|april|may|june|july|august|september|october|november|december", t) else "anytime")
    people = ("partner" if "partner" in t else "family" if re.search(r"sister|brother|mum|dad|godparent", t) else "friend" if "friend" in t
              else "colleague" if re.search(r"colleague|manager|mentor", t) else "self")
    activity = ("work" if re.search(r"work|job|project|shift", t) else "care" if re.search(r"doctor|clinic|medicine|allerg|diet|checkup|eye", t)
                else "social" if re.search(r"friend|dinner|call|talk", t) else "travel" if re.search(r"holiday|trip|commute|visit", t)
                else "chores" if re.search(r"bin|chore|laundry|shop", t) else "leisure" if re.search(r"play|hobby|read|sport|cafe", t) else "routine")
    role = ("employee" if re.search(r"work|job|manager", t) else "patient" if re.search(r"doctor|clinic|medicine|allerg|checkup", t)
            else "learner" if re.search(r"course|studied", t) else "neighbour" if "neighbour" in t else "self")
    motive = "neutral"
    pol = "fear" if re.search(r"afraid|worry|avoid", t) else "want" if re.search(r"\bwant|hope", t) else "need" if re.search(r"\bneed", t) else None
    if pol:
        motive = pol + "_" + next((v for v, rx in _MOTIVE if re.search(rx, t)), "security")
    return {"place": place, "time": time, "people": people, "activity": activity, "role": role, "motive": motive}


def noisy(oracle, p, rng):
    out = dict(oracle)
    for ax in skel_life.AXES:
        if rng.random() < p:
            out[ax] = rng.choice([v for v in skel_life.AXIS_VALUES[ax] if v != oracle[ax]])
    return out


class Skeleton:
    def __init__(self, name, kinds, drop_axis=None, drop_supersession=False, drop_time=False):
        self.name, self.kinds = name, kinds
        self.drop_axis, self.drop_supersession, self.drop_time = drop_axis, drop_supersession, drop_time
        ax = {a for k in kinds for a in AXES_OF[k]}
        if drop_axis:
            ax.discard(drop_axis)
        if drop_time:
            ax.discard("time")
        self.axes = tuple(a for a in skel_life.AXES if a in ax)
        self.extra_decodes = sum(EXTRA[k] for k in kinds)
        self.fields = sum(FIELDS[k] for k in kinds)
        self.store = None

    # ---- interface ---------------------------------------------------------------------------------------------
    def schema(self):
        lint_schema(skel_life.PRED_NAMES)
        return {"predicates": list(skel_life.PRED_NAMES), "axes": list(self.axes), "depth": 3 if "hier" in self.kinds else 2 if "graph" in self.kinds else 1}

    def build(self, life, method="oracle", path=None, seed=0):
        self.life_sha = skel_life.life_sha(life)
        loaded = copy.deepcopy(life)
        if self.drop_supersession:
            for f in loaded["facts"]:
                f["superseded_by"] = None
        self.store = st = ST.Store(path)
        st.load_life(loaded)
        self.rng = random.Random(seed)
        db = st.db
        names = life["names"]
        if "hier" in self.kinds:
            db.execute("create table node(id integer primary key, domain text, sub text, fact_id text)")
            st.register_derived("node", "fact_id")
        if "graph" in self.kinds:
            db.execute("create table entity(id text primary key, kind text, name text, fact_id text)")
            db.execute("create table edge(id integer primary key, src text, rel text, dst text, fact_id text, people text, place text)")
            st.register_derived("edge", "fact_id")
            st.register_derived("entity", "fact_id")
            for r, n in names.items():
                db.execute("insert into entity values (?,?,?,NULL)", ("pe_" + r, "person", n))
                if r != "O":
                    db.execute("insert into edge(src, rel, dst, fact_id, people, place) values (?,?,?,NULL,NULL,NULL)", ("pe_O", "knows_" + r, "pe_" + r))
        if "facet" in self.kinds:
            db.execute("create table facet(fact_id text, axis text, value text)")
            st.register_derived("facet", "fact_id")
        if "time" in self.kinds:
            db.execute("create table timeline(fact_id text, episode_id text, day int)")
            st.register_derived("timeline", "fact_id")
        db.execute("begin")
        for f in loaded["facts"]:
            p = skel_life.BY_NAME[f["pred"]]
            tags = self.tags_for(f, life, method)
            if "hier" in self.kinds:
                db.execute("insert into node(domain, sub, fact_id) values (?,?,?)", (p["domain"], p["sub"], f["fid"]))
            if "graph" in self.kinds:
                db.execute("insert into entity values (?,?,?,?)", ("v_" + f["fid"], "value", f["obj"], f["fid"]))
                db.execute("insert into edge(src, rel, dst, fact_id, people, place) values (?,?,?,?,?,?)",
                           ("pe_" + f["subject"], f["pred"], "v_" + f["fid"], f["fid"], tags["people"], tags["place"]))
            if "facet" in self.kinds:
                for ax in self.axes if self.drop_axis is None and not self.drop_time else [a for a in self.axes if a in AXES_OF["facet"]]:
                    if ax in AXES_OF["facet"]:
                        db.execute("insert into facet values (?,?,?)", (f["fid"], ax, tags[ax]))
            if "time" in self.kinds:
                db.execute("insert into timeline values (?,?,?)", (f["fid"], f["episode"], f["day"]))
        db.execute("commit")
        return self

    def tags_for(self, f, life, method):
        if method == "oracle":
            return f["tags"]
        stmt = skel_life.statement(f["pred"], f["subject"], f["obj"], life["names"])
        rng = random.Random(zlib.crc32((f["fid"] + method).encode()))
        prop = rule_tags(stmt) if method == "rule" else noisy(f["tags"], P_ERR["model"], random.Random(zlib.crc32(f["fid"].encode())))
        if method == "rule":
            return prop
        out = dict(prop)  # the owner corrects most wrong fields at confirmation
        for ax in skel_life.AXES:
            if out[ax] != f["tags"][ax] and rng.random() < 0.9:
                out[ax] = f["tags"][ax]
        return out

    def write(self, statement, fact, method="oracle", seed=0):
        """A proposal for one new fact with its tags and the owner taps it costs: one to accept, plus one per corrected field."""
        rng = random.Random(seed * 7919 + len(statement))
        oracle = fact["tags"]
        prop = oracle if method == "oracle" else rule_tags(statement) if method == "rule" else noisy(oracle, P_ERR["model"], rng)
        fields = [a for a in self.axes] + (["domain", "sub"] if "hier" in self.kinds else []) + (["episode"] if "time" in self.kinds else [])
        wrong = 0
        for f in fields:
            if f in oracle and prop[f] != oracle[f] and rng.random() < 0.9:
                wrong += 1
            elif f in ("domain", "sub", "episode") and method != "oracle" and rng.random() < P_ERR.get(method, 0.1) / 2:
                wrong += 1
        return {"tags": prop, "taps": 1 + wrong}

    def retrieve(self, slots, cap=10):
        st = self.store
        subject, preds = slots.get("subject"), slots.get("predicates") or []
        facets, window = slots.get("facets") or {}, slots.get("window")
        rows = st.answerable()
        by_id = {r["id"]: r for r in rows}
        target = [r for r in rows if (subject is None or r["subject"] == subject) and (not preds or r["predicate"] in preds)]
        pools = []
        if "flat" in self.kinds and preds:
            pools.append({r["id"] for r in rows if r["predicate"] in preds})
        if "hier" in self.kinds and preds:
            subs = {(skel_life.BY_NAME[p]["domain"], skel_life.BY_NAME[p]["sub"]) for p in preds}
            pools.append({x[0] for d, s in subs for x in st.db.execute("select fact_id from node where domain=? and sub=?", (d, s))})
        if "graph" in self.kinds and (subject or preds):
            srcs = {"pe_" + subject} if subject else {"pe_" + r for r in "OSBFGH"}
            if subject == "O":
                srcs |= {"pe_" + r for r in "SBFGH"}  # the second hop: the people the owner knows
            q = "select fact_id from edge where fact_id is not null and src in (%s)" % ",".join("?" * len(srcs))
            a = list(srcs)
            if preds:
                q += " and rel in (%s)" % ",".join("?" * len(preds))
                a += list(preds)
            for ax in ("people", "place"):
                if ax in facets and ax in self.axes:
                    q += " and %s=?" % ax
                    a.append(facets[ax])
            pools.append({x[0] for x in st.db.execute(q, a)})
        if "facet" in self.kinds and facets:
            sel = None
            for ax, v in facets.items():
                if ax in self.axes and ax in AXES_OF["facet"] and "facet" in self.kinds:
                    ids = {x[0] for x in st.db.execute("select fact_id from facet where axis=? and value=?", (ax, v))}
                    sel = ids if sel is None else sel & ids
            if sel is not None:
                pools.append(sel)
        if "time" in self.kinds and window:
            pools.append({x[0] for x in st.db.execute("select fact_id from timeline where day between ? and ?", window)})
        pools = [p & set(by_id) for p in pools]
        if pools:
            final = set.intersection(*pools) or set.union(*pools)
        else:
            final = {r["id"] for r in target}
        ordered = [r for r in target if r["id"] in final] + [by_id[i] for i in sorted(final, key=lambda x: (by_id[x]["valid_from"], x)) if by_id[i] not in target]
        return ordered[:cap]

    def forget(self, ids, ngram=None):
        return self.store.confirm_forget(ids, ngram=ngram)

    def bytes(self):
        d = self.store.db
        return d.execute("pragma page_count").fetchone()[0] * d.execute("pragma page_size").fetchone()[0]
