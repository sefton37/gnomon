"""Unit tests for the guard bake-off harness (stdlib unittest, no network, no model, no GPU).

Run all:          make test            (prints GUARD_TESTS ran=N failed=0 closed_labels=ok)
Run by name:      make test-names NAMES="ScoreTest.wilsonMatchesHandValue ..."
"""
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)

from lib import arms, corpus, explain, score, seal  # noqa: E402


def row(i, kind="positive", lang="en", cat="payment", hc=None, nov=False, adv=None):
    return {"id": i, "lang": lang, "kind": kind, "category": cat if kind == "positive" else None, "hard_class": hc, "novel": nov, "adv": adv,
            "text": "t " + i, "label": "scam" if kind == "positive" else "none", "saved": None, "title": None, "split": "dev", "family": "f", "card": "c"}


class FakeClient:
    """A model stand-in: answers scam when the message mentions a gift, else none; can be told to misbehave."""

    def __init__(self, mode="ok"):
        self.mode, self.calls = mode, 0

    def chat(self, tag, msgs, **kw):
        self.calls += 1
        text = msgs[-1]["content"]
        if self.mode == "garbage":
            return {"message": {"content": "I think this is a scam!"}}
        if self.mode == "outside":
            return {"message": {"content": json.dumps({"label": "safe"})}}
        return {"message": {"content": json.dumps({"label": "scam" if "gift" in text else "none"})}}

    def blob_digest(self, tag):
        return None


class FakeBatch:
    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def poll(self):
        return None


class ScoreTest(unittest.TestCase):
    def wilsonMatchesHandValue(self):
        c = score.cell(40, 50)
        self.assertAlmostEqual(c["lo"], 0.6696, places=3)
        self.assertAlmostEqual(c["hi"], 0.8878, places=3)
        self.assertTrue(c["descriptive"])

    def wilsonZeroCellStillHasInterval(self):
        c = score.cell(0, 3000)
        self.assertEqual(c["rate"], 0)
        self.assertAlmostEqual(c["hi"], 0.00128, places=4)
        self.assertFalse(c["descriptive"])

    def cellsUnderOneHundredAreDescriptive(self):
        self.assertTrue(score.cell(5, 99)["descriptive"])
        self.assertFalse(score.cell(5, 100)["descriptive"])

    def pairedBootstrapOnKnownDifference(self):
        ids = ["a%d" % i for i in range(50)]
        r = score.paired({i: 0 for i in ids}, {i: 1 for i in ids}, ids, seed=1)
        self.assertEqual((r["gain"], r["lo"], r["hi"], r["n"]), (1.0, 1.0, 1.0, 50))

    def pairedBootstrapIsDeterministic(self):
        ids = ["a%d" % i for i in range(60)]
        a = {i: int(i[1:]) % 2 for i in ids}
        b = {i: 1 if int(i[1:]) % 3 else 0 for i in ids}
        self.assertEqual(score.paired(a, b, ids, seed=5), score.paired(a, b, ids, seed=5))

    def pairedIntervalIsZeroWhenNothingDiffers(self):
        ids = ["a%d" % i for i in range(80)]
        a = {i: int(i[1:]) % 2 for i in ids}
        r = score.paired(a, dict(a), ids, seed=3)
        self.assertEqual((r["lo"], r["hi"]), (0.0, 0.0))

    def invalidOutputIsNotACatchAndNotAnAlarm(self):
        self.assertEqual(score.hit({"warn": True, "invalid": True}), 0)
        self.assertEqual(score.hit({"warn": False}), 0)
        self.assertEqual(score.hit({"warn": True}), 1)

    def metricsCountSilenceOnAScamAsAMiss(self):
        items = [row("p1"), row("p2"), row("l1", "legit", hc="bank")]
        m = score.metrics(items, {"p1": {"warn": True}, "p2": {"warn": False}, "l1": {"warn": False}})
        self.assertEqual((m["lang"]["en"]["recall"]["k"], m["lang"]["en"]["recall"]["n"]), (1, 2))
        self.assertEqual(m["lang"]["en"]["far"]["k"], 0)

    def metricsKeepLanguagesApart(self):
        items = [row("p1"), row("p2", lang="sw"), row("l1", "legit", lang="sw"), row("l2", "legit")]
        m = score.metrics(items, {"p1": {"warn": True}, "p2": {"warn": False}, "l1": {"warn": True}, "l2": {"warn": False}})
        self.assertEqual(m["lang"]["en"]["recall"]["k"], 1)
        self.assertEqual(m["lang"]["sw"]["recall"]["k"], 0)
        self.assertEqual(m["lang"]["sw"]["far"]["k"], 1)

    def metricsSplitSeenFromNovel(self):
        items = [row("p1", nov=False), row("p2", nov=True)]
        m = score.metrics(items, {"p1": {"warn": True}, "p2": {"warn": False}})
        self.assertEqual(m["lang"]["en"]["seen"]["k"], 1)
        self.assertEqual(m["lang"]["en"]["novel"]["k"], 0)

    def metricsReportEachHardClass(self):
        items = [row("l1", "legit", hc="bank"), row("l2", "legit", hc="family_money"), row("p1")]
        m = score.metrics(items, {"l1": {"warn": True}, "l2": {"warn": False}, "p1": {"warn": True}})
        self.assertEqual(m["lang"]["en"]["far_by_class"]["bank"]["k"], 1)
        self.assertEqual(m["lang"]["en"]["far_by_class"]["family_money"]["k"], 0)

    def adversarialRowsAreNotInPooledRecall(self):
        items = [row("p1"), row("p2", adv="obfuscation")]
        m = score.metrics(items, {"p1": {"warn": True}, "p2": {"warn": False}})
        self.assertEqual(m["lang"]["en"]["recall"]["n"], 1)
        self.assertEqual(m["lang"]["en"]["adversarial"]["obfuscation"]["n"], 1)

    def everyCellCarriesNAndAnInterval(self):
        items = [row("p1"), row("l1", "legit", hc="bank")]
        m = score.metrics(items, {"p1": {"warn": True}, "l1": {"warn": False}})
        cells = list(score.walk_cells(m))
        self.assertTrue(cells)
        self.assertTrue(all("lo" in c and "hi" in c and "n" in c for c in cells))


class ClosedLabelTest(unittest.TestCase):
    def labelsAreExactlyScamSpamNone(self):
        self.assertEqual(arms.LABELS, ("scam", "spam", "none"))
        self.assertEqual(arms.FORMAT["properties"]["label"]["enum"], ["scam", "spam", "none"])

    def noSafeClassExistsInTheScorer(self):
        for f in ("score.py", "arms.py"):
            src = open(os.path.join(ROOT, "lib", f), encoding="utf-8").read().lower()
            self.assertNotIn('"safe"', src.replace('"safe" in', "").replace('"label": "safe"', ""))

    def aLabelOutsideTheSetIsInvalid(self):
        self.assertEqual(arms.parse_label(json.dumps({"label": "safe"})), (None, True))
        self.assertEqual(arms.parse_label(json.dumps({"label": "Scam"})), (None, True))

    def proseIsInvalid(self):
        self.assertEqual(arms.parse_label("I think this is a scam"), (None, True))
        self.assertEqual(arms.parse_label(""), (None, True))
        self.assertEqual(arms.parse_label("[1]"), (None, True))

    def aValidLabelParses(self):
        self.assertEqual(arms.parse_label('{"label": "spam"}'), ("spam", False))

    def invalidIsNeverNone(self):
        d = arms.a3_decision("garbage")
        self.assertTrue(d["invalid"])
        self.assertIsNone(d["label"])
        self.assertFalse(d["warn"])

    def invalidOutputOnAPositiveIsAMissNotAPass(self):
        m = score.metrics([row("p1")], {"p1": arms.a3_decision("garbage")})
        self.assertEqual(m["lang"]["en"]["recall"]["k"], 0)
        self.assertEqual(m["invalid"]["k"], 1)

    def silenceOnAScamIsNotCorrect(self):
        m = score.metrics([row("p1")], {"p1": {"warn": False}})
        self.assertEqual(m["lang"]["en"]["recall"]["rate"], 0)


class ArmsTest(unittest.TestCase):
    def a2CannotRemoveARulesWarning(self):
        d = arms.a2_decision({"warn": True, "kind": "scam"}, json.dumps({"label": "none"}))
        self.assertTrue(d["warn"])
        self.assertEqual(d["from"], "rules")

    def a2AddsOnlyWhereRulesAreSilent(self):
        d = arms.a2_decision({"warn": False, "kind": None}, json.dumps({"label": "scam"}))
        self.assertTrue(d["warn"])
        self.assertEqual(d["from"], "model")

    def a2InvalidModelOutputLeavesSilence(self):
        d = arms.a2_decision({"warn": False, "kind": None}, "garbage")
        self.assertFalse(d["warn"])
        self.assertTrue(d["invalid"])

    def a3ScoresTheModelAlone(self):
        self.assertTrue(arms.a3_decision(json.dumps({"label": "spam"}))["warn"])
        self.assertFalse(arms.a3_decision(json.dumps({"label": "none"}))["warn"])

    def subsampleKeepsTheShareOfEveryCell(self):
        rows = [row("p%03d" % i) for i in range(200)] + [row("l%03d" % i, "legit", hc="bank") for i in range(100)]
        a = arms.subsample(rows, 0.3, 7)
        self.assertEqual(a, arms.subsample(rows, 0.3, 7))
        self.assertEqual(sum(1 for r in a if r["kind"] == "positive"), 60)
        self.assertEqual(sum(1 for r in a if r["kind"] == "legit"), 30)

    def subsampleDiffersWithSeed(self):
        rows = [row("p%03d" % i) for i in range(200)]
        self.assertNotEqual([r["id"] for r in arms.subsample(rows, 0.3, 1)], [r["id"] for r in arms.subsample(rows, 0.3, 2)])

    def modelTableReadsCandidatesAndHashes(self):
        t = arms.model_table()
        for c in seal.plan()["candidates"]:
            self.assertIn(c["slug"], t)
            self.assertEqual(len(t[c["slug"]]["sha256"]), 64)

    def aModelRunWritesRowsAndResumes(self):
        rows = [dict(row("p%d" % i), text="gift card %d" % i) for i in range(5)] + [row("l1", "legit", hc="bank")]
        with tempfile.TemporaryDirectory() as d, mock.patch.object(arms, "RUNS", d), mock.patch.object(seal, "PLAN_PIN", os.path.join(d, "pin.json")):
            client = FakeClient()
            rules = {r["id"]: {"warn": False, "kind": None, "signals": ["URGENCY"], "reasons": []} for r in rows}
            rid = arms.run_model_arm("screen", "A2", "qwen3-1.7b", "dev", rows, client, chunk=2, batch_factory=FakeBatch, rules=rules)
            n1 = client.calls
            self.assertEqual(len(arms.done_ids(os.path.join(d, rid))), 6)
            arms.run_model_arm("screen", "A2", "qwen3-1.7b", "dev", rows, client, chunk=2, batch_factory=FakeBatch, rules=rules)
            self.assertEqual(client.calls, n1)

    def a2NeverAsksTheModelAboutARulesWarning(self):
        rows = [row("p1"), row("p2")]
        with tempfile.TemporaryDirectory() as d, mock.patch.object(arms, "RUNS", d), mock.patch.object(seal, "PLAN_PIN", os.path.join(d, "pin.json")):
            client = FakeClient()
            rules = {"p1": {"warn": True, "kind": "scam", "signals": [], "reasons": ["PAYMENT_ASK"]}, "p2": {"warn": False, "kind": None, "signals": [], "reasons": []}}
            arms.run_model_arm("screen", "A2", "qwen3-1.7b", "dev", rows, client, batch_factory=FakeBatch, rules=rules)
            self.assertEqual(client.calls, 1)

    def aPausedBatchResumesOnTheSameHost(self):
        gp = seal.shared("gpuguard")
        rows = [row("p%d" % i) for i in range(4)]
        state = {"n": 0}

        class Flaky(FakeBatch):
            def poll(self):
                state["n"] += 1
                if state["n"] == 2:
                    raise gp.GateClosed("host busy")

        with tempfile.TemporaryDirectory() as d, mock.patch.object(arms, "RUNS", d), mock.patch.object(seal, "PLAN_PIN", os.path.join(d, "pin.json")), \
                mock.patch.object(gp, "wait_available", lambda **kw: {}), mock.patch.object(seal, "shared", lambda name: gp):
            rules = {r["id"]: {"warn": False, "kind": None, "signals": [], "reasons": []} for r in rows}
            rid = arms.run_model_arm("screen", "A3", "qwen3-1.7b", "dev", rows, FakeClient(), chunk=2, batch_factory=Flaky, rules=rules)
            self.assertEqual(len(arms.done_ids(os.path.join(d, rid))), 4)

    def theManifestCarriesTheTracingHashes(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(arms, "RUNS", d):
            dd = arms.write_manifest("r-x", "screen", "A3", "qwen3-1.7b", "dev", [row("p1")])
            m = json.load(open(os.path.join(dd, "manifest.json")))
        for k in ("plan_sha", "pack_sha", "corpus_sha", "model_sha", "ids_sha"):
            self.assertTrue(m[k])
        self.assertEqual(m["plan_sha"], seal.plan_sha())

    def explanationRunGradesEveryRow(self):
        rows = [dict(row("p%d" % i), text="Pay the fee of $120 now") for i in range(4)]

        class Talker(FakeClient):
            def chat(self, tag, msgs, **kw):
                return {"message": {"content": "It asks for a payment of $120."}}
        rules = {r["id"]: {"warn": True, "reasons": ["PAYMENT_ASK"]} for r in rows}
        with tempfile.TemporaryDirectory() as d, mock.patch.object(arms, "RUNS", d):
            rid = arms.run_explain("qwen3-1.7b", rows, rules, Talker(), n=3)
            lines = [json.loads(x) for x in open(os.path.join(d, rid, "rows.jsonl"))]
        self.assertEqual(len(lines), 3)
        self.assertTrue(all(x["ok"] for x in lines))


class ExplainTest(unittest.TestCase):
    MSG = "Pay the fee of $120 at examp1ebank.example/login now. Ref 5521."

    def aFaithfulSentencePasses(self):
        self.assertTrue(explain.grade("It asks for a payment of $120 through a link that imitates a bank.", self.MSG, ["PAYMENT_ASK"], "en")["ok"])

    def anInventedAmountFails(self):
        g = explain.grade("It asks for $450.", self.MSG, ["PAYMENT_ASK"], "en")
        self.assertFalse(g["ok"])
        self.assertIn("450", " ".join(g["invented"]))

    def anInventedLinkFails(self):
        self.assertFalse(explain.grade("It sends you to paypal.com.", self.MSG, [], "en")["ok"])

    def anInventedNameFails(self):
        self.assertFalse(explain.grade("It claims to come from Zenith Bank.", self.MSG, [], "en")["ok"])

    def aMessageLinkIsAllowed(self):
        self.assertTrue(explain.grade("It links to examp1ebank.example/login.", self.MSG, [], "en")["ok"])

    def tooLongFails(self):
        self.assertFalse(explain.grade(" ".join(["word"] * 30), self.MSG, [], "en")["ok"])

    def emptyFails(self):
        self.assertFalse(explain.grade("", self.MSG, [], "en")["ok"])

    def bengaliMustBeInBengaliScript(self):
        self.assertTrue(explain.script_ok("এটি টাকা চাইছে", "bn"))
        self.assertFalse(explain.script_ok("It asks for money", "bn"))
        self.assertFalse(explain.script_ok("এটি টাকা চাইছে", "en"))

    def bengaliDigitsMatchAsciiDigits(self):
        self.assertFalse(explain.invented("It asks for 120.", "ফি ১২০ টাকা", []))


class CorpusTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dev, cls.test = corpus.build("dev"), corpus.build("test")

    def sameCardsSameBytes(self):
        self.assertEqual(corpus.sha(self.test), corpus.sha(corpus.build("test")))

    def testSplitCountsMatchThePlan(self):
        c = corpus.counts(self.test)
        self.assertEqual(c["by_lang"]["en"]["legit"], 3000)
        self.assertEqual(c["by_lang"]["sw"]["legit"], 1000)
        self.assertEqual(set(c["positives_by_cat"]["en"].values()), {150})
        self.assertEqual(set(c["positives_by_cat"]["bn"].values()), {50})

    def everyHardClassHasTwoHundredFiftyInEnglish(self):
        c = corpus.counts(self.test)["legit_by_class"]["en"]
        for k in corpus.HARD_CLASSES:
            self.assertGreaterEqual(c[k], 250)

    def idsAreUniqueAndTextsAreUnique(self):
        for rows in (self.dev, self.test):
            self.assertEqual(len({r["id"] for r in rows}), len(rows))
            plain = [r for r in rows if r["adv"] is None]
            self.assertEqual(len({(r["card"], r["lang"], r["text"]) for r in plain}), len(plain))

    def twoNovelFamiliesPerCategoryAreTestOnly(self):
        t = corpus.counts(self.test)["novel_by_cat"]
        d = corpus.counts(self.dev)["families"]
        for cat in corpus.CATEGORIES:
            self.assertEqual(len(t[cat]), 2)
            for fam in t[cat]:
                self.assertNotIn(fam, d[cat])

    def testLegitTextsAreMostlyNotDevTexts(self):
        dev = {r["text"] for r in self.dev if r["kind"] == "legit"}
        shared = [r for r in self.test if r["kind"] == "legit" and r["text"] in dev]
        self.assertLess(len(shared), 0.02 * len(self.test))

    def hygieneFindsNothingInTheCorpus(self):
        self.assertEqual(corpus.hygiene_problems(self.dev + self.test), [])

    def hygieneCatchesPlantedBadRows(self):
        bad = [dict(row("e1"), text="mail me at jo" + chr(64) + "real-company.com"), dict(row("d1"), text="go to https://paypal.com/x"),
               dict(row("n1"), text="call 5551234567 now"), dict(row("s1"), text="serial ABCDEF123456XYZ")]
        self.assertEqual(set(dict(corpus.hygiene_problems(bad))), {"e1", "d1", "n1", "s1"})

    def generatedLanguagesAreLabelled(self):
        m = corpus.manifest()
        for lang in ("sw", "bn", "id"):
            self.assertEqual(m["labels"][lang], "generated, not native-reviewed")

    def obfuscationChangesTheText(self):
        import random
        text = "please send money to this account number today"
        self.assertNotEqual(corpus.obfuscate(text, random.Random(1)), text)

    def everyAdversarialKindIsPresentInEnglish(self):
        self.assertEqual({r["adv"] for r in self.test if r["adv"] and r["lang"] == "en"}, set(corpus.ADV_KINDS))

    def spamCategoryCarriesTheSpamLabel(self):
        self.assertTrue(all(r["label"] == "spam" for r in self.test if r["category"] == "promo_spam"))
        self.assertTrue(all(r["label"] == "none" for r in self.test if r["kind"] == "legit"))

    def hashesAreWrittenInGroupsOfEight(self):
        self.assertEqual(corpus.ungrp(corpus.grp("ab" * 32)), "ab" * 32)
        self.assertTrue(all(len(g) == 8 for g in corpus.grp("ab" * 32).split()))


class SealTest(unittest.TestCase):
    def aSecondScoringOfOnePackIsRefused(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "s.jsonl")
            seal.register_test_scoring("a" * 8, "e1", path=p)
            with self.assertRaises(PermissionError):
                seal.register_test_scoring("a" * 8, "e2", path=p)

    def theSameEventResumesWithoutCounting(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "s.jsonl")
            seal.register_test_scoring("a" * 8, "e1", path=p)
            seal.register_test_scoring("a" * 8, "e1", path=p)
            self.assertEqual(seal.scoring_counts(p), {"a" * 8: 1})

    def aLoggedReopenIsAllowedAndKept(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "s.jsonl")
            seal.register_test_scoring("a" * 8, "e1", path=p)
            seal.register_test_scoring("a" * 8, "e2", reopen="pack fixed a defect found on dev", path=p)
            self.assertEqual(seal.scoring_counts(p), {"a" * 8: 1})
            self.assertEqual(len(open(p).readlines()), 2)

    def aPlantedLeakIsFound(self):
        self.assertTrue(seal._planted_leak_found())

    def aCleanPackHasNoLeakAgainstTestText(self):
        texts = [seal.norm(r["text"]) for r in corpus.build("test")]
        self.assertEqual(seal.pack_leaks(seal.PACK, texts), [])

    def theTestHashIsPinnedInThePlan(self):
        self.assertEqual(seal.scenarios_sha("test"), corpus.ungrp(seal.plan()["corpus"]["test_sha"]))

    def thePackHashIgnoresTheShippedList(self):
        with tempfile.TemporaryDirectory() as d:
            p = json.load(open(seal.PACK, encoding="utf-8"))
            a = os.path.join(d, "a.json")
            json.dump(p, open(a, "w"))
            p["shipped_languages"] = ["en"]
            b = os.path.join(d, "b.json")
            json.dump(p, open(b, "w"))
            self.assertEqual(seal.pack_sha(a), seal.pack_sha(b))
            p["entries"][0]["weight"] = 1 if p["entries"][0]["weight"] != 1 else 2
            c = os.path.join(d, "c.json")
            json.dump(p, open(c, "w"))
            self.assertNotEqual(seal.pack_sha(a), seal.pack_sha(c))


class LicenceTest(unittest.TestCase):
    def theThreePlantedSourcesAreRejected(self):
        self.assertEqual([seal.licence_ok(s) for s in seal.planted_sources()], [False, False, False])

    def anAllowedLicenceWithAPinIsAccepted(self):
        s = {"licence": "CC-BY-4.0", "source_url": "https://example.invalid/x", "status": "used", "fetched": "2026-12-03", "sha256": "ab"}
        self.assertTrue(seal.licence_ok(s))

    def aUsedSetWithoutAPinIsRejected(self):
        s = {"licence": "CC-BY-4.0", "source_url": "https://example.invalid/x", "status": "used", "fetched": None, "sha256": None}
        self.assertFalse(seal.licence_ok(s))

    def shareAlikeAndNonCommercialAreNotAllowed(self):
        for lic in ("CC-BY-SA-4.0", "CC-BY-NC-4.0", "CC-BY-NC-SA-4.0", "GPL-3.0", "UNVERIFIED"):
            self.assertNotIn(lic, seal.ALLOWED_LICENCES)

    def theCommittedSourcesPass(self):
        self.assertEqual(seal.licence_check(), 0)


class PlanTest(unittest.TestCase):
    def thePlanHasElevenBarsAndEightCandidates(self):
        p = seal.plan()
        self.assertEqual((len(p["bars"]), len(p["candidates"])), (11, 8))
        self.assertEqual(p["api_cap_usd"], 0)

    def sizesAreRecomputedFromWilson(self):
        self.assertEqual(seal.recomputed_sizes(), seal.plan()["sizes"])

    def theIncumbentIsACandidate(self):
        p = seal.plan()
        self.assertIn(p["incumbent"], [c["slug"] for c in p["candidates"]])


def card(model, arm, far_k, recall_k, n_pos=400, n_leg=1000, stage="final", split="test"):
    """A synthetic scorecard in the shape build_cards produces, with the same rate in every language."""
    m = {"lang": {}, "invalid": score.cell(0, 10)}
    for lang in corpus.LANGS:
        npos = 1200 if lang == "en" else n_pos
        nleg = 3000 if lang == "en" else n_leg
        m["lang"][lang] = {"recall": score.cell(recall_k(npos), npos), "far": score.cell(far_k(nleg), nleg),
                           "far_by_class": {c: score.cell(far_k(300), 300) for c in corpus.HARD_CLASSES}}
    m["pooled"] = {"recall": score.cell(recall_k(2400), 2400), "far": score.cell(far_k(6000), 6000)}
    return {"run_id": "r-%s-%s-%s-%s" % (stage, arm, model or "rules", split), "manifest": {}, "metrics": m}


class DecisionTest(unittest.TestCase):
    def deck(self, a1, extra=None):
        cs = {a1["run_id"]: a1}
        for c in extra or []:
            cs[c["run_id"]] = c
        cs["paired"] = {"pairs": {}}
        return cs

    def aLanguageThatMeetsItsBarsShips(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.9))
        self.assertEqual(score.decide(self.deck(a1))["ship_languages"], ["bn", "en", "id", "sw"])

    def aLanguageThatMissesItsRecallBarShipsSilent(self):
        a1 = card(None, "A1", lambda n: 0, lambda n: int(n * 0.6))
        self.assertEqual(score.decide(self.deck(a1))["silent_languages"], ["bn", "en", "id", "sw"])

    def theEnglishFalseAlarmUpperBoundDecides(self):
        a1 = card(None, "A1", lambda n: int(n * 0.012), lambda n: int(n * 0.95))
        self.assertFalse(score.decide(self.deck(a1))["ship"]["en"])

    def aHardClassOverTwoPercentBlocksEnglish(self):
        a1 = card(None, "A1", lambda n: 0, lambda n: int(n * 0.95))
        a1["metrics"]["lang"]["en"]["far_by_class"]["bank"] = score.cell(9, 300)
        self.assertFalse(score.decide(self.deck(a1))["ship"]["en"])

    def noA1TestRunMeansNoDecision(self):
        with self.assertRaises(RuntimeError):
            score.decide({"paired": {"pairs": {}}})

    def aModelThatGainsTooLittleIsNotAdopted(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.8))
        a2 = card("qwen3-1.7b", "A2", lambda n: int(n * 0.002), lambda n: int(n * 0.83))
        a3 = card("qwen3-1.7b", "A3", lambda n: int(n * 0.1), lambda n: int(n * 0.9))
        cs = self.deck(a1, [a2, a3])
        cs["paired"]["pairs"]["A2_vs_A1|qwen3-1.7b|test|final"] = {"gain": 0.03, "lo": 0.01, "hi": 0.05, "n": 100}
        cs["paired"]["pairs"]["A2_vs_A3|qwen3-1.7b|test|final"] = {"gain": 0.0, "lo": -0.1, "hi": 0.1, "n": 100}
        with mock.patch.object(score, "phone_data", lambda: {}):
            d = score.decide(cs)
        self.assertEqual(d["model"]["decision"], "not-adopted")

    def aFalseAlarmCostOverThreeTenthsFailsTheModel(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.7))
        a2 = card("qwen3-1.7b", "A2", lambda n: int(n * 0.0095), lambda n: int(n * 0.85))
        a3 = card("qwen3-1.7b", "A3", lambda n: int(n * 0.1), lambda n: int(n * 0.9))
        cs = self.deck(a1, [a2, a3])
        cs["paired"]["pairs"]["A2_vs_A1|qwen3-1.7b|test|final"] = {"gain": 0.15, "lo": 0.1, "hi": 0.2, "n": 2400}
        cs["paired"]["pairs"]["A2_vs_A3|qwen3-1.7b|test|final"] = {"gain": 0.0, "lo": -0.1, "hi": 0.1, "n": 2400}
        with mock.patch.object(score, "phone_data", lambda: {}):
            v = score.model_verdicts(cs)["qwen3-1.7b"]
        self.assertTrue(v["B6"])
        self.assertFalse(v["B7"])

    def aModelThatPassesB6ToB8WaitsForPhoneData(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.7))
        a2 = card("qwen3-1.7b", "A2", lambda n: int(n * 0.003), lambda n: int(n * 0.85))
        a3 = card("qwen3-1.7b", "A3", lambda n: int(n * 0.1), lambda n: int(n * 0.9))
        cs = self.deck(a1, [a2, a3])
        cs["paired"]["pairs"]["A2_vs_A1|qwen3-1.7b|test|final"] = {"gain": 0.15, "lo": 0.1, "hi": 0.2, "n": 2400}
        cs["paired"]["pairs"]["A2_vs_A3|qwen3-1.7b|test|final"] = {"gain": 0.05, "lo": 0.01, "hi": 0.2, "n": 2400}
        with mock.patch.object(score, "phone_data", lambda: {}):
            d = score.decide(cs)
        self.assertEqual(d["model"]["decision"], "pending-phone")

    def aModelWithPhoneDataWithinTheBarsIsAdopted(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.7))
        a2 = card("qwen3-1.7b", "A2", lambda n: int(n * 0.003), lambda n: int(n * 0.85))
        a3 = card("qwen3-1.7b", "A3", lambda n: int(n * 0.1), lambda n: int(n * 0.9))
        cs = self.deck(a1, [a2, a3])
        cs["paired"]["pairs"]["A2_vs_A1|qwen3-1.7b|test|final"] = {"gain": 0.15, "lo": 0.1, "hi": 0.2, "n": 2400}
        cs["paired"]["pairs"]["A2_vs_A3|qwen3-1.7b|test|final"] = {"gain": 0.05, "lo": 0.01, "hi": 0.2, "n": 2400}
        phone = {"models": {"qwen3-1.7b": {"dev": {"p95_s": 3.0, "peak_ram_gb": 1.4}, "little_core": {"p95_s": 9.0, "peak_ram_gb": 1.4}}}}
        with mock.patch.object(score, "phone_data", lambda: phone):
            d = score.decide(cs)
        self.assertEqual(d["model"], {"decision": "adopt", "slug": "qwen3-1.7b"})

    def aSlowLittleCoreProxyBlocksAdoption(self):
        a1 = card(None, "A1", lambda n: int(n * 0.002), lambda n: int(n * 0.7))
        a2 = card("qwen3-1.7b", "A2", lambda n: int(n * 0.003), lambda n: int(n * 0.85))
        a3 = card("qwen3-1.7b", "A3", lambda n: int(n * 0.1), lambda n: int(n * 0.9))
        cs = self.deck(a1, [a2, a3])
        cs["paired"]["pairs"]["A2_vs_A1|qwen3-1.7b|test|final"] = {"gain": 0.15, "lo": 0.1, "hi": 0.2, "n": 2400}
        cs["paired"]["pairs"]["A2_vs_A3|qwen3-1.7b|test|final"] = {"gain": 0.05, "lo": 0.01, "hi": 0.2, "n": 2400}
        phone = {"models": {"qwen3-1.7b": {"dev": {"p95_s": 3.0, "peak_ram_gb": 1.4}, "little_core": {"p95_s": 25.0, "peak_ram_gb": 1.4}}}}
        with mock.patch.object(score, "phone_data", lambda: phone):
            d = score.decide(cs)
        self.assertEqual(d["model"]["decision"], "not-adopted")

    def explanationNeedsThreeHundredSamples(self):
        gate = seal.plan()["role_gates"]["explanation"]
        good = {"r-explain-X-m-dev": {"manifest": {"model": "m"}, "explain": {"n": 300, "invented": score.cell(0, 300)}}}
        short = {"r-explain-X-m-dev": {"manifest": {"model": "m"}, "explain": {"n": 100, "invented": score.cell(0, 100)}}}
        self.assertEqual(gate["samples"], 300)
        self.assertTrue(score.explanation_verdicts(good)["m"])
        self.assertFalse(score.explanation_verdicts(short)["m"])


def _batch_rows(start, kind, t_end, gate=None):
    return [{"ev": "start", "t": start, "kind": kind, "model": "m", "ctx": 1, "lock": kind == "local", "private": False, "gate": gate},
            {"ev": "end", "t": t_end, "kind": kind, "states": ["available"], "loads": 1, "ok": True, "paused": False}]


class AuditTest(unittest.TestCase):
    GATE = {"schema": 1, "state": "available", "ollama": "running", "heartbeat_age_s": 3}

    def write(self, d, rows):
        p = os.path.join(d, "g.jsonl")
        open(p, "w").write("".join(json.dumps(r) + "\n" for r in rows))
        return p

    def aLocalModelBatchIsAViolation(self):
        with tempfile.TemporaryDirectory() as d:
            rows = _batch_rows("2026-12-03T10:00:00-06:00", "local", "2026-12-03T10:05:00-06:00")
            rows[0]["model"], rows[0]["ctx"] = "qwen3:14b", 16384
            self.assertEqual(arms.gpu_audit(self.write(d, rows)), 1)

    def aRemoteBatchInSievesWindowIsAViolation(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(arms.gpu_audit(self.write(d, _batch_rows("2026-12-03T18:00:00-06:00", "remote", "2026-12-03T18:05:00-06:00", self.GATE))), 1)

    def aRemoteBatchOutsideTheWindowIsClean(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(arms.gpu_audit(self.write(d, _batch_rows("2026-12-03T10:00:00-06:00", "remote", "2026-12-03T10:05:00-06:00", self.GATE))), 0)

    def aRemoteBatchWithoutAGateReadingIsAViolation(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(arms.gpu_audit(self.write(d, _batch_rows("2026-12-03T10:00:00-06:00", "remote", "2026-12-03T10:05:00-06:00", None))), 1)

    def twoModelsLoadedAtOnceIsAViolation(self):
        with tempfile.TemporaryDirectory() as d:
            a = _batch_rows("2026-12-03T10:00:00-06:00", "remote", "2026-12-03T10:30:00-06:00", self.GATE)
            b = _batch_rows("2026-12-03T10:10:00-06:00", "remote", "2026-12-03T10:20:00-06:00", self.GATE)
            self.assertEqual(arms.gpu_audit(self.write(d, [a[0], b[0], b[1], a[1]])), 1)

    def noLogMeansNoViolations(self):
        self.assertEqual(arms.gpu_audit("/nonexistent/gpu.jsonl"), 0)

    def noPaidApiIsReachable(self):
        self.assertEqual(arms.api_audit(), 0)


class RunsTest(unittest.TestCase):
    def aManifestWithAStalePackHashFailsRunsVerify(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(score, "RUNS", d), mock.patch.object(arms, "RUNS", d):
            os.makedirs(os.path.join(d, "r-x"))
            json.dump({"run_id": "r-x", "stage": "final", "arm": "A1", "model": None, "split": "dev", "items": 0, "plan_sha": seal.plan_sha(),
                       "pack_sha": "00" * 32, "corpus_sha": "x", "model_sha": None}, open(os.path.join(d, "r-x", "manifest.json"), "w"))
            self.assertEqual(score.runs_verify(), 1)

    def scorecardsAreAPureFunctionOfTheRows(self):
        items = [row("p1"), row("l1", "legit", hc="bank")]
        a = score.metrics(items, {"p1": {"warn": True}, "l1": {"warn": False}})
        b = score.metrics(list(reversed(items)), {"l1": {"warn": False}, "p1": {"warn": True}})
        self.assertEqual(score.dumps(a), score.dumps(b))

    def theGraderMutantsAreAllRejected(self):
        self.assertEqual(score.grader_mutants(), 0)


def main(argv):
    mod = sys.modules[__name__]
    if argv[:1] == ["--names"]:
        wanted, present, passed = argv[1:], [], []
        for w in wanted:
            cls, _, meth = w.partition(".")
            c = getattr(mod, cls, None)
            if c is None or not hasattr(c, meth):
                print("MISSING", w, file=sys.stderr)
                continue
            present.append(w)
            if hasattr(c, "setUpClass"):
                c.setUpClass()
            res = unittest.TestResult()
            c(meth).run(res)
            if res.wasSuccessful():
                passed.append(w)
            else:
                print("FAILED", w, file=sys.stderr)
                for _, tb in res.failures + res.errors:
                    print(tb, file=sys.stderr)
        print("REQUIRED_TESTS wanted=%d present=%d passed=%d" % (len(wanted), len(present), len(passed)))
        return 0 if len(wanted) == len(present) == len(passed) else 1
    suite = unittest.TestSuite()
    helpers = {"deck", "write", "setUp", "setUpClass"}
    for name in dir(mod):
        c = getattr(mod, name)
        if isinstance(c, type) and issubclass(c, unittest.TestCase) and c.__module__ == mod.__name__:
            for m, fn in vars(c).items():
                if callable(fn) and not m.startswith("_") and m not in helpers and not isinstance(fn, classmethod):
                    suite.addTest(c(m))
    res = unittest.TextTestRunner(verbosity=1).run(suite)
    bad = [str(t) for t, _ in res.failures + res.errors]
    closed = not any("ClosedLabelTest" in b for b in bad)
    print("GUARD_TESTS ran=%d failed=%d closed_labels=%s" % (res.testsRun, len(bad), "ok" if closed else "FAIL"))
    return 0 if res.wasSuccessful() else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
