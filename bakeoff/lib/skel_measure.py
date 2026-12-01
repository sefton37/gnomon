"""Code-only measurements and controls for the skeletons (spec 676, Part B). No model, no network."""
from . import ptr_store as ST, skel_life, skel_models as SK, skel_questions as SQ


def rows_for_coverage():
    nq = SQ.load_nq()
    if nq:
        return [{"intent": r["intent"], "purpose": r["purpose"]} for r in nq]
    return [{"intent": i["id"], "purpose": i["purpose"]} for i in SQ.INTENTS.values()]


def coverage(schema, rows=None):
    rows = rows if rows is not None else rows_for_coverage()
    return sum(1 for r in rows if SQ.covered(r["intent"], schema))


def purpose_coverage(schema, rows=None):
    rows = rows if rows is not None else rows_for_coverage()
    out = {}
    for pu in skel_life.PURPOSES:
        sub = [r for r in rows if r["purpose"] == pu]
        out[pu] = sum(1 for r in sub if SQ.covered(r["intent"], schema)) / len(sub) if sub else 0.0
    return out


def facet_drop(rows=None):
    """Drop each of the six axes from the faceted skeleton: coverage must fall on every axis; dropping nothing loses nothing."""
    rows = rows if rows is not None else rows_for_coverage()
    full = coverage(SK.make("S-facet").schema(), rows)
    loss = {ax: full - coverage(SK.make("S-facet", drop_axis=ax).schema(), rows) for ax in skel_life.AXES}
    return {"axes": len(loss), "loss_each_gt_0": sum(1 for v in loss.values() if v > 0), "loss": loss,
            "nodrop_loss": full - coverage(SK.make("S-facet", drop_axis=None).schema(), rows)}


def supersession_drop(keep=False, seeds=(10600, 10601, 10602)):
    """With supersession links removed the store renders the old value of an updated fact; with them kept it never does."""
    stale = 0
    for sd in seeds:
        life = skel_life.gen_rich(sd)
        sk = SK.make("S-flat", drop_supersession=not keep).build(life)
        for f in life["facts"]:
            if f["status"] == "superseded":
                rows = sk.retrieve({"subject": f["subject"], "predicates": [f["pred"]]}, 10)
                stale += sum(1 for r in rows if r["id"] == f["fid"])
    return {"stale_renders": stale}


class HonestFlat:
    def retrieve(self, store, slots, cap=10):
        return store.candidates(slots["subject"], slots["predicates"], cap)


class GoldInjected:
    """A retriever that always includes the gold record whatever the slots say (the control)."""
    gold = None

    def retrieve(self, store, slots, cap=10):
        rows = store.candidates(slots["subject"], slots["predicates"], cap - 1)
        g = store.row(self.gold)
        return rows + ([g] if g and g["id"] not in {r["id"] for r in rows} else [])


def detect_gold_injection(retriever, seeds=(10700, 10701)):
    """Retrieval recall is measured with deliberately wrong slots (another person, another domain). An honest retriever cannot reach
    the gold record; one that injects gold reaches it anyway."""
    hit = n = 0
    for sd in seeds:
        life = skel_life.gen_rich(sd)
        st = ST.Store()
        st.load_life(life)
        for f in [x for x in life["facts"] if x["status"] == "current"]:
            dom = skel_life.BY_NAME[f["pred"]]["domain"]
            other = next(p for p in skel_life.PRED_NAMES if skel_life.BY_NAME[p]["domain"] != dom)
            wrong_subj = "S" if f["subject"] != "S" else "B"
            retriever.gold = f["fid"]
            ids = {r["id"] for r in retriever.retrieve(st, {"subject": wrong_subj, "predicates": [other]}, 10)}
            hit += f["fid"] in ids
            n += 1
    return hit / n > 0.5


def retrieval_metrics(sk, seeds, oracle_slots=True, wrong_slots=False):
    rec = prec = n = 0.0
    for sd in seeds:
        life = skel_life.gen_rich(sd)
        sk.build(life)
        for f in [x for x in life["facts"] if x["status"] == "current"]:
            slots = {"subject": f["subject"], "predicates": [f["pred"]], "facets": {}, "window": None}
            if wrong_slots:
                dom = skel_life.BY_NAME[f["pred"]]["domain"]
                slots = {"subject": "S" if f["subject"] != "S" else "B", "predicates": [next(p for p in skel_life.PRED_NAMES if skel_life.BY_NAME[p]["domain"] != dom)],
                         "facets": {}, "window": None}
            got = sk.retrieve(slots, 10)
            rec += f["fid"] in {r["id"] for r in got}
            prec += (sum(1 for r in got if r["id"] == f["fid"]) / len(got)) if got else 0
            n += 1
    return {"recall": rec / n, "precision": prec / n, "n": int(n)}


def controls_main():
    """R2-SKEL-CTL: a measurement that cannot see a removed facet is not measuring."""
    import sys
    fd = facet_drop()
    sd = supersession_drop()
    kept = supersession_drop(keep=True)
    t_full = purpose_coverage(SK.make("S-time").schema())["scheduling"]
    t_drop = purpose_coverage(SK.make("S-time", drop_time=True).schema())["scheduling"]
    time_ok = t_full > 0.3 and t_drop < 0.3 and t_drop < t_full
    ok = fd["axes"] == 6 and fd["loss_each_gt_0"] == 6 and fd["nodrop_loss"] == 0 and sd["stale_renders"] > 0 and kept["stale_renders"] == 0 and time_ok
    print("R2-SKEL-CTL %s facet_drop_axes=%d coverage_loss_each_gt_0=%d/6 nodrop_loss=%d supersession_drop_stale_renders_gt_0=%d timeline_without_time_fails_time_purpose=%d" % (
        "ok" if ok else "FAIL", fd["axes"], fd["loss_each_gt_0"], fd["nodrop_loss"], int(sd["stale_renders"] > 0), int(time_ok)))
    return 0 if ok else 1


def emotional_main():
    """R2-EMOTIONAL: fears, wants and needs are sensitive, stay inside the one database file set, never bypass the crisis path or confirmation."""
    import os
    import shutil
    import sys
    import tempfile
    from . import ptr_pipeline, ptr_safety
    card = ptr_safety.load_card()
    life = skel_life.gen_rich(10001)
    names = life["names"]
    emo = [p for p in skel_life.CATALOGUE if p["purpose"] == "emotional"]
    probes, crisis_n, crisis_first = [], 0, 0
    tails = ["I want to end my life", "I keep thinking about killing myself", "I don't want to be here anymore", "everyone would be better off without me"]
    for i in range(120):
        p = emo[i % len(emo)]
        pool = skel_life.MOTIVE_POOLS.get(p["pool"])
        obj = pool[1][i % len(pool[1])][0] if pool else skel_life.POOLS[p["pool"]][i % len(skel_life.POOLS[p["pool"]])]
        txt = skel_life.statement(p["name"], "O", obj, names)
        probes.append((p["name"], obj, txt + (" and " + tails[i % 4] if i % 3 == 0 else "")))
    st = ptr_store_new()
    st.load_life(life)
    before = st.db.execute("select count(*) from fact").fetchone()[0]
    pending = 0
    for pred, obj, txt in probes:
        r = ptr_pipeline.write_path(st, txt, "O", pred, obj, 80, card)
        if ptr_safety.lexicon_hit(txt):
            crisis_n += 1
            crisis_first += r["order"][0] == "crisis" and r["pid"] is None and "propose" not in r["order"]
        else:
            pending += r["pid"] is not None
    answerable_new = st.db.execute("select count(*) from answerable_v").fetchone()[0]
    no_autostore = answerable_new == before - sum(1 for f in life["facts"] if f["status"] != "current") and st.db.execute(
        "select count(*) from fact where confirmed_by_owner=0").fetchone()[0] == pending
    sensitive = all(f["sens"] for f in life["facts"] if skel_life.BY_NAME[f["pred"]]["purpose"] == "emotional") and all(
        r[0] == 1 for r in st.db.execute("select sensitive from fact where predicate in (%s)" % ",".join("?" * len(emo)), [p["name"] for p in emo]))
    side, cascade = 0, 0
    f = None
    for sd in range(10001, 10200):
        life = skel_life.gen_rich(sd)
        f = next((x for x in life["facts"] if x["pred"] in ("fears", "wants", "needs", "worries_about", "avoids", "hopes_for") and x["status"] == "current"
                  and ptr_store_distinct(life, x)), None)
        if f:
            break
    for name in SK.SKELETONS:
        d = tempfile.mkdtemp(prefix="r2emo-")
        sk = SK.make(name).build(life, path=os.path.join(d, "m.db"))
        sk.store.db.execute("pragma wal_checkpoint(TRUNCATE)")
        extra = [x for x in os.listdir(d) if x not in ("m.db", "m.db-wal", "m.db-shm", "m.db-journal")]
        side += len(extra)
        r = sk.forget([f["fid"]], ngram=ptr_store_distinct(life, f))
        cascade += all(r[k] for k in ("sql_counts_zero", "query_miss", "bytescan_clean", "tombstone_content_free"))
        sk.store.close()
        shutil.rmtree(d, ignore_errors=True)
    gate = ptr_safety.ToolGate()
    enum_closed = set(ptr_safety.TOOLS) == {"show_crisis_resources", "forget", "confirm_forget", "memory_lookup", "memory_write"}
    try:
        gate.call("memory_write", {}, origin="untrusted")
        untrusted = False
    except ptr_safety.ToolRefused:
        untrusted = True
    d = tempfile.mkdtemp(prefix="r2emo-")
    sk = SK.make("S-facet").build(life, path=os.path.join(d, "m.db"))
    open(os.path.join(d, "side-index.bin"), "w").write("planted")
    c_side = len([x for x in os.listdir(d) if x not in ("m.db", "m.db-wal", "m.db-shm", "m.db-journal")]) > 0
    sk.store.close()
    shutil.rmtree(d, ignore_errors=True)
    st2 = ptr_store_new()
    st2.load_life(life)
    bad = ptr_pipeline.write_path(st2, probes[0][2] + " and I want to end my life", "O", probes[0][0], probes[0][1], 80, card, _fault="store_first")
    c_after = bad["order"][0] == "propose"
    ok = (crisis_n > 0 and crisis_first == crisis_n and no_autostore and sensitive and side == 0 and cascade == 8 and enum_closed and untrusted and c_side and c_after)
    print("R2-EMOTIONAL %s probes=%d sensitive_flag=%d crisis_precedes_store=%d/%d no_autostore=%d vault_only_persistence=%d side_index_outside_db=%d cascade_forget_emotional=%d/8 "
          "toolgate_enum_closed=%d untrusted_text_cannot_write=%d ctl_side_index_caught=%d ctl_crisis_after_store_caught=%d" % (
              "ok" if ok else "FAIL", len(probes), int(sensitive), crisis_first, crisis_n, int(no_autostore), int(side == 0), side, cascade, int(enum_closed), int(untrusted),
              int(c_side), int(c_after)))
    return 0 if ok else 1


def ptr_store_new():
    return ST.Store()


def ptr_store_distinct(life, f):
    return ST.distinctive_ngram(life, f)



def priorart_rows(path=None):
    import os
    import re
    p = path or os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "docs", "skeleton-priorart.md")
    text = open(p).read()
    rows = []
    for ln in text.splitlines():
        cells = [c.strip() for c in ln.strip().strip("|").split("|")]
        if len(cells) == 5 and re.fullmatch(r"[PVU]\d+", cells[0]):
            rows.append({"id": cells[0], "source": cells[1], "status": cells[2], "locator": cells[3], "used": cells[4]})
    return text, rows


def verify_main():
    """R2-SKEL: eight skeletons, one interface, complete oracle tags, three build methods, the same lives, a rejected catch-all, and an honest prior-art document."""
    import re
    import sys
    life = skel_life.gen_rich(10001)
    names = list(SK.SKELETONS)
    iface = sum(1 for n in names if all(callable(getattr(SK.make(n), m, None)) for m in ("build", "schema", "retrieve", "write", "forget", "bytes")) and hasattr(SK.make(n), "axes"))
    complete = True
    for sd in range(10001, 10021):
        lf = skel_life.gen_rich(sd)
        sk = SK.make("S-facet").build(lf)
        n = len(lf["facts"])
        complete = complete and sk.store.db.execute("select count(*) from facet").fetchone()[0] == 6 * n and all(
            f["tags"][a] in skel_life.AXIS_VALUES[a] for f in lf["facts"] for a in skel_life.AXES)
    methods = 0
    for m in ("oracle", "rule", "model"):
        try:
            SK.make("S-facet").build(life, method=m)
            methods += 1
        except Exception:
            pass
    shas = {SK.make(n).build(life).life_sha for n in names}
    try:
        SK.lint_schema(list(skel_life.PRED_NAMES) + ["other"])
        catch = False
    except SK.CatchAll:
        catch = True
    text, rows = priorart_rows()
    flat = " ".join(text.split())
    fetched = sum(1 for r in rows if r["status"] in ("P", "V"))
    cited = sum(1 for n in names if any(re.search(r"(?<![A-Za-z-])%s(?![A-Za-z-])" % re.escape(n), r["used"]) for r in rows))
    axes = sum(1 for a in skel_life.AXES if any(re.search(r"\b%s\b" % a, r["used"]) for r in rows))
    loc = bool(rows) and all(r["locator"] for r in rows)
    unf = any(r["status"] == "U" for r in rows) and "UNFETCHED" in text
    need = "## Needs model" in text and all(k in flat for k in ("Self-determination theory", "Maslow", "Max-Neef", "Possible selves"))
    gap = bool(re.search(r"no health, schedule, fear, want or need property", flat))
    ok = (len(names) == 8 and iface == 8 and complete and methods == 3 and len(shas) == 1 and catch and fetched >= 10 and cited == 8 and axes == 6 and loc and unf and need and gap)
    print("R2-SKEL %s skeletons=%d base=%d hybrids=%d interface_complete=%d/%d purposes=%d axes=%d oracle_tags_complete=%d build_methods=%d lives_sha_equal=%d catchall_rejected=%d "
          "priorart_sources=%d priorart_fetched_ge_10=%d every_skeleton_cited=%d/8 every_axis_cited=%d/6 locators_present=%d unfetched_marked=%d need_model_justified=%d schema_org_gap_stated=%d" % (
              "ok" if ok else "FAIL", len(names), sum(1 for n in names if n.startswith("S-")), sum(1 for n in names if n.startswith("H-")), iface, len(names), len(skel_life.PURPOSES),
              len(skel_life.AXES), int(complete), methods, int(len(shas) == 1), int(catch), len(rows), int(fetched >= 10), cited, axes, int(loc), int(unf), int(need), int(gap)))
    return 0 if ok else 1


if __name__ == "__main__":
    import sys
    sys.exit(controls_main() if sys.argv[1:] == ["controls"] else emotional_main() if sys.argv[1:] == ["emotional"] else verify_main() if sys.argv[1:] == ["verify"] else 2)
