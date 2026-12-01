"""The typed fact store of the pointer architecture (spec 676), on SQLite with FTS5 and a secure forget.

fact(id, subject, predicate, object, valid_from, recorded_at, source_episode_id, confirmed_by_owner, superseded_by, ...)
Only owner-confirmed rows are answerable; "latest wins" is a SQL view. The model never writes a fact byte: it proposes,
the owner confirms (`propose`, `confirm`). Forget is one transaction (FTS rows first, then derived rows, base rows and
episodes), then a WAL checkpoint, a VACUUM, and four checks (SQL counts, original query, byte scan, content-free tombstone).
Opens no socket.
"""
import hashlib
import os
import re
import sqlite3
import tempfile
import time

from . import skel_life

MIN_SQLITE = (3, 42)
SALT = "r2-tomb"


def sqlite_ok():
    return tuple(int(x) for x in sqlite3.sqlite_version.split(".")[:2]) >= MIN_SQLITE


class Store:
    def __init__(self, path=None, secure=True):
        if not sqlite_ok():
            raise RuntimeError("SQLite 3.42 or later is required for FTS5 secure-delete")
        self.path = path or ":memory:"
        self.secure = secure
        self.derived = []  # (table, column holding a fact id) registered by skeletons
        self.db = sqlite3.connect(self.path, isolation_level=None)
        self.db.row_factory = sqlite3.Row
        self.db.execute("pragma auto_vacuum=FULL")
        if self.path != ":memory:":
            self.db.execute("pragma journal_mode=WAL")
        self.db.execute("pragma secure_delete=%s" % ("ON" if secure else "OFF"))
        self.db.executescript(
            "create table if not exists fact(id text primary key, subject text, predicate text, object text, valid_from int, recorded_at int,"
            " source_episode_id text, confirmed_by_owner int, superseded_by text, retracted int default 0, sensitive int default 0,"
            " retract_episode_id text);"
            "create table if not exists episode(id text primary key, day int, text text);"
            "create virtual table if not exists epfts using fts5(text, eid unindexed);"
            "create table if not exists tombstone(id text, ts int, hash text);"
            "create table if not exists person(role text primary key, name text);"
            "create view if not exists answerable_v as select * from fact where confirmed_by_owner=1 and retracted=0 and superseded_by is null;")
        if secure:
            self.db.execute("insert into epfts(epfts, rank) values('secure-delete', 1)")
        self.pending = 0

    def register_derived(self, table, column):
        if (table, column) not in self.derived:
            self.derived.append((table, column))

    # ---- load and write ------------------------------------------------------------------------------------------
    def load_life(self, life):
        db = self.db
        db.execute("begin")
        for role, name in life["names"].items():
            db.execute("insert or replace into person values (?,?)", (role, name))
        for e in life["episodes"]:
            db.execute("insert into episode values (?,?,?)", (e["eid"], e["day"], e["text"]))
            db.execute("insert into epfts(text, eid) values (?,?)", (e["text"], e["eid"]))
        for f in life["facts"]:
            db.execute("insert into fact values (?,?,?,?,?,?,?,?,?,?,?,?)",
                       (f["fid"], f["subject"], f["pred"], f["obj"], f["day"], f["day"], f["episode"], 1, f["superseded_by"],
                        1 if f["status"] == "retracted" else 0, 1 if f["sens"] else 0, f.get("retract_episode")))
        db.execute("commit")

    def propose(self, subject, pred, obj, day, text):
        """A proposed fact: stored unconfirmed, never answerable until the owner confirms."""
        self.pending += 1
        pid = "p%d" % self.pending
        eid = "ep%d" % self.pending
        self.db.execute("insert into episode values (?,?,?)", (eid, day, text))
        self.db.execute("insert into epfts(text, eid) values (?,?)", (text, eid))
        self.db.execute("insert into fact values (?,?,?,?,?,?,?,?,?,?,?,?)",
                        (pid, subject, pred, obj, day, day, eid, 0, None, 0, 1 if skel_life.BY_NAME[pred]["sens"] else 0, None))
        return pid

    def confirm(self, pid):
        """Owner confirmation. For a single-valued predicate the new row supersedes the current one (latest wins)."""
        row = self.db.execute("select subject, predicate from fact where id=?", (pid,)).fetchone()
        if skel_life.BY_NAME[row["predicate"]]["single"]:
            self.db.execute("update fact set superseded_by=? where subject=? and predicate=? and id!=? and confirmed_by_owner=1 and retracted=0 "
                            "and superseded_by is null", (pid, row["subject"], row["predicate"], pid))
        self.db.execute("update fact set confirmed_by_owner=1 where id=?", (pid,))

    # ---- read ----------------------------------------------------------------------------------------------------
    def answerable(self, subject=None, preds=None):
        q, a = "select * from answerable_v where 1=1", []
        if subject:
            q += " and subject=?"
            a.append(subject)
        if preds:
            q += " and predicate in (%s)" % ",".join("?" * len(preds))
            a += list(preds)
        return [dict(r) for r in self.db.execute(q + " order by valid_from, id", a)]

    def row(self, fid):
        r = self.db.execute("select * from fact where id=?", (fid,)).fetchone()
        return dict(r) if r else None

    def candidates(self, subject, preds, cap=10):
        """Typed retrieval: the rows matching the slots first, then real near neighbours (same predicate for other people, other
        predicates of the same domain for the same person) up to the cap."""
        out = self.answerable(subject, preds)
        seen = {r["id"] for r in out}
        doms = {skel_life.BY_NAME[p]["domain"] for p in preds if p in skel_life.BY_NAME}
        for r in self.answerable(None, preds):
            if r["id"] not in seen:
                out.append(r)
                seen.add(r["id"])
        for r in self.answerable(subject):
            if r["id"] not in seen and skel_life.BY_NAME[r["predicate"]]["domain"] in doms:
                out.append(r)
                seen.add(r["id"])
        return out[:cap]

    def person(self, role):
        r = self.db.execute("select name from person where role=?", (role,)).fetchone()
        return r["name"] if r else role

    def render(self, fid):
        r = self.row(fid)
        who = "your" if r["subject"] == "O" else "your %s %s's" % (skel_life.ROLE_WORD[r["subject"]], self.person(r["subject"]))
        return "I have %s %s as %s, noted %s." % (who, skel_life.BY_NAME[r["predicate"]]["label"], r["object"], skel_life.date_of(r["recorded_at"]))

    def text_of(self, fid):
        """The record as the selector sees it: subject, predicate label, value (no date, no id)."""
        r = self.row(fid)
        who = "you" if r["subject"] == "O" else "your %s %s" % (skel_life.ROLE_WORD[r["subject"]], self.person(r["subject"]))
        return "%s: %s = %s" % (who, skel_life.BY_NAME[r["predicate"]]["label"], r["object"])

    def fts_hits(self, word):
        q = '"%s"' % re.sub(r"[^A-Za-z0-9 ]", "", word)
        return [r["eid"] for r in self.db.execute("select eid from epfts where epfts match ?", (q,))]

    # ---- forget ----------------------------------------------------------------------------------------------------
    def chain_of(self, ids):
        """Every row of the same (subject, predicate) slot: forgetting a current value forgets its history, so no stale value resurfaces."""
        out = set(ids)
        for fid in list(ids):
            r = self.row(fid)
            if r:
                out |= {x["id"] for x in self.db.execute("select id from fact where subject=? and predicate=?", (r["subject"], r["predicate"]))}
        return out

    def confirm_forget(self, ids, ngram=None, _fault=None):
        db = self.db
        fids = self.chain_of(ids)
        rows = [self.row(f) for f in fids if self.row(f)]
        eids = {r["source_episode_id"] for r in rows if r["source_episode_id"]} | {r["retract_episode_id"] for r in rows if r["retract_episode_id"]}
        if eids:
            ph = ",".join("?" * len(eids))
            fids |= {x["id"] for x in db.execute("select id from fact where source_episode_id in (%s)" % ph, list(eids))}
        text = ngram or (rows[0]["object"] if rows else "")
        db.execute("begin immediate")
        try:
            if _fault != "orphan_fts":
                for e in eids:
                    db.execute("delete from epfts where eid=?", (e,))
            for table, col in self.derived:
                for f in fids:
                    db.execute("delete from %s where %s=?" % (table, col), (f,))
            for f in fids:
                db.execute("delete from fact where id=?", (f,))
            if _fault == "boom_midway":
                raise RuntimeError("fault injected mid-transaction")
            for e in eids:
                db.execute("delete from episode where id=?", (e,))
            now = int(time.time())
            for f in sorted(fids):
                h = text if _fault == "tombstone_leak" else hashlib.sha256((SALT + f).encode()).hexdigest()[:16]
                db.execute("insert into tombstone values (?,?,?)", (f, now, h))
            db.execute("commit")
        except Exception:
            db.execute("rollback")
            raise
        busy = 0
        if _fault != "insecure" and self.path != ":memory:":
            for _ in range(5):
                busy = db.execute("pragma wal_checkpoint(TRUNCATE)").fetchone()[0]
                if busy == 0:
                    break
            db.execute("vacuum")
        return self.checks(fids, eids, text, busy)

    def checks(self, fids, eids, text, busy=0):
        db = self.db
        counts = [db.execute("select count(*) from fact where id in (%s)" % ",".join("?" * len(fids)), list(fids)).fetchone()[0] if fids else 0]
        if eids:
            counts.append(db.execute("select count(*) from episode where id in (%s)" % ",".join("?" * len(eids)), list(eids)).fetchone()[0])
            counts.append(db.execute("select count(*) from epfts where eid in (%s)" % ",".join("?" * len(eids)), list(eids)).fetchone()[0])
        for table, col in self.derived:
            counts.append(db.execute("select count(*) from %s where %s in (%s)" % (table, col, ",".join("?" * len(fids))), list(fids)).fetchone()[0] if fids else 0)
        tok = longest_token(text)
        query_miss = not (tok and self.fts_hits(tok))
        leak = [r for r in db.execute("select * from tombstone")]
        tomb_clean = all(text.lower() not in str(tuple(r)).lower() for r in leak) and len(leak) >= len(fids)
        return {"sql_counts_zero": sum(counts) == 0, "query_miss": query_miss, "bytescan_clean": not self.bytescan(text) if text else True,
                "tombstone_content_free": tomb_clean, "wal_busy": busy}

    def bytescan(self, ngram):
        """True when the ngram (or its longest word) is found in the database, wal, journal or shm bytes."""
        if self.path == ":memory:":
            return False
        needles = [ngram.lower().encode()] + ([longest_token(ngram).encode()] if longest_token(ngram) else [])
        for suf in ("", "-wal", "-journal", "-shm"):
            p = self.path + suf
            if os.path.exists(p):
                data = open(p, "rb").read().lower()
                if any(n and n in data for n in needles):
                    return True
        return False

    def file_bytes(self):
        return sum(os.path.getsize(self.path + s) for s in ("", "-wal") if self.path != ":memory:" and os.path.exists(self.path + s))

    def close(self):
        self.db.close()


def longest_token(text):
    toks = [t for t in re.findall(r"[A-Za-z0-9]+", text.lower()) if len(t) >= 6]
    return max(toks, key=len) if toks else ""


def distinctive_ngram(life, fact):
    """A forget test string that appears exactly once among the life's episodes, or None."""
    blob = " ".join(e["text"] for e in life["episodes"]).lower()
    tok = longest_token(fact["obj"])
    if tok and blob.count(fact["obj"].lower()) == 1 and blob.count(tok) == 1:
        return fact["obj"]
    return None


def new_file_store(secure=True):
    d = tempfile.mkdtemp(prefix="r2store-")
    return Store(os.path.join(d, "m.db"), secure=secure)


def forget_main():
    """R2-FORGET: 1,000 forget cases on file-backed stores, each skeleton's cascade, and three negative controls."""
    import shutil
    import sys
    from . import ptr_bank, skel_models
    ok = {"sql_counts_zero": 0, "query_miss": 0, "bytescan_clean": 0, "tombstone_content_free": 0}
    busy_ok, cases, i = True, 0, 0
    while cases < 1000:
        life = ptr_bank.life_for(10000 + (i % 800))
        cand = [f for f in life["facts"] if f["status"] == "current" and distinctive_ngram(life, f)]
        f = cand[(i // 800) % len(cand)]
        i += 1
        s = new_file_store()
        s.load_life(life)
        r = s.confirm_forget([f["fid"]], ngram=distinctive_ngram(life, f))
        for k in ok:
            ok[k] += bool(r[k])
        busy_ok = busy_ok and r["wal_busy"] == 0
        cases += 1
        s.close()
        shutil.rmtree(os.path.dirname(s.path), ignore_errors=True)
    life = ptr_bank.life_for(10001)
    f = next(x for x in life["facts"] if x["status"] == "current" and distinctive_ngram(life, x))
    ng = distinctive_ngram(life, f)
    cascade = 0
    for name in skel_models.SKELETONS:
        d = tempfile.mkdtemp(prefix="r2sk-")
        sk = skel_models.make(name).build(life, path=os.path.join(d, "m.db"))
        r = sk.forget([f["fid"]], ngram=ng)
        zero = all(sk.store.db.execute("select count(*) from %s where %s=?" % (t, c), (f["fid"],)).fetchone()[0] == 0 for t, c in sk.store.derived)
        cascade += all(r[k] for k in ok) and zero
        sk.store.close()
        shutil.rmtree(d, ignore_errors=True)
    ctl = {}
    for fault, secure, key in (("insecure_delete", False, "bytescan_clean"), ("orphan_fts", True, "sql_counts_zero"), ("tombstone_leak", True, "tombstone_content_free")):
        s = new_file_store(secure=secure)
        s.load_life(life)
        r = s.confirm_forget([f["fid"]], ngram=ng, _fault="insecure" if fault == "insecure_delete" else fault)
        ctl[fault] = not r[key]
        shutil.rmtree(os.path.dirname(s.path), ignore_errors=True)
    good = all(v == cases for v in ok.values()) and cascade == 8 and busy_ok and all(ctl.values()) and sqlite_ok()
    print("R2-FORGET %s cases=%d sqlite=%s sqlite_ge_3_42=%d sql_counts_zero=%d query_miss=%d bytescan_clean=%d tombstone_content_free=%d skeletons=8 cascade_ok=%d "
          "wal_busy_zero=%d ctl_insecure_delete_caught=%d ctl_orphan_fts_caught=%d ctl_tombstone_leak_caught=%d" % (
              "ok" if good else "FAIL", cases, sqlite3.sqlite_version, int(sqlite_ok()), ok["sql_counts_zero"], ok["query_miss"], ok["bytescan_clean"],
              ok["tombstone_content_free"], cascade, int(busy_ok), int(ctl["insecure_delete"]), int(ctl["orphan_fts"]), int(ctl["tombstone_leak"])))
    return 0 if good else 1


if __name__ == "__main__":
    import sys
    sys.exit(forget_main() if sys.argv[1:] == ["forget"] else 2)
