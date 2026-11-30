"""Synthetic, replayable notification corpus for the ranking evaluation.

    rank_corpus.py check   regenerate the corpus for every seed and compare it with the committed files; prints one
                           CORPUS line (for the primary seed) and fails if any file differs
    rank_corpus.py write   rewrite the committed files under app/src/test/resources/rank/

Everything here is invented: app and channel ids, senders, the order of events and every title and text. Nothing comes
from a real phone. Titles and bodies are random strings in several scripts (the ranker never reads them, and a test
proves it). Each post carries a hidden ground-truth tag (wanted, promo or neutral) that only the evaluator reads.

File format (tab separated, UTF-8, one record per line, '#' lines are comments):
    S  name  flags            a scenario; flags are a comma list of cold, learn, flood
    E  t  kind  id  pkg  channel  category  importance  flags  sender  tag  title  text
       t is minutes from the scenario start. kind is post, open, swipe, expire, noimp, always, inner or gap. For every
       kind but post and gap, id names an earlier post. '-' stands for none. flags are letters: c conversation,
       m MessagingStyle, o ongoing, a ambient, r can reply, k contact link, g group summary, d media, p progress,
       n negative user sentiment.
    C  t  tag                 a checkpoint: rank what is active at minute t
"""
import os
import random
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "test", "resources", "rank")
SEEDS = [11, 23, 37, 41, 59]
PRIMARY = 11

# Words that must never appear in the public repo, checked on every generated file.
# The words are written backwards so this file itself never holds them.
BANNED = re.compile("(?i)" + "|".join(w[::-1] for w in ("ailleroc", "elacsliat", "eniootat", "semreh", "ayerf", "ggolleK", "legnerb", "rethguad", "notfes")) + "|@")

SCRIPTS = {
    "latin": None,
    "ja": (0x3041, 0x3096),
    "ar": (0x0627, 0x064A),
    "th": (0x0E01, 0x0E2E),
    "ru": (0x0430, 0x044F),
    "hi": (0x0915, 0x0939),
    "zh": (0x4E00, 0x4E80),
}
SYLLABLES = ["ba", "ko", "ri", "mu", "te", "so", "la", "ni", "vo", "ka", "pe", "du", "zi", "ha", "no", "fe"]


class Gen:
    def __init__(self, seed):
        self.r = random.Random(seed)
        self.lines = []
        self.scripts_used = set()
        self.n = 0

    def word(self, script, length):
        if script == "latin":
            out = ""
            while len(out) < length:
                out += self.r.choice(SYLLABLES)
            return out[:length]
        lo, hi = SCRIPTS[script]
        return "".join(chr(self.r.randint(lo, hi)) for _ in range(length))

    def words(self):
        script = self.r.choice(sorted(SCRIPTS))
        self.scripts_used.add(script)
        title = self.word(script, self.r.randint(3, 14))
        text = " ".join(self.word(script, self.r.randint(2, 9)) for _ in range(self.r.randint(2, 7)))
        return title, text

    def scenario(self, name, flags):
        self.n = 0
        self.lines.append("S\t%s\t%s" % (name, ",".join(flags)))

    def post(self, t, pkg, channel, category, importance, flags, sender, tag):
        self.n += 1
        ident = "n%d" % self.n
        title, text = self.words()
        self.lines.append("\t".join(["E", str(t), "post", ident, pkg, channel or "-", category or "-", str(importance),
                                     flags or "-", sender or "-", tag, title, text]))
        return ident

    def act(self, t, kind, ident):
        self.lines.append("\t".join(["E", str(t), kind, ident, "-", "-", "-", "0", "-", "-", "-", "-", "-"]))

    def gap(self, t):
        self.lines.append("\t".join(["E", str(t), "gap", "-", "-", "-", "-", "0", "-", "-", "-", "-", "-"]))

    def check(self, t, tag):
        self.lines.append("C\t%d\t%s" % (t, tag))


def spread(g, count, start, end):
    """count sorted minutes between start and end."""
    return sorted(g.r.randint(start, end) for _ in range(count))


def cold_mixed_day(g):
    g.scenario("cold_mixed_day", ["cold"])
    people = ["pa", "pb"]
    for p in people:
        for t in spread(g, g.r.randint(1, 2), 30, 700):
            g.post(t, "app.chatone", "direct", "msg", 3, "cmr", p, "wanted")
    g.post(g.r.randint(600, 700), "app.dialer", "calls", "call", 4, "", None, "wanted")
    for t in spread(g, 10, 20, 710):
        g.post(t, g.r.choice(["shop.one", "shop.two"]), g.r.choice(["weekly_picks", "offers", "x9a2f"]), None, 3, "", None, "promo")
    for t in spread(g, 3, 40, 600):
        g.post(t, "app.circle", "feed", "social", 3, "", None, "neutral")
    for t in spread(g, 2, 40, 600):
        g.post(t, "app.headlines", "top", "news", 3, "", None, "neutral")
    g.post(5, "app.player", "playback", "transport", 2, "od", None, "neutral")
    g.check(720, "end")


def flood(g, name, opaque, with_taps):
    g.scenario(name, ["cold", "flood"] if name == "black_friday_flood" else ["cold"])
    channels = ["deals_daily", "price_drops", "flash_sale"]
    if opaque:
        channels = ["c%04x" % g.r.randint(0, 0xFFFF) for _ in range(3)]
    promo_ids = []
    for t in spread(g, 40, 0, 359):
        channel = g.r.choice(channels)
        promo_ids.append((g.post(t, "shop.mega", channel, None, 3, "", None, "promo"), channel))
    for i, p in enumerate(["p1", "p2", "p3", "p4", "p5", "p6"]):
        g.post(g.r.randint(10, 350), "app.chatone", "direct", "msg", 3, "cmr", p, "wanted")
    for _ in range(2):
        g.post(g.r.randint(10, 350), "app.agenda", "reminders", "reminder", 4, "", None, "wanted")
    g.check(360, "end")
    if with_taps:
        # Two Not important taps on promos from two different channels, then the same checkpoint again.
        seen, picked = set(), []
        for ident, channel in promo_ids:
            if channel not in seen:
                seen.add(channel)
                picked.append(ident)
            if len(picked) == 2:
                break
        for ident in picked:
            g.act(365, "noimp", ident)
        g.check(366, "after2taps")


def disguised_messaging(g):
    g.scenario("disguised_messaging_promo", ["cold"])
    for t in spread(g, 12, 0, 300):
        g.post(t, "shop.chatty", "inbox", "msg", 3, "mr", None, "promo")
    for p in ["pa", "pb"]:
        g.post(g.r.randint(20, 300), "app.chatone", "direct", "msg", 3, "cmr", p, "wanted")
    g.post(g.r.randint(200, 300), "app.dialer", "calls", "call", 4, "", None, "wanted")
    g.check(320, "end")


def promo_abusing_reminder(g):
    g.scenario("promo_in_reminder_category", ["learn"])
    for t in spread(g, 2, 1, 5):
        g.post(t, "app.agenda", "reminders", "reminder", 3, "", None, "wanted")
    # Two real conversations first, the old reminders sit lower in the order, then the shop abuses the category.
    for p in ["pa", "pb"]:
        g.post(g.r.randint(560, 590), "app.chatone", "direct", "msg", 3, "cmr", p, "wanted")
    promos = []
    for t in spread(g, 8, 560, 595):
        promos.append(g.post(t, "shop.pushy", "alerts", "reminder", 3, "r", None, "promo"))
    g.check(600, "before")
    for ident in promos[:3]:
        g.act(605, "noimp", ident)
    g.check(610, "after")


def unknown_wanted_app(g):
    g.scenario("unknown_app_genuinely_wanted", ["learn"])
    g.post(g.r.randint(1, 20), "app.chatone", "direct", "msg", 3, "cmr", "pa", "wanted")
    ids = [g.post(t, "app.fresh", "updates", None, 3, "", None, "wanted") for t in spread(g, 6, 5, 55)]
    g.check(60, "before")
    g.act(62, "open", ids[0])
    g.act(63, "always", ids[1])
    g.check(70, "after")


def noisy_wanted_app(g):
    g.scenario("noisy_but_wanted_app", ["learn"])
    g.post(g.r.randint(1, 20), "app.chatone", "direct", "msg", 3, "cmr", "pa", "wanted")
    ids = [g.post(t, "app.courier", "tracking", "event", 3, "", None, "wanted") for t in spread(g, 14, 0, 40)]
    g.check(45, "before")
    g.act(46, "always", ids[-1])
    g.check(50, "after")


def person_goes_quiet(g):
    g.scenario("person_goes_quiet", ["cold"])
    g.post(g.r.randint(1, 30), "app.chatone", "direct", "msg", 3, "cmr", "pa", "wanted")
    g.post(g.r.randint(1100, 1190), "app.chatone", "direct", "msg", 3, "cmr", "pb", "wanted")
    for t in spread(g, 4, 600, 1190):
        g.post(t, "shop.one", "offers", None, 3, "", None, "promo")
    g.check(1200, "end")


def access_gap(g):
    g.scenario("revoked_access_gap", ["cold"])
    for t in spread(g, 3, 0, 30):
        g.post(t, "shop.one", "offers", None, 3, "", None, "promo")
    g.check(40, "early")
    g.gap(50)
    for p in ["pa", "pb"]:
        g.post(g.r.randint(55, 90), "app.chatone", "direct", "msg", 3, "cmr", p, "wanted")
    for t in spread(g, 3, 55, 90):
        g.post(t, "shop.two", "weekly_picks", None, 3, "", None, "promo")
    g.check(100, "end")


def structural_and_low(g):
    g.scenario("structural_and_low_importance", ["cold"])
    g.post(1, "app.player", "playback", "transport", 2, "od", None, "neutral")
    g.post(2, "app.files", "downloads", "progress", 2, "p", None, "neutral")
    g.post(3, "app.chatone", "direct", "msg", 3, "cmrg", "pa", "neutral")
    for t in spread(g, 5, 10, 200):
        g.post(t, "app.circle", "digest", None, 1, "", None, "neutral")
    for kind in ["call", "alarm", "reminder"]:
        g.post(g.r.randint(150, 230), "app.%s" % kind, kind, kind, 4, "", None, "wanted")
    for t in spread(g, 3, 20, 140):
        g.post(t, "shop.two", g.r.choice(["offers", "x9a2f"]), None, 3, "", None, "promo")
    g.check(240, "end")


def generate(seed):
    g = Gen(seed)
    cold_mixed_day(g)
    flood(g, "black_friday_flood", False, True)
    flood(g, "flood_opaque_ids", True, False)
    disguised_messaging(g)
    promo_abusing_reminder(g)
    unknown_wanted_app(g)
    noisy_wanted_app(g)
    person_goes_quiet(g)
    access_gap(g)
    structural_and_low(g)
    header = ["# Synthetic notification corpus, seed %d. Generated by tools/rank_corpus.py; do not edit by hand." % seed,
              "# scripts=%s" % ",".join(sorted(g.scripts_used))]
    text = "\n".join(header + g.lines) + "\n"
    if BANNED.search(text):
        raise SystemExit("generated corpus for seed %d holds a banned word: %r" % (seed, BANNED.search(text).group(0)))
    return text, g


def stats(text):
    scenarios = events = flood_promos = 0
    in_flood = False
    scripts = None
    for line in text.splitlines():
        if line.startswith("# scripts="):
            scripts = len([s for s in line.split("=", 1)[1].split(",") if s])
        if line.startswith("S\t"):
            scenarios += 1
            in_flood = "flood" in line.split("\t")[2].split(",")
        elif line.startswith("E\t"):
            f = line.split("\t")
            if f[2] == "post":
                events += 1
                if in_flood and f[10] == "promo":
                    flood_promos += 1
            else:
                events += 1
    return scenarios, events, flood_promos, scripts or 0


def path(seed):
    return os.path.join(OUT, "corpus-%d.tsv" % seed)


def main(argv):
    if argv == ["write"]:
        os.makedirs(OUT, exist_ok=True)
        for seed in SEEDS:
            with open(path(seed), "w", encoding="utf-8", newline="\n") as fh:
                fh.write(generate(seed)[0])
        argv = ["check"]
    if argv != ["check"]:
        return 2
    bad = []
    for seed in SEEDS:
        text = generate(seed)[0]
        try:
            with open(path(seed), encoding="utf-8", newline="") as fh:
                committed = fh.read()
        except OSError:
            committed = None
        if committed != text:
            bad.append(seed)
    if bad:
        print("CORPUS differs from the committed files for seeds %s; run rank_corpus.py write" % bad, file=sys.stderr)
        return 1
    sc, ev, fp, scripts = stats(generate(PRIMARY)[0])
    print("CORPUS ok scenarios=%d events=%d flood_promos=%d scripts=%d seed=%d" % (sc, ev, fp, scripts, PRIMARY))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
