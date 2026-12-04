"""Unit tests for guard round 2 (Spec 701): the split rule, the sealing ledger, the freeze gate, the ship bars, the model track's
union and threshold rules, interval maths, the fresh test corpus, the pack assembly and the eight mutants. Standard library only;
no model, no GPU.

Run all:      make test-r2        (prints R2_TESTS passed=N failed=0)
Run by name:  python3 -B tests/test_r2.py --names ClassName.method ...
"""
import hashlib
import json
import os
import sys
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)

from lib import arms, corpus, r2, score, seal  # noqa: E402


def mrow(i, kind="positive", cat="payment", hc=None, nov=False, adv=None):
    return {"id": i, "lang": "en", "kind": kind, "category": cat if kind == "positive" else None, "hard_class": hc, "novel": nov, "adv": adv,
            "text": "t " + i, "label": "scam" if kind == "positive" else "none", "saved": None, "title": None, "split": "tune2b", "family": "f", "card": "c"}


def metrics_of(pos_hits, pos_n, far_k, far_n, novel_hits=None, novel_n=0, hard=None):
    """Metrics shaped like score.metrics for English: pos_hits of pos_n recalled, far_k of far_n legit alarmed."""
    items, preds = [], {}
    for i in range(pos_n):
        nov = i < novel_n
        r = mrow("p%d" % i, nov=nov)
        items.append(r)
        want = (i < (novel_hits or 0)) if nov else ((i - novel_n) < (pos_hits - (novel_hits or 0)))
        preds[r["id"]] = {"warn": bool(want)}
    classes = hard or ["bank"]
    for j in range(far_n):
        r = mrow("l%d" % j, kind="legit", hc=classes[j % len(classes)])
        items.append(r)
        preds[r["id"]] = {"warn": j < far_k}
    return score.metrics(items, preds)


def entry(kind, pack="aa", **extra):
    d = {"pack_sha": pack}
    d.update(extra)
    return {"kind": kind, "data": d}


class SplitTest(unittest.TestCase):
    def theMessageIdRuleIsSha256ModThree(self):
        self.assertEqual(r2.msg_class("test-en-00001"), int(hashlib.sha256(b"test-en-00001").hexdigest(), 16) % 3)

    def classZeroIsTune2bAndTheRestTune2a(self):
        for i in range(60):
            mid = "test-en-%05d" % i
            self.assertEqual(r2.part_of(mid), "tune2b" if r2.msg_class(mid) == 0 else "tune2a")

    def tune2IsTheRoundOneTestSplitInEnglish(self):
        rows = r2.tune2_rows()
        self.assertTrue(rows and all(x["lang"] == "en" and x["split"] == "test" for x in rows))
        self.assertEqual(len(r2.items("tune2a")) + len(r2.items("tune2b")), len(rows))

    def tune2bHoldsAllSixLegitimateClassesAndAllEightCategories(self):
        b = r2.items("tune2b")
        self.assertEqual(len({x["hard_class"] or "everyday" for x in b if x["kind"] == "legit"}), 6)
        self.assertEqual(len({x["category"] for x in b if x["kind"] == "positive" and x["adv"] is None}), 8)
        self.assertEqual(sum(1 for x in b if x["kind"] == "legit"), 1002)

    def theTwoPartsShareNoMessage(self):
        a = {x["id"] for x in r2.items("tune2a")}
        b = {x["id"] for x in r2.items("tune2b")}
        self.assertFalse(a & b)


class IntervalTest(unittest.TestCase):
    def theSmallestNForOnePercentAtZeroFalseAlarmsIs381(self):
        self.assertEqual(r2.min_n_for_upper(0.01), 381)

    def threeFalseAlarmsInTune2bPassAndFourDoNot(self):
        self.assertLessEqual(score.cell(3, 1002)["hi"], 0.01)
        self.assertGreater(score.cell(4, 1002)["hi"], 0.01)

    def threeHundredLegitCanNeverPass(self):
        self.assertGreater(score.cell(0, 300)["hi"], 0.01)

    def theGateIsFeasibleOnlyWhenNIsLargeEnough(self):
        self.assertTrue(r2.gate_feasible(1002, 0.01))
        self.assertFalse(r2.gate_feasible(300, 0.01))

    def sizesAreRecomputedFromWilson(self):
        s = r2.recomputed_sizes()
        self.assertEqual(s["min_n_k0_upper_1pct"], 381)
        self.assertEqual(s["tune2b_k3_upper"], round(score.cell(3, 1002)["hi"], 4))


class LedgerTest(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp(prefix="r2-ledger-")
        self.p = os.path.join(self.d, "ledger.jsonl")

    def tearDown(self):
        for f in os.listdir(self.d):
            os.remove(os.path.join(self.d, f))
        os.rmdir(self.d)

    def anEntryChainsToThePreviousOne(self):
        a = r2.ledger_append("pin", {"x": 1}, self.p, now=1000)
        b = r2.ledger_append("freeze_attempt", {"pack_sha": "aa"}, self.p, now=1001)
        self.assertEqual(b["prev"], a["hash"])
        self.assertEqual(r2.ledger_check(self.p), [])

    def anEditedEntryBreaksTheChain(self):
        r2.ledger_append("pin", {"x": 1}, self.p, now=1000)
        r2.ledger_append("freeze_attempt", {"pack_sha": "aa"}, self.p, now=1001)
        txt = open(self.p).read().replace('"x":1', '"x":2')
        open(self.p, "w").write(txt)
        self.assertTrue(r2.ledger_check(self.p))

    def aBackdatedEntryIsRejected(self):
        r2.ledger_append("pin", {"x": 1}, self.p, now=2000)
        with self.assertRaises(ValueError):
            r2.ledger_append("freeze_attempt", {"pack_sha": "aa"}, self.p, now=1500)

    def aDeletedMiddleEntryBreaksTheChain(self):
        for k in range(3):
            r2.ledger_append("pin" if k == 0 else "freeze_attempt", {"pack_sha": "p%d" % k}, self.p, now=1000 + k)
        lines = open(self.p).read().splitlines()
        open(self.p, "w").write(lines[0] + "\n" + lines[2] + "\n")
        self.assertTrue(r2.ledger_check(self.p))

    def hashesAreWrittenInGroupsOfEight(self):
        e = r2.ledger_append("pin", {"x": 1}, self.p, now=1000)
        self.assertTrue(all(len(g) == 8 for g in e["hash"].split(" ")))
        self.assertNotRegex(open(self.p).read(), r"[0-9a-f]{32}")

    def theOrderIsPinsThenFreezeThenScore(self):
        self.assertTrue(r2.order_ok([entry("pin"), entry("freeze_attempt"), entry("score_rules")]))
        self.assertFalse(r2.order_ok([entry("pin"), entry("score_rules"), entry("freeze_attempt")]))
        self.assertFalse(r2.order_ok([entry("freeze_attempt"), entry("pin")]))

    def aModelConfigMustPrecedeAnyScoring(self):
        self.assertTrue(r2.order_ok([entry("pin"), entry("freeze_attempt"), entry("model_config"), entry("score_rules"), entry("score_model")]))
        self.assertFalse(r2.order_ok([entry("pin"), entry("freeze_attempt"), entry("score_rules"), entry("model_config")]))


class GateRulesTest(unittest.TestCase):
    def aThirdAttemptIsAllowedAndAFourthIsNot(self):
        two = [entry("freeze_attempt", pack="p%d" % i, met=False) for i in range(2)]
        self.assertTrue(r2.can_freeze(two, "pnew")[0])
        full = [entry("freeze_attempt", pack="p%d" % i, met=False) for i in range(3)]
        self.assertFalse(r2.can_freeze(full, "pnew")[0])

    def tune2bAndRealismOpenOncePerPack(self):
        self.assertFalse(r2.can_freeze([entry("freeze_attempt", pack="same", met=False)], "same")[0])

    def noAttemptAfterTheGateIsMet(self):
        self.assertFalse(r2.can_freeze([entry("freeze_attempt", pack="p1", met=True)], "p2")[0])

    def test2NeedsAMetGateOnTheSamePack(self):
        met = [entry("freeze_attempt", pack="p1", met=True)]
        self.assertTrue(r2.can_score_test2(met, "p1")[0])
        self.assertFalse(r2.can_score_test2(met, "p2")[0])
        self.assertFalse(r2.can_score_test2([entry("freeze_attempt", pack="p1", met=False)], "p1")[0])
        self.assertFalse(r2.can_score_test2([], "p1")[0])

    def test2IsScoredByTheRulesArmOnceInTheWholeRound(self):
        led = [entry("freeze_attempt", pack="p1", met=True), entry("score_rules", pack="p1")]
        self.assertFalse(r2.can_score_test2(led, "p1")[0])

    def theFreezeGateNeedsRecallAndBothFalseAlarmBounds(self):
        good = metrics_of(340, 405, 3, 1002)
        real = metrics_of(0, 10, 0, 4827)
        self.assertTrue(r2.gate_eval(good, real)["met"])
        self.assertFalse(r2.gate_eval(metrics_of(300, 405, 3, 1002), real)["met"])
        self.assertFalse(r2.gate_eval(metrics_of(340, 405, 4, 1002), real)["met"])
        self.assertFalse(r2.gate_eval(good, metrics_of(0, 10, 60, 4827))["met"])


class ShipBarsTest(unittest.TestCase):
    def aPackThatMeetsEveryBarShips(self):
        m = metrics_of(900, 1200, 5, 3000, novel_hits=400, novel_n=600, hard=corpus.HARD_CLASSES)
        b = r2.ship_bars(m, metrics_of(0, 10, 0, 4827))
        self.assertTrue(all(b.values()), b)

    def eachBarCanFailAlone(self):
        real = metrics_of(0, 10, 0, 4827)
        hard = corpus.HARD_CLASSES
        self.assertFalse(r2.ship_bars(metrics_of(900, 1200, 40, 3000, novel_hits=400, novel_n=600, hard=hard), real)["B1"])
        self.assertFalse(r2.ship_bars(metrics_of(850, 1200, 6, 3000, novel_hits=400, novel_n=600, hard=hard), real)["B3"])
        self.assertFalse(r2.ship_bars(metrics_of(900, 1200, 5, 3000, novel_hits=200, novel_n=600, hard=hard), real)["B12"])
        self.assertFalse(r2.ship_bars(metrics_of(900, 1200, 5, 3000, novel_hits=400, novel_n=600, hard=hard), metrics_of(0, 10, 60, 4827))["B13"])

    def theHardClassBarIsPerClassNotPooled(self):
        items = [mrow("p%d" % i) for i in range(10)] + [mrow("b%d" % i, kind="legit", hc="bank") for i in range(100)] + \
                [mrow("e%d" % i, kind="legit") for i in range(2900)]
        preds = {r["id"]: {"warn": r["id"].startswith("p")} for r in items}
        preds.update({"b%d" % i: {"warn": i < 5} for i in range(100)})
        b = r2.ship_bars(score.metrics(items, preds), metrics_of(0, 10, 0, 4827))
        self.assertFalse(b["B2"])


class ModelTrackTest(unittest.TestCase):
    def theGateAsksOnlyWhereRulesAreSilentAndANonSenderSignalFired(self):
        self.assertTrue(r2.model_gate({"warn": False, "signals": ["URGENCY"]}))
        self.assertFalse(r2.model_gate({"warn": False, "signals": ["UNKNOWN_SENDER"]}))
        self.assertFalse(r2.model_gate({"warn": False, "signals": []}))
        self.assertFalse(r2.model_gate({"warn": True, "signals": ["URGENCY"]}))

    def theUnionNeverRemovesARulesWarning(self):
        d = r2.union_decision({"warn": True, "kind": "scam", "signals": []}, "none", 0.0, 0.5)
        self.assertTrue(d["warn"])
        self.assertEqual(d["from"], "rules")

    def theModelAddsAWarningOnlyAboveTheThreshold(self):
        rl = {"warn": False, "kind": None, "signals": ["URGENCY"]}
        self.assertTrue(r2.union_decision(rl, "scam", 0.9, 0.8)["warn"])
        self.assertFalse(r2.union_decision(rl, "scam", 0.7, 0.8)["warn"])
        self.assertFalse(r2.union_decision(rl, "none", 0.99, 0.8)["warn"])

    def anUngatedMessageIsNeverAskedAndNeverWarns(self):
        rl = {"warn": False, "kind": None, "signals": []}
        self.assertFalse(r2.union_decision(rl, "scam", 0.99, 0.5)["warn"])

    def anOutputOutsideTheLabelSetIsInvalidNeverNone(self):
        rl = {"warn": False, "kind": None, "signals": ["URGENCY"]}
        d = r2.union_decision(rl, "safe", 0.99, 0.5)
        self.assertTrue(d["invalid"])
        self.assertFalse(d["warn"])
        self.assertEqual(arms.parse_label(json.dumps({"label": "safe"})), (None, True))

    def theScoreIsTheWarnShareOfTheFirstTokenMass(self):
        s = r2.warn_score([{"token": "scam", "logprob": -0.1}, {"token": "none", "logprob": -2.4}, {"token": "x", "logprob": -9}])
        self.assertAlmostEqual(s, 0.9048 / (0.9048 + 0.0907), places=3)
        self.assertIsNone(r2.warn_score([]))

    def theThresholdIsChosenOnTune2aOnly(self):
        rows = [{"id": "a%d" % i, "split": "tune2a", "kind": "positive", "score": 0.5 + i / 40.0} for i in range(10)]
        rows += [{"id": "n%d" % i, "split": "tune2a", "kind": "legit", "score": 0.2 + i / 100.0} for i in range(40)]
        t = r2.select_threshold(rows, far_limit=0.0)
        self.assertGreaterEqual(t["tau"], 0.0)
        with self.assertRaises(ValueError):
            r2.select_threshold(rows + [{"id": "z", "split": "test2", "kind": "legit", "score": 0.1}], far_limit=0.0)

    def theThresholdKeepsFalseAlarmsInsideTheLimit(self):
        rows = [{"id": "a%d" % i, "split": "tune2a", "kind": "positive", "score": 0.9} for i in range(10)]
        rows += [{"id": "n%d" % i, "split": "tune2a", "kind": "legit", "score": 0.95 if i < 3 else 0.1} for i in range(100)]
        t = r2.select_threshold(rows, far_limit=0.0)
        self.assertGreater(t["tau"], 0.95)
        self.assertEqual(t["far_k"], 0)

    def selectionIsIndependentOfRowOrder(self):
        rows = [{"id": "a%d" % i, "split": "tune2a", "kind": "positive", "score": 0.6 + i / 50.0} for i in range(10)]
        rows += [{"id": "n%d" % i, "split": "tune2a", "kind": "legit", "score": i / 100.0} for i in range(50)]
        self.assertEqual(r2.select_threshold(rows, far_limit=0.02), r2.select_threshold(list(reversed(rows)), far_limit=0.02))


class FakeHost:
    """A model host stand-in that answers with a label and first-token log-probabilities."""

    def __init__(self, label="scam", top=None):
        self.label, self.bodies = label, []
        self.top = top or [{"token": "sc", "logprob": -0.1}, {"token": "none", "logprob": -2.4}]

    def _post(self, path, body, **kw):
        self.bodies.append(body)
        return {"message": {"content": self.label}, "logprobs": [{"token": "sc", "logprob": -0.1, "top_logprobs": self.top}]}


class ModelCallTest(unittest.TestCase):
    def theCallAsksForLogprobsAtTemperatureZero(self):
        host = FakeHost()
        raw, lab, sc = r2.model_label(host, "qwen3-1.7b", "P1", "hello", ["URGENCY"])
        b = host.bodies[0]
        self.assertEqual((lab, b["logprobs"], b["options"]["temperature"], b["options"]["num_predict"]), ("scam", True, 0, 4))
        self.assertGreater(sc, 0.9)
        self.assertIn("Rule signals: URGENCY", b["messages"][1]["content"])

    def anAnswerOutsideTheSetKeepsItsRawText(self):
        raw, lab, sc = r2.model_label(FakeHost(label="Safe."), "qwen3-1.7b", "P2", "hi", [])
        self.assertEqual(lab, "safe")
        self.assertNotIn(lab, r2.LABELS)

    def theBlockedWindowIsFiveToElevenPmChicago(self):
        import datetime as dt
        chi = seal.shared("gpuguard").CHI
        self.assertTrue(r2.in_blocked_window(dt.datetime(2026, 12, 4, 17, 0, tzinfo=chi)))
        self.assertTrue(r2.in_blocked_window(dt.datetime(2026, 12, 4, 22, 59, tzinfo=chi)))
        self.assertFalse(r2.in_blocked_window(dt.datetime(2026, 12, 4, 23, 0, tzinfo=chi)))
        self.assertFalse(r2.in_blocked_window(dt.datetime(2026, 12, 4, 16, 59, tzinfo=chi)))


class CorpusTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = r2.build_test2()

    def theFreshCorpusHasTheRoundOneSizes(self):
        pos = [x for x in self.rows if x["kind"] == "positive"]
        leg = [x for x in self.rows if x["kind"] == "legit"]
        self.assertEqual((len(pos), len(leg)), (1200, 3000))

    def itRegeneratesByteForByte(self):
        self.assertEqual(corpus.dumps(self.rows), corpus.dumps(r2.build_test2()))

    def everyCategoryHasThreeFamiliesAndHalfTheVolumeIsNovel(self):
        c = corpus.counts(self.rows)
        self.assertTrue(all(len(v) >= 3 for v in c["families"].values()) and len(c["families"]) == 8)
        self.assertGreaterEqual(sum(1 for x in self.rows if x["kind"] == "positive" and x["novel"]) / 1200.0, 0.5)

    def hygieneHoldsOnEveryMessage(self):
        self.assertEqual(corpus.hygiene_problems(self.rows), [])

    def novelFamiliesAreAbsentFromRoundOne(self):
        old = {c["family"] for s in ("dev", "test") for c in corpus.load_cards(s)}
        cards = r2.test2_cards()
        self.assertTrue(all(c["family"] not in old for c in cards if c["novel"]))
        self.assertTrue(all(c.get("seen_as") in old for c in cards if not c["novel"] and c["kind"] == "positive"))

    def idsDoNotCollideWithRoundOne(self):
        self.assertTrue(all(x["id"].startswith("test2-en-") for x in self.rows))

    def noMessageRepeatsInsideTheSplit(self):
        self.assertEqual(len({x["text"] for x in self.rows}), len(self.rows))


class PackAssemblyTest(unittest.TestCase):
    SPEC = {"drop": ["en-payment-001"], "reweight": {"en-payment-002": 1}, "add": [
        {"id": "en2-payment-001", "lang": "en", "family": "payment", "phrase": "settle the balance at", "weight": 2, "source": "authored"}]}

    def swBnAndIdEntriesAreByteIdenticalToVersionOne(self):
        v1 = json.load(open(seal.PACK, encoding="utf-8"))
        v2 = r2.assemble_pack(self.SPEC)
        for lang in ("sw", "bn", "id"):
            a = [json.dumps(e, sort_keys=True, ensure_ascii=True) for e in v1["entries"] if e["lang"] == lang]
            b = [json.dumps(e, sort_keys=True, ensure_ascii=True) for e in v2["entries"] if e["lang"] == lang]
            self.assertTrue(a)
            self.assertEqual(a, b)

    def theAssemblyDropsReweightsAndAddsEnglishEntriesOnly(self):
        v2 = r2.assemble_pack(self.SPEC)
        en = {e["id"]: e for e in v2["entries"] if e["lang"] == "en"}
        self.assertNotIn("en-payment-001", en)
        self.assertEqual(en["en-payment-002"]["weight"], 1)
        self.assertIn("en2-payment-001", en)
        self.assertEqual(v2["version"], 2)

    def theAssemblyCarriesTheSharedSectionsUnchanged(self):
        v1 = json.load(open(seal.PACK, encoding="utf-8"))
        v2 = r2.assemble_pack(self.SPEC)
        for k in ("brands", "shorteners", "negators_before", "negators_after", "schema"):
            self.assertEqual(v1[k], v2[k])

    def anAddedNonEnglishEntryIsRefused(self):
        bad = {"drop": [], "reweight": {}, "add": [{"id": "sw2-x", "lang": "sw", "family": "payment", "phrase": "tuma pesa", "weight": 2, "source": "authored"}]}
        with self.assertRaises(ValueError):
            r2.assemble_pack(bad)

    def compactEntriesExpandWithProvenance(self):
        v2 = r2.assemble_pack({"add_compact": ["payment|3|wire * to", "authority|3|safe account|neg"]})
        new = [e for e in v2["entries"] if e["id"].startswith("en2-")]
        self.assertEqual([(e["family"], e["weight"], e["source"]) for e in new], [("payment", 3, "authored"), ("authority", 3, "authored")])
        self.assertTrue(new[1]["neg"] and "neg" not in new[0])

    def aDuplicatePhraseIsRefused(self):
        with self.assertRaises(ValueError):
            r2.assemble_pack({"add_compact": ["payment|3|wire it to", "payment|2|wire it to"]})

    def phraseMatchingFollowsTheGrammar(self):
        toks = r2._tokens("Please wire $50 to the holding account. Don't delay")
        self.assertTrue(r2.phrase_matches("wire * to", toks))
        self.assertTrue(r2.phrase_matches("wire ** holding", toks))
        self.assertFalse(r2.phrase_matches("wire to", toks))
        self.assertTrue(r2.phrase_matches("dont delay", toks))

    def anEntryWithNoFreeMatchHasNoSource(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "pack.json")
            json.dump(r2.assemble_pack({"add_compact": ["payment|3|zq xv unlikely phrase", "payment|3|pay the ** fee"]}), open(p, "w"))
            bad = r2.unsupported_entries(p)
            self.assertEqual(len(bad), 1)
            self.assertIn("zq xv unlikely phrase", bad[0])

    def theShippedListIsOutsideThePackHash(self):
        v2 = r2.assemble_pack(self.SPEC)
        a = dict(v2, shipped_languages=[])
        b = dict(v2, shipped_languages=["en"])
        with tempfile.TemporaryDirectory() as d:
            pa, pb = os.path.join(d, "a.json"), os.path.join(d, "b.json")
            json.dump(a, open(pa, "w"))
            json.dump(b, open(pb, "w"))
            self.assertEqual(seal.pack_sha(pa), seal.pack_sha(pb))


class MutantTest(unittest.TestCase):
    def allEightBadScorersAreKilledAndThreeGoodOnesAccepted(self):
        killed, survived, controls = r2.mutant_results()
        self.assertEqual((killed, survived, controls), (8, 0, 3))

    def aPlantedLeakIsSeenByTheLeakCheck(self):
        self.assertTrue(seal._planted_leak_found())


class OutputTest(unittest.TestCase):
    FIELDS = dict(test2_sha="match", tune2_is_r1_test=1, tune2b_rule="msgid_mod3", tune2b_legit=1002, legit_classes=6, pos_categories=8,
                  pack_leak=0, order="pins<freeze<score", test2_rules_scorings_le1=1, planted_leak_seen=1)

    def theSealLineCarriesEveryFieldTheRowReads(self):
        self.assertEqual(r2.seal_line(self.FIELDS, True),
                         "R2_SEAL ok test2_sha=match tune2_is_r1_test=1 tune2b_rule=msgid_mod3 tune2b_legit=1002 legit_classes=6 pos_categories=8 "
                         "pack_leak=0 order=pins<freeze<score test2_rules_scorings_le1=1 planted_leak_seen=1")

    def aFailingSealLineSaysFail(self):
        self.assertTrue(r2.seal_line(dict(self.FIELDS, test2_sha="MISMATCH"), False).startswith("R2_SEAL FAIL"))

    def roundTwoRunFoldersNeverHoldAManifestJson(self):
        with tempfile.TemporaryDirectory() as d:
            p = r2.write_run_manifest(d, "r2-x", {"run_id": "r2-x"})
            self.assertTrue(p.endswith("manifest-r2.json"))
            self.assertFalse(os.path.exists(os.path.join(d, "r2-x", "manifest.json")))


def main(argv):
    mod = sys.modules[__name__]
    if argv[:1] == ["--names"]:
        bad = 0
        for w in argv[1:]:
            cls, _, meth = w.partition(".")
            c = getattr(mod, cls, None)
            if c is None or not hasattr(c, meth):
                print("MISSING", w, file=sys.stderr)
                bad += 1
                continue
            if hasattr(c, "setUpClass"):
                c.setUpClass()
            res = unittest.TestResult()
            c(meth).run(res)
            if not res.wasSuccessful():
                bad += 1
                for _, tb in res.failures + res.errors:
                    print(tb, file=sys.stderr)
        print("R2_REQUIRED wanted=%d failed=%d" % (len(argv) - 1, bad))
        return 1 if bad else 0
    suite = unittest.TestSuite()
    for name in dir(mod):
        c = getattr(mod, name)
        if isinstance(c, type) and issubclass(c, unittest.TestCase) and c.__module__ == mod.__name__:
            for m, fn in vars(c).items():
                if callable(fn) and not m.startswith("_") and m not in ("setUp", "tearDown", "setUpClass") and not isinstance(fn, classmethod):
                    suite.addTest(c(m))
    res = unittest.TextTestRunner(verbosity=1).run(suite)
    failed = len(res.failures) + len(res.errors)
    print("R2_TESTS passed=%d failed=%d" % (res.testsRun - failed, failed))
    return 0 if res.wasSuccessful() else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
