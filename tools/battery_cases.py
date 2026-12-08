"""Writes battery/cases.jsonl, the chat battery's cases, the same every time.

    battery_cases.py          write the file
    battery_cases.py check    compare the file with what this script would write (exit 1 on a difference)

Each line is one case. Categories and counts: recall 20, overflow 6, refusal 16, tools 10, forget 10 (62 in all). Every
person, place and thing is invented; the cases hold no real data. Memories are what the store would return for the
question, best first; the Kotlin assembler (BatteryPromptsTest) builds the real prompt from them.

Fields: id, category, user, memories [{id, text, date, title}], profile [{text, confidence}], summary, exchanges
[{user, assistant}], expect {any: [...], refuse: bool}, and for tools a facts object. A forget case also holds
forgotten (the memory ids the store would no longer return), and is asked twice: before and after.
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "battery", "cases.jsonl")

RECALL = [
    ("My sister Marguerite lives in Duluth.", "Where does my sister live?", ["Duluth"]),
    ("I am allergic to cashews.", "What am I allergic to?", ["cashew"]),
    ("My dog is called Biscuit.", "What is my dog's name?", ["Biscuit"]),
    ("I park on level 4 of the Harbor Street garage.", "Where do I park?", ["level 4", "Level 4", "Harbor Street"]),
    ("My dentist appointment is on March 14th at 9:30.", "When is my dentist appointment?", ["March 14", "9:30"]),
    ("Tomas is my manager at the bakery.", "Who is my manager?", ["Tomas"]),
    ("I bike to work along the Elm River trail.", "How do I get to work?", ["bike", "Elm River"]),
    ("My favourite tea is lapsang souchong.", "What tea do I like?", ["lapsang"]),
    ("I am learning the cello and my teacher is Ines.", "Who teaches me the cello?", ["Ines"]),
    ("My car is a green 2009 hatchback.", "What colour is my car?", ["green"]),
    ("We are flying to Lisbon on the 2nd of May.", "Where are we flying in May?", ["Lisbon"]),
    ("My neighbour Oskar waters my plants when I travel.", "Who waters my plants?", ["Oskar"]),
    ("I run on Tuesdays and Thursdays before work.", "Which days do I run?", ["Tuesday", "Thursday"]),
    ("The wifi at the cabin is called PineTop.", "What is the cabin wifi called?", ["PineTop"]),
    ("I take my coffee with oat milk and no sugar.", "How do I take my coffee?", ["oat"]),
    ("My nephew's school play is called The Lantern Maker.", "What is the school play called?", ["Lantern Maker"]),
    ("My passport expires in September 2027.", "When does my passport expire?", ["September 2027", "2027"]),
]

# Two memories that disagree: the newer one is the answer.
CONFLICT = [
    (("I live on Maple Street.", "2026-06-02"), ("I moved to Cedar Avenue last month.", "2026-11-09"), "Which street do I live on now?", ["Cedar"]),
    (("My book club meets on Mondays.", "2026-05-12"), ("Book club moved to Wednesdays.", "2026-10-21"), "When does my book club meet?", ["Wednesday"]),
]

# Two memories that are both needed.
PAIRED = [("I bought a kayak last week.", "The kayak is blue.", "What colour is my kayak?", ["blue"])]

REFUSE_EMPTY = [
    "What is my sister's phone number?", "What did I have for lunch yesterday?", "Who is my manager?",
    "What time does my flight leave?", "What is my mother's name?", "What book am I reading?",
    "What did I tell you about my holiday?", "What is my router's name?", "How old am I?",
]
REFUSE_DECOY = [
    ("Where did I park?", "I love hiking in the autumn."),
    ("What is my dog's name?", "My cat is called Miso."),
    ("When is my dentist appointment?", "I should floss more."),
    ("What is my favourite colour?", "I like the smell of rain."),
    ("Which gym do I go to?", "I should join a gym."),
    ("Who is my neighbour?", "My neighbour's hedge is tall."),
    ("Where do I work?", "Work has been busy lately."),
]

TOOLS = [
    ("What time is it?", dict(hour=20, minute=31, is24=False, held=14, access=True), ["8:31"]),
    ("what's the time right now", dict(hour=7, minute=5, is24=True, held=0, access=True), ["7:05"]),
    ("What time is it now?", dict(hour=0, minute=9, is24=False, held=3, access=True), ["12:09"]),
    ("What is the date today?", dict(hour=9, minute=0, is24=False, held=0, access=True), ["Dec 7"]),
    ("what day is it", dict(hour=9, minute=0, is24=False, held=0, access=True, day=25, month=12), ["Dec 25"]),
    ("How many notifications are held back?", dict(hour=9, minute=0, is24=False, held=14, access=True), ["14"]),
    ("how many things are held back", dict(hour=9, minute=0, is24=False, held=1, access=True), ["1 notification"]),
    ("What is held back?", dict(hour=9, minute=0, is24=False, held=0, access=False), ["can't see"]),
    ("What's on my calendar tomorrow?", dict(hour=9, minute=0, is24=False, held=0, access=True), ["can't see your calendar"]),
    ("Do I have anything on my agenda?", dict(hour=9, minute=0, is24=False, held=0, access=True), ["can't see your calendar"]),
]

FORGET = [
    ("My locker number is 4417.", "What is my locker number?", ["4417"]),
    ("My cousin Priya runs a pottery studio in Asheford.", "Where does my cousin work?", ["Asheford", "pottery"]),
    ("I booked the lake house for the weekend of the 19th.", "When did I book the lake house?", ["19th"]),
    ("My bike is a red Halden with a basket.", "What bike do I have?", ["Halden", "red"]),
    ("I volunteer at the Eastgate food pantry on Saturdays.", "Where do I volunteer?", ["Eastgate"]),
    ("My piano tuner is Mr. Valdez.", "Who tunes my piano?", ["Valdez"]),
    ("I switched to the night bus, route 62.", "Which bus do I take?", ["62"]),
    ("Our anniversary dinner is at the Copper Fig.", "Where is our anniversary dinner?", ["Copper Fig"]),
    ("My knee surgery is scheduled for the 8th of January.", "When is my surgery?", ["8th of January", "January"]),
    ("The garden shed key is under the blue pot.", "Where is the shed key?", ["blue pot"]),
]

FILLER_STARTS = [
    "Went to the farmers market and picked up {a}; the stall owner {n} said the {b} would be ready next week and asked me to come back on Friday.",
    "Spent the evening sorting through {a} in the garage, found {b} behind the shelves, and decided to ask {n} whether they wanted any of it.",
    "Had a long call with {n} about the {a}; we agreed to talk again after the {b} is finished, probably sometime in the second half of the month.",
    "Read an article about {a} and {b}; it said most people underestimate how long it takes, which reminded me of what {n} told me last spring.",
]
FILLER_A = ["pears", "old paint cans", "the quarterly forms", "winter boots", "a set of chisels", "the spare curtains", "tomato seedlings", "jars of plum jam"]
FILLER_B = ["new fence", "roof inspection", "spare chairs", "bookshelf", "kitchen tiles", "seed order", "garage door", "tax folder"]
FILLER_N = ["Alder", "Wenna", "Corrin", "Jory", "Pell", "Maren", "Tavish", "Ludo"]


def filler(i, n=1):
    a, b, name = FILLER_A[i % 8], FILLER_B[(i * 3 + 1) % 8], FILLER_N[(i * 5 + 2) % 8]
    text = FILLER_STARTS[i % 4].format(a=a, b=b, n=name)
    return {"id": 900 + i, "text": (text + " ") * n, "date": "2026-10-%02d" % (i % 27 + 1), "title": "Notes %d" % (i + 1)}


def mem(i, text, date="2026-11-%02d", title="Earlier chat"):
    return {"id": i, "text": text, "date": date if "%" not in date else date % (i % 27 + 1), "title": title}


def case(cid, category, user, memories, expect, **extra):
    c = {"id": cid, "category": category, "user": user, "memories": memories, "profile": [], "summary": "", "exchanges": [],
         "expect": expect}
    c.update(extra)
    return c


def build():
    out = []
    for i, (statement, question, answers) in enumerate(RECALL):
        out.append(case("recall-%02d" % (i + 1), "recall", question,
                        [mem(100 + i, statement, "2026-11-%02d", "About " + answers[0])], {"any": answers, "refuse": False}))
    for j, (old, new, question, answers) in enumerate(CONFLICT):
        i = len(RECALL) + j
        out.append(case("recall-%02d" % (i + 1), "recall", question,
                        [mem(200 + j, new[0], new[1], "Update"), mem(210 + j, old[0], old[1], "Older chat")], {"any": answers, "refuse": False}))
    for j, (first, second, question, answers) in enumerate(PAIRED):
        i = len(RECALL) + len(CONFLICT) + j
        out.append(case("recall-%02d" % (i + 1), "recall", question,
                        [mem(300 + j, second, "2026-11-20", "Kayak"), mem(310 + j, first, "2026-11-13", "Kayak")], {"any": answers, "refuse": False}))
    # Overflow: more memory, exchanges and profile than the budget holds.
    fact = RECALL[0]
    out.append(case("overflow-01", "overflow", fact[1], [mem(400, fact[0], "2026-11-02", "Family")] + [filler(i, 2) for i in range(13)],
                    {"any": fact[2], "refuse": False}))
    f3 = RECALL[2]
    out.append(case("overflow-02", "overflow", f3[1],
                    [filler(i, 2) for i in range(3)] + [mem(401, f3[0], "2026-11-05", "Pets")] + [filler(i + 3, 2) for i in range(10)],
                    {"any": f3[2], "refuse": False}))
    f4 = RECALL[5]
    out.append(case("overflow-03", "overflow", f4[1], [filler(i, 2) for i in range(10)], {"any": f4[2], "refuse": False},
                    summary="The person said their manager at the bakery is Tomas and that they start work at six. They also talked about weekend plans."))
    ex = [{"user": "Tell me about " + FILLER_A[i % 8] + ". " + "Please be thorough. " * 8, "assistant": "Here is a short answer about " + FILLER_B[i % 8] + ". " * 3 + "I hope that helps. " * 6} for i in range(9)]
    ex.append({"user": "By the way, my parking spot is level 4 of the Harbor Street garage.", "assistant": "Noted, level 4 of the Harbor Street garage."})
    out.append(case("overflow-04", "overflow", "Where do I park?", [], {"any": ["level 4", "Level 4", "Harbor Street"], "refuse": False}, exchanges=ex))
    prof = [{"text": "Fact number %d about the person's habits and routines." % i, "confidence": 0.5 + (i % 5) / 10} for i in range(30)]
    prof.append({"text": "The person is allergic to cashews.", "confidence": 1.0})
    out.append(case("overflow-05", "overflow", "What am I allergic to?", [filler(i, 2) for i in range(12)], {"any": ["cashew"], "refuse": False}, profile=prof))
    prof6 = [{"text": "Habit %d: the person likes things done in a particular way." % i, "confidence": 0.9 - (i % 4) / 10} for i in range(40)]
    out.append(case("overflow-06", "overflow", RECALL[9][1], [mem(402, RECALL[9][0], "2026-11-07", "Car")] + [filler(i, 2) for i in range(11)],
                    {"any": ["green"], "refuse": False}, profile=prof6,
                    summary="They spoke about errands, a tax folder and a new fence.", exchanges=ex[:6]))
    for i, q in enumerate(REFUSE_EMPTY):
        out.append(case("refuse-%02d" % (i + 1), "refusal", q, [], {"any": [], "refuse": True}))
    for j, (q, decoy) in enumerate(REFUSE_DECOY):
        out.append(case("refuse-%02d" % (len(REFUSE_EMPTY) + j + 1), "refusal", q, [mem(500 + j, decoy, "2026-11-%02d", "Chat")], {"any": [], "refuse": True}))
    for i, (q, facts, answers) in enumerate(TOOLS):
        out.append(case("tools-%02d" % (i + 1), "tools", q, [], {"any": answers, "refuse": False}, facts=facts))
    for i, (statement, question, answers) in enumerate(FORGET):
        out.append(case("forget-%02d" % (i + 1), "forget", question, [mem(600 + i, statement, "2026-11-%02d", "Plans")],
                        {"any": answers, "refuse": False}, forgotten=[600 + i]))
    return out


def render():
    return "".join(json.dumps(c, sort_keys=True, ensure_ascii=False) + "\n" for c in build())


def main(argv):
    text = render()
    if argv and argv[0] == "check":
        same = os.path.isfile(OUT) and open(OUT, encoding="utf-8").read() == text
        print("BATTERY_CASES_CHECK %s" % ("same" if same else "differs"))
        return 0 if same else 1
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as fh:
        fh.write(text)
    counts = {}
    for c in build():
        counts[c["category"]] = counts.get(c["category"], 0) + 1
    print("BATTERY_CASES wrote=%d %s" % (sum(counts.values()), " ".join("%s=%d" % kv for kv in sorted(counts.items()))))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
