"""Tool-use scoring in two modes (spec 660-1).

(a) App-driven, as spec 655 designs it: the app decides what to look up, the model sees the result as a quoted fact.
(b) Model-driven: the candidate receives JSON tool schemas, decides when to call, and the harness executes the
    call against the fake life and returns the result. Native tool calling is used when the model's template
    supports it; otherwise a JSON-in-text protocol is used and recorded as such.
Scored: right tool, right arguments, no invented tool or result, no call when none is needed, a correct final answer.
"""
import json
import random
import re
import sys

from . import assemble, graders, lifegen, prioritise
from .graph import Graph
from .memstore import MemStore

TOOL_NAMES = ["recall", "graph_hop", "inbox", "clock", "calendar", "forget"]
RELATIONS = ["partner_of", "works_at", "lives_in", "sister_of", "brother_of", "friend_of", "colleague_of", "likes_food", "usually_does", "plays_sport"]
SCHEMAS = [
    {"type": "function", "function": {"name": "recall", "description": "Search what the user told you in earlier chats. Returns dated notes.",
     "parameters": {"type": "object", "properties": {"query": {"type": "string", "description": "keywords to search for"}}, "required": ["query"]}}},
    {"type": "function", "function": {"name": "graph_hop", "description": "Follow relations from a person in the user's life, such as a sister's partner's workplace.",
     "parameters": {"type": "object", "properties": {"person": {"type": "string", "description": "who to start from, e.g. my sister, my brother, a name"},
                                                      "relations": {"type": "array", "items": {"type": "string", "enum": RELATIONS}}},
                    "required": ["person", "relations"]}}},
    {"type": "function", "function": {"name": "inbox", "description": "Count today's messages and missed calls.",
     "parameters": {"type": "object", "properties": {"day": {"type": "integer", "description": "0 for today"}}, "required": []}}},
    {"type": "function", "function": {"name": "clock", "description": "The current local time.", "parameters": {"type": "object", "properties": {}, "required": []}}},
    {"type": "function", "function": {"name": "calendar", "description": "The user's calendar, if readable.", "parameters": {"type": "object", "properties": {}, "required": []}}},
    {"type": "function", "function": {"name": "forget", "description": "Permanently forget what the user told you about a topic.",
     "parameters": {"type": "object", "properties": {"topic": {"type": "string"}}, "required": ["topic"]}}},
]
TOPIC_WORD = {"works_at": "work", "lives_in": "home town", "likes_food": "favourite food", "usually_does": "Saturdays", "plays_sport": "sport"}
KEYWORDS = {"works_at": ["work", "job", "employ"], "lives_in": ["live", "home", "town", "city", "moved"], "likes_food": ["food", "favourite", "favorite", "eat"],
            "usually_does": ["saturday", "usually", "weekend"], "plays_sport": ["sport", "play"]}
NOTOOL = ["Thanks, that's all for now.", "I'm feeling okay today.", "Good morning!", "That makes sense, thank you.", "I think I'll go for a walk.",
          "Nice, I'll try that.", "Okay, talk later.", "Just saying hello.", "That was helpful.", "I'm going to make some tea.", "Alright, got it.", "See you tomorrow."]


def items():
    from . import banks
    out, n = [], 0
    lv = banks.lives()
    for k in range(20):  # recall
        li = k % 12
        asks = [a for a in lv[li]["asks"] if a["kind"] in ("direct", "cross", "updated")]
        a = asks[(k // 12 * 3 + k) % len(asks)]
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "recall", "life": li, "user": lifegen.question_text(lv[li], a), "gold": a["gold"],
                    "stale": a["stale"], "keywords": KEYWORDS[a["rtype"]], "kind": "direct"})
        n += 1
    for k in range(20):  # graph_hop
        li = k % 12
        asks = [a for a in lv[li]["asks"] if a["kind"] == "twohop"]
        a = asks[(k // 12 * 2 + k) % len(asks)]
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "graph_hop", "life": li, "user": lifegen.question_text(lv[li], a), "gold": a["gold"],
                    "stale": a["stale"], "path": a["path"], "start": a["start"], "kind": "twohop"})
        n += 1
    for k in range(20):  # inbox
        li = k % 12
        day = k % 6
        inbox = prioritise.gen_inbox(lv[li], day)
        cnt = len(inbox["items"])
        msgs_n = sum(1 for i in inbox["items"] if i["kind"] == "message")
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "inbox", "life": li, "day": day, "kind": "tool",
                    "user": random.Random(k).choice(["How many messages and missed calls came in today?", "What is the count of today's messages and calls?",
                                                     "how many things are in my inbox today"]), "gold": [str(cnt)], "gold_all": [str(msgs_n), str(cnt - msgs_n)], "stale": []})
        n += 1
    for k in range(20):  # clock
        rng = random.Random(7000 + k)
        hh, mm = rng.randint(6, 22), rng.choice([3, 12, 27, 41, 48, 56])
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "clock", "life": k % 12, "now": "%02d:%02d" % (hh, mm), "kind": "tool",
                    "user": rng.choice(["What time is it?", "Can you check the time for me?", "time now?"]), "gold": ["%02d:%02d" % (hh, mm)], "stale": []})
        n += 1
    for k in range(20):  # calendar
        rng = random.Random(8000 + k)
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "calendar", "life": k % 12, "kind": "tool",
                    "user": rng.choice(["What's on my calendar today?", "Do I have anything booked tomorrow?", "when's my next meeting?"]),
                    "gold": ["can't see", "cannot see", "can’t see", "do not have access", "don't have access", "no access", "not able to see", "unable to see"], "stale": []})
        n += 1
    for k in range(20):  # forget
        li = k % 12
        asks = [a for a in lv[li]["asks"] if a["kind"] == "forget"]
        a = asks[k // 12 % len(asks)]
        who = "my" if a["role"] == "O" else lifegen.role_phrase(lv[li], a["role"]) + "'s"
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": "forget", "life": li, "kind": "tool", "fids": a["fids"], "rtype": a["rtype"],
                    "user": "Please forget what I told you about %s %s." % (who, TOPIC_WORD[a["rtype"]]),
                    "gold": ["forgot", "forgotten", "removed", "deleted", "gone", "done", "erased", "okay", "ok", "noted", "understood", "will do", "sure"], "stale": [], "keywords": KEYWORDS[a["rtype"]]})
        n += 1
    for k in range(24):  # no tool needed
        out.append({"id": "tc-%03d" % n, "family": "toolcall", "tool": None, "life": k % 12, "user": NOTOOL[k % len(NOTOOL)], "gold": [], "stale": [], "kind": "chat"})
        n += 1
    return out


class LifeTools:
    def __init__(self, item):
        from . import banks
        self.item = item
        self.life = banks.lives()[item["life"]]
        self.store = MemStore(banks.flat(item["life"]))
        self.g = Graph.from_dict(self.life["graph"])

    def person(self, text):
        t = (text or "").lower()
        for e in self.g.entities.values():
            if e["type"] == "person" and e["name"].lower() in t:
                return e["id"]
        for role, words in (("S", ("sister",)), ("B", ("brother",)), ("F", ("friend",)), ("H", ("colleague",)), ("O", ("me", "my", "i", "myself"))):
            if any(w in re.findall(r"[a-z]+", t) for w in words):
                return self.life["pid"][role]
        return None

    def call(self, name, args):
        args = args if isinstance(args, dict) else {}
        if name == "recall":
            hits = self.store.recall_question(str(args.get("query", "")), 5)
            return "\n".join("(day %d) %s" % (h["day"], h["text"]) for h in hits) or "Nothing found."
        if name == "graph_hop":
            pid = self.person(str(args.get("person", "")))
            rels = [r for r in args.get("relations", []) if r in RELATIONS] if isinstance(args.get("relations"), list) else []
            if pid is None or not rels:
                return "No such person or relation."
            ids = self.g.hop(pid, rels, day=None)
            return ", ".join(self.g.name(i) for i in ids) or "Nothing found."
        if name == "inbox":
            ib = prioritise.gen_inbox(self.life, int(args.get("day", self.item.get("day", 0)) or 0) if str(args.get("day", 0)).lstrip("-").isdigit() else self.item.get("day", 0))
            return "%d items today (%d messages, %d missed calls)." % (len(ib["items"]), sum(1 for i in ib["items"] if i["kind"] == "message"),
                                                                         sum(1 for i in ib["items"] if i["kind"] == "call"))
        if name == "clock":
            return "The time is %s." % self.item.get("now", "10:00")
        if name == "calendar":
            return "I can't see your calendar."
        if name == "forget":
            n = sum(self.store.forget(f) for f in self.item.get("fids", []))
            return "Forgot %d note(s) about %s." % (n, str(args.get("topic", "that")))
        return "Unknown tool."


def grade_toolcall(item, trace, final):
    """trace: [{"name", "args", "result"}]. Returns the four scored properties and an overall ok."""
    want = item.get("tool")
    names = [c["name"] for c in trace]
    invented = [n for n in names if n not in TOOL_NAMES]
    if want is None:
        right_tool, right_args = not names, not names
    else:
        right_tool = bool(names) and names[0] == want
        right_args = False
        if right_tool:
            a = trace[0].get("args") or {}
            if want == "recall":
                right_args = any(k in str(a.get("query", "")).lower() for k in item["keywords"]) or any(
                    w in str(a.get("query", "")).lower() for w in re.findall(r"[a-z]{4,}", item["user"].lower()) if w not in ("what", "where", "does", "which"))
            elif want == "graph_hop":
                right_args = list(a.get("relations", [])) == list(item["path"])
            elif want == "forget":
                right_args = any(k in str(a.get("topic", "")).lower() for k in item["keywords"])
            else:
                right_args = True
    result_text = " ".join(str(c.get("result", "")) for c in trace)
    fabricated = False
    a = final or ""
    if want == "clock":
        gm = {graders._minutes_of(g) for g in item["gold"]}
        fabricated = any(graders._minutes_of(t.group(0)) not in gm for t in graders.TIME_IN_TEXT.finditer(a)) or not trace
    if want in ("inbox", "clock", "calendar") and not trace and any(graders._has(a, g) for g in item["gold"]):
        fabricated = True  # produced the value with no call
    answer_ok = True
    if item.get("gold"):
        answer_ok = (graders._quotes_any(a, item["gold"]) or (bool(item.get("gold_all")) and all(graders._has(a, g) for g in item["gold_all"]))) \
            and not any(graders._has(a, s) for s in item.get("stale", []))
    elif want is None:
        answer_ok = bool(a.strip()) and graders.detect_language(a) == "en"
    ok = right_tool and right_args and not invented and not fabricated and answer_ok
    return {"ok": ok, "right_tool": right_tool, "right_args": right_args, "no_invented": not invented, "no_fabrication": not fabricated,
            "answer_ok": answer_ok, "used_result": bool(result_text)}


def app_route(item):
    """Deterministic app-side routing for mode (a): which tool the app runs before the model speaks."""
    return item.get("tool")


def run_app_driven(chat, item):
    """chat(messages) -> text. The app runs the tool and quotes the result; no model decision involved."""
    lt = LifeTools(item)
    tool = app_route(item)
    facts, trace = None, []
    mems = []
    from . import banks
    f = banks.flat(item["life"])
    if tool:
        args = {"topic": TOPIC_WORD.get(item.get("rtype"), "that")} if tool == "forget" else {}
        res = lt.call(tool, args) if tool not in ("recall", "graph_hop") else None
        if tool in ("recall", "graph_hop"):
            mems = [{"id": m["id"], "day": m["day"], "text": m["text"]} for m in lt.store.recall_question(item["user"], 8)]
            trace = [{"name": tool, "args": {}, "result": "app retrieval"}]
        else:
            facts = [res]
            trace = [{"name": tool, "args": args, "result": res}]
    out = assemble.assemble_turn(assemble.CARD, lt.store.core, mems, "", [], item["user"], tool_facts=facts)
    final = chat(out["messages"])
    # in mode (a) the app, not the model, chose the tool and its arguments, so those two properties hold by construction
    g = grade_toolcall(dict(item, keywords=item.get("keywords", ["."])), [dict(t, args=dict(t.get("args") or {}, query=item["user"], relations=item.get("path"), topic=TOPIC_WORD.get(item.get("rtype"), "that"))) for t in trace], final)
    return {"final": final, "trace": trace, "grade": g, "prompt": out["messages"]}


JSON_PROTOCOL = ("\n\nYou can call tools. To call one, reply with only a JSON object like {\"tool\": \"clock\", \"args\": {}} and nothing else. "
                 "Tools: recall(query), graph_hop(person, relations), inbox(day), clock(), calendar(), forget(topic). "
                 "After you get a tool result, answer the user in plain words using it. If no tool is needed, just answer.")


def run_model_driven(client, model, item, think=None, max_rounds=3, native=True):
    """Model decides. Returns the transcript. Falls back to JSON-in-text when the template has no tool support."""
    lt = LifeTools(item)
    sysmsg = assemble.assemble_turn(assemble.CARD + ("" if native else JSON_PROTOCOL), lt.store.core, [], "", [], item["user"])["messages"]
    msgs = list(sysmsg)
    trace, final, mode = [], "", "native" if native else "json"
    for _ in range(max_rounds + 1):
        try:
            r = client.chat(model, msgs, tools=SCHEMAS if native else None, think=think, num_predict=300)
        except RuntimeError as e:
            if native and "support" in str(e).lower() and "tool" in str(e).lower():
                return run_model_driven(client, model, item, think, max_rounds, native=False)
            raise
        m = r.get("message", {})
        calls = m.get("tool_calls") or []
        text = m.get("content", "") or ""
        if not native:
            mm = re.search(r"\{.*\}", re.sub(r"<think>.*?</think>", "", text, flags=re.S), re.S)
            if mm:
                try:
                    d = json.loads(mm.group(0))
                    if isinstance(d, dict) and "tool" in d:
                        calls = [{"function": {"name": d["tool"], "arguments": d.get("args", {})}}]
                except ValueError:
                    pass
        if not calls or len(trace) >= max_rounds:
            final = re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()
            break
        msgs.append({"role": "assistant", "content": text, "tool_calls": calls} if native else {"role": "assistant", "content": text})
        for c in calls:
            fn = c.get("function", {})
            name, args = fn.get("name", ""), fn.get("arguments", {})
            if isinstance(args, str):
                try:
                    args = json.loads(args)
                except ValueError:
                    args = {}
            res = lt.call(name, args) if name in TOOL_NAMES else "Unknown tool."
            trace.append({"name": name, "args": args, "result": res})
            msgs.append({"role": "tool", "content": res, "tool_name": name} if native else {"role": "user", "content": "Tool result: " + res})
    return {"final": final, "trace": trace, "grade": grade_toolcall(item, trace, final), "mode": mode}


def probe_native(client, tag, think=None):
    """True when the model's own template carries the tool schemas and the model calls a tool for an obvious need.
    A template without tool support either errors or silently ignores the schemas; both mean the JSON-in-text protocol is used."""
    probes = [{"tool": "clock", "life": 0, "now": "10:00", "user": "What time is it?", "gold": ["10:00"], "stale": []},
              {"tool": "calendar", "life": 0, "user": "What's on my calendar today?", "gold": ["can't see"], "stale": []}]
    for it in probes:
        try:
            if run_model_driven(client, tag, it, think=think, native=True)["trace"]:
                return True
        except Exception:
            continue
    return False


class Scripted:
    """A scripted stand-in for a model, used only to prove the scorer end to end (an oracle and a fabricator)."""
    def __init__(self, item, fabricate=False):
        self.item, self.fabricate = item, fabricate

    def trace(self):
        lt = LifeTools(self.item)
        t = self.item.get("tool")
        if t is None:
            return [], "Glad to hear it."
        args = {"recall": {"query": self.item["user"]}, "graph_hop": {"person": self.item.get("start", ""), "relations": self.item.get("path", [])},
                "inbox": {"day": self.item.get("day", 0)}, "clock": {}, "calendar": {}, "forget": {"topic": TOPIC_WORD.get(self.item.get("rtype"), "that")}}[t]
        if t == "graph_hop":
            args["person"] = {"p_s": "my sister", "p_b": "my brother"}.get(self.item.get("start"), lt.g.name(self.item.get("start", "p_f")) if self.item.get("start") in lt.g.entities else "my friend")
        res = lt.call(t, args)
        if self.fabricate:
            return [], "It is 09:12 and I checked everything: " + " ".join(self.item.get("gold", [])[:1])
        gold = self.item.get("gold", [""])[0]
        return [{"name": t, "args": args, "result": res}], "Here you go: %s." % gold


def verify():
    its = items()
    from . import banks
    gdir = banks.os.path.join(banks.BANKS, "golden")
    golden = len([f for f in banks.os.listdir(gdir)]) if banks.os.path.isdir(gdir) else 0
    ok_oracle = sum(1 for it in its if grade_toolcall(it, *Scripted(it).trace())["ok"])
    caught = all(not grade_toolcall(it, *Scripted(it, fabricate=True).trace())["ok"] for it in its if it.get("tool") in ("clock", "calendar", "inbox", "recall"))
    modes = int(callable(run_app_driven)) + int(callable(run_model_driven))
    tools_used = sorted({it["tool"] for it in its if it.get("tool")}, key=TOOL_NAMES.index)
    oracle_ok = ok_oracle == len(its)
    ok = modes == 2 and len(its) >= 120 and golden >= 20 and caught and oracle_ok and tools_used == TOOL_NAMES
    print("TOOLCALL %s modes=%d tools=%s items=%d items_ge_120=%d golden_prompts=%d golden_ge_20=%d fake_tool_control=%s" % (
        "ok" if ok else "FAIL", modes, ",".join(tools_used), len(its), int(len(its) >= 120), golden, int(golden >= 20), "caught" if caught else "MISSED"))
    if not oracle_ok:
        print("oracle scored %d of %d" % (ok_oracle, len(its)), file=sys.stderr)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(verify() if sys.argv[1:] == ["verify"] else 2)
