"""Episodic memory with SQLite FTS5 (python's sqlite3 stands in for SQLCipher; 655 owns the real store).

Recall policy mirrors 655's design: every token of the query is quoted so punctuation and FTS
operators cannot break a query. `recall_question` adds one expansion round (names found in the
first hits), which lets a two-hop question reach the partner's own fact.
"""
import re
import sqlite3

STOP = frozenset("""a an the is are was were be been am do does did my your you i me we our their his her its of to in on at for with
and or but what where when who which how why this that these those it as by from about any there have has had can could would
should will not no yes please tell say said remember""".split())


def tokens(text):
    out = []
    for t in re.findall(r"[A-Za-z0-9]+", text.lower()):
        if t not in STOP and len(t) > 1 and t not in out:
            out.append(t)
    return out


def match_expr(text):
    toks = tokens(text)
    return " OR ".join('"%s"' % t for t in toks) if toks else None


class MemStore:
    def __init__(self, flat):
        self.core = [dict(c) for c in flat["core"]]
        self.db = sqlite3.connect(":memory:")
        self.db.execute("create table msg(id text primary key, day int, session text, role text, text text, fact text)")
        self.db.execute("create virtual table fts using fts5(text, mid unindexed, tokenize='porter')")
        for m in flat["episodic"]:
            self.db.execute("insert into msg values (?,?,?,?,?,?)", (m["id"], m["day"], m["session"], m["role"], m["text"], m["fact"]))
            if m["role"] == "user":
                self.db.execute("insert into fts(text, mid) values (?,?)", (m["text"], m["id"]))

    def recall(self, query, k=8):
        expr = match_expr(query)
        if not expr:
            return []
        rows = self.db.execute(
            "select msg.id, msg.day, msg.text, bm25(fts) as r from fts join msg on msg.id = fts.mid "
            "where fts match ? order by r, msg.day desc limit ?", (expr, k)).fetchall()
        return [{"id": r[0], "day": r[1], "text": r[2], "rank": r[3]} for r in rows]

    def recall_question(self, question, k=8):
        """First round on the question's own tokens, second round on proper names found in those hits."""
        first = self.recall(question, k)
        names = []
        for h in first:
            for w in re.findall(r"(?<=[a-z,] )[A-Z][a-z]+", h["text"]):
                if w not in names:
                    names.append(w)
        seen = {h["id"] for h in first}
        second = []
        if names:
            for h in self.recall(" ".join(names[:6]) + " " + question, k):
                if h["id"] not in seen:
                    second.append(h)
                    seen.add(h["id"])
        merged = first + second
        return merged[:k + 4]

    def forget(self, fid):
        """Remove a fact's message (and its core-profile entry) everywhere, like forget-one in 655."""
        mids = [r[0] for r in self.db.execute("select id from msg where fact = ?", (fid,))]
        for mid in mids:
            self.db.execute("delete from fts where mid = ?", (mid,))
            self.db.execute("delete from msg where id = ?", (mid,))
        self.core = [c for c in self.core if c["source"].replace("chat:", "") not in mids]
        return len(mids)

    def count(self):
        return self.db.execute("select count(*) from msg").fetchone()[0]
