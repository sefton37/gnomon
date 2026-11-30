#!/usr/bin/env python3
"""Emulator end to end for the global foundations (headless AVD, software rendering). Spec 659.

    run_i18n.py run        six scenarios on the debug build: the accented pseudolocale, the mirrored pseudolocale,
                           native digits on the clock, the phone's 12 and 24 hour setting, 48 dp tap targets, and roles
                           with large text. Writes e2e/out/i18n/results.json and screenshots for tools/i18n_shots.py.
    run_i18n.py selftest   prove the verdict of this run catches flipped observations

The language is set the way a person sets it: Android's per-app language command (the same store as Settings, System,
Languages, App languages). Where the emulator refuses a pseudolocale there, the system language is set instead and the
run says so on stderr. Every adb call goes through run_e2e.adb, which refuses any serial that is not the emulator.
Nothing here touches a real phone. Pattern from e2e/run_e2e.py in this repository (MIT).
"""
import copy
import json
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poster  # noqa: E402
import run_e2e as base  # noqa: E402  (helpers only; its own run is guarded by __main__)

ROOT = base.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "i18n")
PKG = base.PKG
LISTENER = base.LISTENER
SCENARIOS = ["pseudo_accented", "pseudo_mirrored", "native_digits", "twelve_twentyfour", "targets_48dp", "roles_large_text"]
# Words that come from notifications and app names, not from our resources: they are never bracketed by en-XA.
OUTSIDE_TEXT = re.compile(r"Plain|Ada|Shell|Lunch|poster|Dialer|Clock|Dentist|Rent|Missed|Wake|Tomorrow|Due on")
# English with a numbering-system extension for each system: on this emulator the platform applied a per-app language
# only when the app has resources for it (a bare ar-EG request was not applied, fa-IR, mr-IN and th-TH crashed the
# platform's configuration code), so each digit system is asked for through English.
DIGIT_BLOCKS = {"en-u-nu-arab": (0x0660, 0x0669), "en-u-nu-arabext": (0x06F0, 0x06F9), "en-u-nu-deva": (0x0966, 0x096F),
                "en-u-nu-thai": (0x0E50, 0x0E59)}
STATE = {"mode": "app-locales"}


# ---------------------------------------------------------------- device helpers

def dump_ui():
    """Every node of the app's own window with text, description, id, class, clickable flag and bounds."""
    base.adb("shell", "uiautomator", "dump", "--compressed", "/sdcard/ui.xml", check=False)
    raw = base.adb("shell", "cat", "/sdcard/ui.xml", check=False)
    start, end = raw.find("<?xml"), raw.rfind("</hierarchy>")
    if start < 0 or end < 0:
        return []
    nodes = []
    for n in ET.fromstring(raw[start:end + len("</hierarchy>")]).iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m and n.get("package") == PKG:
            x1, y1, x2, y2 = map(int, m.groups())
            nodes.append({"text": n.get("text", ""), "rid": n.get("resource-id", ""), "desc": n.get("content-desc", ""),
                          "cls": n.get("class", ""), "clickable": n.get("clickable") == "true",
                          "x1": x1, "y1": y1, "x2": x2, "y2": y2, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2})
    return nodes


def wait_ui(pred, timeout=25, step=1.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        nodes = dump_ui()
        if pred(nodes):
            return nodes
        time.sleep(step)
    return None


def has(name):
    return lambda nodes: any(n["rid"] == name for n in nodes)


def tap_id(name, timeout=20):
    nodes = wait_ui(has(name), timeout)
    if not nodes:
        raise RuntimeError("no node with id " + name)
    base.tap(next(n for n in nodes if n["rid"] == name))


def screen_size():
    out = base.adb("shell", "wm", "size")
    w, h = map(int, re.search(r"(\d+)x(\d+)", out.splitlines()[-1]).groups())
    return w, h


def density():
    out = base.adb("shell", "wm", "density")
    return int(re.findall(r"(\d+)", out.splitlines()[-1])[-1])


def set_locale(tag):
    """Set the app's language and relaunch it. Per-app language first; the system language when the emulator refuses."""
    if STATE["mode"] == "app-locales":
        out = base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", "--locales", tag, check=False)
        got = base.adb("shell", "cmd", "locale", "get-app-locales", PKG, "--user", "0", check=False)
        if tag.split("-u-")[0].lower() in got.lower():
            relaunch()
            return
        print("per-app language refused %s (%s): using the system language" % (tag, (out + got).strip()[:120]), file=sys.stderr)
        STATE["mode"] = "system"
    base.adb("shell", "setprop", "persist.sys.locale", tag, check=False)
    base.adb("shell", "cmd", "locale", "set-locales", "--user", "0", tag, check=False)
    time.sleep(2)
    relaunch()


def clear_locale():
    # No --locales argument at all: that is how the command empties the list (an empty argument is not accepted).
    base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
    if STATE["mode"] == "system":
        base.adb("shell", "cmd", "locale", "set-locales", "--user", "0", "en-US", check=False)
    relaunch()


def relaunch():
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    base.launch()
    wait_ui(has("prompt_bar"))


def precondition_english(nodes):
    """(ok, log): the home screen is in English with Latin digits. The clock text must be plain ASCII and the
    needs-you title must be the English resource text. A stale language left by an earlier step fails this, so it
    can never be mistaken for a product pass or a product failure."""
    clock = by_id(nodes, "led_clock")
    desc = clock["desc"] if clock else ""
    title = pane_title(nodes, "needs_pane")
    latin = bool(desc) and desc.isascii()
    english = re.match(base.plural_regex("needs_you_title"), title) is not None
    return latin and english, "clock=%r title=%r latin=%s english_title=%s" % (desc, title, latin, english)


def clean_english(rows=5):
    """Start a scenario from a clean language state, whatever ran before: clear the app language, force-stop Gnomon,
    relaunch it, and check the precondition. When it does not hold, set English explicitly once and check again.
    Returns (home nodes, ok, log)."""
    clear_locale()
    nodes = home_nodes(rows)
    ok, log = precondition_english(nodes)
    print("precondition after clear + force-stop + relaunch: %s -> %s" % (log, "ok" if ok else "NOT MET"), file=sys.stderr)
    if not ok:
        base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", "--locales", "en-US", check=False)
        relaunch()
        nodes = home_nodes(rows)
        ok, log = precondition_english(nodes)
        print("precondition after explicit en-US: %s -> %s" % (log, "ok" if ok else "NOT MET"), file=sys.stderr)
    return nodes, ok, log


def shot(name, shots, kind):
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, name)
    with open(path, "wb") as fh:
        fh.write(base.adb("exec-out", "screencap", "-p", binary=True))
    shots.append({"file": name, "kind": kind, "bytes": os.path.getsize(path)})


def home_nodes(rows=5):
    """The home screen once its rows have settled. [rows] is how many need rows must be on screen: a need row now also
    carries its reason line and its teaching buttons, so at twice the text size fewer of them fit."""
    return wait_ui(lambda ns: sum(1 for n in ns if n["rid"] == "need_row") >= rows and has("led_clock")(ns), 30) or []


def spoken_in(nodes, node):
    """The description of a control: its own, or that of the node drawn inside it (a clickable box holds its label)."""
    if node["desc"] or node["text"]:
        return node["desc"] or node["text"]
    inner = [n for n in nodes if n is not node and n["desc"] and inside_x(node, n)]
    return inner[0]["desc"] if inner else ""


def is_button(nodes, node):
    """The control exposes the Button role: its own class, or a Button node with the same bounds inside it."""
    if node["cls"] == "android.widget.Button":
        return True
    return any(n["cls"] == "android.widget.Button" and (n["x1"], n["y1"], n["x2"], n["y2"]) == (node["x1"], node["y1"], node["x2"], node["y2"])
               for n in nodes if n is not node)


def pane_title(nodes, tag):
    return base.pane_text(nodes, tag)


def by_id(nodes, name):
    return next((n for n in nodes if n["rid"] == name), None)


def within_screen(nodes, width):
    return bool(nodes) and all(n["x1"] >= 0 and n["x2"] <= width for n in nodes)


def panes_hold_their_text(nodes):
    """Every node whose centre is inside a tagged pane is also inside it, sideways: nothing runs out of its pane."""
    ok, seen = True, 0
    for tag in ("setup_pane", "needs_pane", "held_back_pane"):
        pane = by_id(nodes, tag)
        if pane is None:
            continue
        for n in nodes:
            # Only nodes that carry text, a description or an id: the screen-sized containers are not content.
            if n is pane or not (n["text"] or n["desc"] or n["rid"]):
                continue
            if not (pane["x1"] < n["cx"] < pane["x2"] and pane["y1"] < n["cy"] < pane["y2"]):
                continue
            seen += 1
            ok = ok and n["x1"] >= pane["x1"] - 1 and n["x2"] <= pane["x2"] + 1
    return ok and seen > 0


# ---------------------------------------------------------------- the scenarios

def scenario_pseudo_accented(ctx):
    _, ok, log = clean_english()
    if not ok:
        return {"precondition_ok": False, "log": log}
    set_locale("en-XA")
    nodes = home_nodes()
    w = ctx["width"]
    line = next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "")
    first_pane = min((n["y1"] for n in nodes if n["rid"] in ("setup_pane", "needs_pane")), default=0)
    ours = [n for n in nodes if n["y1"] >= first_pane and (n["text"] or n["desc"]) and not OUTSIDE_TEXT.search(n["text"] + n["desc"])]
    shown = [(n["text"] or n["desc"]) for n in ours]
    shot("xa-home.png", ctx["shots"], "xa_home")
    # Under en-XA every string from resources comes back accented and in brackets, and longer than the English.
    # Text that arrives unbracketed was written in code.
    tap_id("prompt_bar")
    drawer = wait_ui(has("drawer")) or []
    shot("xa-drawer.png", ctx["shots"], "xa_drawer")
    tap_id("drawer_era_button")
    era = wait_ui(has("era_screen")) or []
    shot("xa-era.png", ctx["shots"], "xa_era")
    tap_id("btn_close_era")
    tap_id("btn_close_drawer")
    # The buttons of the drawer and of the era picker (the drawer's own stay in the dump under the picker; count once).
    ours_chrome = [spoken_in(drawer, n) for n in drawer if n["rid"] in ("drawer_era_button", "btn_close_drawer")] \
        + [spoken_in(era, n) for n in era if n["rid"] == "btn_close_era"]
    english_line = base.P("line_needs_you", 3, base.greeting_for(int(base.adb("shell", "date", "+%H").strip())), 3)
    return {
        "precondition_ok": True,
        "resource_text_is_bracketed": bool(shown) and all(t.startswith("[") and t.endswith("]") for t in shown),
        "line_is_expanded": line.startswith("[") and len(line) > len(english_line),
        "buttons_are_bracketed": len(ours_chrome) == 3 and all(t.startswith("[") for t in ours_chrome),
        "nothing_runs_off_screen": within_screen(nodes, w) and within_screen(drawer, w) and within_screen(era, w),
        "panes_hold_their_text": panes_hold_their_text(nodes),
    }


def same_minute_pair(ctx):
    """An English and a mirrored capture of the home screen in the same device minute (so the clock text is equal).

    The nodes are read with the five need rows on screen (the mirroring checks need them). The screenshots are taken with
    the list empty: the shot judge compares the sky and the ground below the panes, and five rows, each with its reason
    and teaching buttons, fill that part of the screen. The notifications are posted again afterwards."""
    for _ in range(4):
        before = base.adb("shell", "date", "+%H:%M").strip()
        en, ok, log = clean_english()
        if not ok:
            return en, [], False, log
        set_locale("ar-XB")
        xb = home_nodes()
        clear_notifications()
        shot("xb-home.png", ctx["shots"], "xb_home")
        _, ok, log = clean_english(rows=0)
        if not ok:
            return en, xb, False, log
        shot("en-home.png", ctx["shots"], "en_home")
        after = base.adb("shell", "date", "+%H:%M").strip()
        repost_notifications()
        if before == after:
            return en, xb, True, log
        ctx["shots"][:] = [s for s in ctx["shots"] if s["kind"] not in ("en_home", "xb_home")]
    return en, xb, True, log


def clear_notifications():
    """Take every notification off the shade (the stand-in app's and the shell's) and wait for the list to empty."""
    poster.stop(base.adb)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    wait_ui(lambda ns: has("led_clock")(ns) and not any(n["rid"] == "need_row" for n in ns), 30)


def repost_notifications():
    for i in range(1, 7):
        base.sh("cmd notification post -t 'Plain %d' gnplain%d 'Plain body %d'" % (i, i, i))
    poster.post_surfacing(base.sh)


def scenario_pseudo_mirrored(ctx):
    w = ctx["width"]
    en, xb, ok, log = same_minute_pair(ctx)
    if not ok:
        return {"precondition_ok": False, "log": log}
    en_clock, xb_clock = by_id(en, "led_clock"), by_id(xb, "led_clock")
    en_open, xb_open = by_id(en, "btn_open"), by_id(xb, "btn_open")
    en_pane, xb_pane = by_id(en, "needs_pane"), by_id(xb, "needs_pane")
    line = next((n["text"] for n in xb if n["rid"] == "gnomon_line"), "")
    ctx["en_clock"] = en_clock
    print("mirror measurements: en_open=%s xb_open=%s xb_title_log=%s" % (
        (en_open or {}).get("cx"), (xb_open or {}).get("cx"), log), file=sys.stderr)
    return {
        "precondition_ok": True,
        "open_buttons_mirror": bool(en_open and xb_open) and en_open["cx"] > w / 2 > xb_open["cx"],
        "pane_titles_mirror": bool(en_pane and xb_pane) and any(
            n["rid"] != "needs_pane" and n["desc"] and inside_x(en_pane, n) and n["cx"] < w / 2 for n in en) and any(
            n["rid"] != "needs_pane" and n["desc"] and inside_x(xb_pane, n) and n["cx"] > w / 2 for n in xb),
        "clock_stays_left_to_right": bool(en_clock and xb_clock) and abs(en_clock["x1"] - xb_clock["x1"]) <= 2
        and abs(en_clock["x2"] - xb_clock["x2"]) <= 2 and xb_clock["x1"] < w / 2,
        "text_carries_bidi_marks": any(c in line for c in "‏‮‫⁧"),
        "nothing_runs_off_screen": within_screen(xb, w) and panes_hold_their_text(xb),
    }


def inside_x(pane, n):
    return pane["x1"] <= n["x1"] and n["x2"] <= pane["x2"] and pane["y1"] <= n["y1"] and n["y2"] <= pane["y2"]


def scenario_native_digits(ctx):
    _, ok, log = clean_english()
    if not ok:
        return {"precondition_ok": False, "log": log}
    obs = {"precondition_ok": True}
    for tag, (lo, hi) in DIGIT_BLOCKS.items():
        set_locale(tag)
        nodes = home_nodes()
        clock = by_id(nodes, "led_clock")
        desc = clock["desc"] if clock else ""
        native = [c for c in desc if lo <= ord(c) <= hi]
        shot("digits-%s.png" % tag.replace("-", "_"), ctx["shots"], "digits")
        # The spoken time uses the locale's own digits; the drawn clock must not be blank whatever the system.
        obs["spoken_digits_" + tag] = len(native) >= 3
    return obs


def scenario_twelve_twentyfour(ctx):
    nodes, ok, log = clean_english()
    if not ok:
        return {"precondition_ok": False, "log": log}
    obs = {"precondition_ok": True}
    base.adb("shell", "settings", "put", "system", "time_12_24", "24")
    relaunch()
    nodes = home_nodes()
    d24 = (by_id(nodes, "led_clock") or {}).get("desc", "")
    shot("clock24.png", ctx["shots"], "clock24")
    obs["24_hour_has_no_mark"] = re.fullmatch(r"\d{1,2}:\d\d", d24) is not None
    # Flip the setting while the app stays open: the clock follows within one tick.
    base.adb("shell", "settings", "put", "system", "time_12_24", "12")
    flipped = wait_ui(lambda ns: re.fullmatch(r"\d{1,2}:\d\d [AP]M", (by_id(ns, "led_clock") or {}).get("desc", "")) is not None, 40)
    d12 = (by_id(flipped or [], "led_clock") or {}).get("desc", "")
    print("12/24 measurements: 24h=%r after flip=%r" % (d24, d12), file=sys.stderr)
    shot("clock12.png", ctx["shots"], "clock12")
    obs["12_hour_follows_the_setting_live"] = flipped is not None
    h, m = [int(x) for x in base.adb("shell", "date", "+%H:%M").strip().split(":")]
    obs["12_hour_reads_the_device_time"] = d12 in base.clock_window("%02d:%02d" % (h, m), False)
    return obs


def clickables(nodes, layer=None):
    """The clickable nodes on the screen that is on top. The home and the drawer stay composed under the screens
    opened over them, so their controls are in the dump but covered: only the top layer is measured."""
    # The search box is a text field and exposes the text field role, not Button; its size is still measured.
    cs = [n for n in nodes if n["clickable"]]
    if layer == "drawer":
        return [n for n in cs if n["rid"] != "prompt_bar"]
    if layer == "era":
        return [n for n in cs if n["rid"] == "btn_close_era" or n["rid"].startswith("era_option_")]
    return cs


def truncated(n, cs, px):
    """True when [n] is a cut-off copy of a control: shorter than 48 dp, but the same control (same id) is full size elsewhere
    in the dump. A scrolling list or pane shows its last row partly, and the dump reports the visible part only. A control
    that is never full size is not excused."""
    h = n["y2"] - n["y1"]
    return h < px - 1 and any(m is not n and m["rid"] == n["rid"] and (m["y2"] - m["y1"]) >= px - 1 for m in cs)


def scenario_targets_48dp(ctx):
    home, ok, log = clean_english()
    if not ok:
        return {"precondition_ok": False, "log": log}
    px = 48 * ctx["density"] / 160.0
    tap_id("prompt_bar")
    drawer = wait_ui(lambda ns: has("drawer")(ns) and sum(1 for n in ns if n["rid"] == "app_row") >= 3) or []
    tap_id("drawer_era_button")
    era = wait_ui(has("era_screen")) or []
    ctx["clickable_sets"] = {"home": home, "drawer": drawer, "era": era}
    tap_id("btn_close_era")
    tap_id("btn_close_drawer")
    obs = {"precondition_ok": True}
    for name, nodes in ctx["clickable_sets"].items():
        cs = clickables(nodes, name)
        small = [n["rid"] or n["desc"] for n in cs
                 if ((n["x2"] - n["x1"]) < px - 1 or (n["y2"] - n["y1"]) < px - 1) and not truncated(n, cs, px)]
        if small:
            print("below 48 dp on %s: %s" % (name, small), file=sys.stderr)
        obs["all_clickables_48dp_" + name] = len(cs) >= 3 and not small
    named = {n["rid"] for name, ns in ctx["clickable_sets"].items() for n in clickables(ns, name)}
    obs["the_named_controls_were_measured"] = {"btn_open", "prompt_bar", "btn_close_drawer", "drawer_era_button",
                                               "app_row", "btn_close_era"} <= named
    return obs


def scenario_roles_large_text(ctx):
    obs = {}
    sets = ctx.get("clickable_sets") or {}
    cs = [(ns, n) for name, ns in sets.items() for n in clickables(ns, name)]
    notbtn = [n["rid"] for ns, n in cs if n["rid"] != "drawer_search" and not is_button(ns, n)]
    if notbtn:
        print("clickables without the Button role: %s" % notbtn, file=sys.stderr)
    obs["every_clickable_is_a_button"] = len(cs) > 0 and not notbtn
    opens = [spoken_in(ns, n) for ns, n in cs if n["rid"] == "btn_open"]
    prefix = base.S("open_notification", "", "").strip(": ").strip()
    obs["open_descriptions_are_unique"] = len(opens) >= 5 and len(set(opens)) == len(opens) and all(d.startswith(prefix) for d in opens)
    before = by_id(ctx["clickable_sets"]["home"], "gnomon_line")
    saved = base.adb("shell", "settings", "get", "system", "font_scale", check=False).strip()
    base.adb("shell", "settings", "put", "system", "font_scale", "2.0")
    try:
        relaunch()
        nodes = home_nodes(rows=1)
        after = by_id(nodes, "gnomon_line")
        shot("large-text.png", ctx["shots"], "large_text")
        obs["large_text_scales_the_line"] = bool(before and after) and (after["y2"] - after["y1"]) >= 1.5 * (before["y2"] - before["y1"])
        obs["large_text_stays_on_screen"] = within_screen(nodes, ctx["width"]) and by_id(nodes, "btn_open") is not None \
            and by_id(nodes, "prompt_bar") is not None
        px = 48 * ctx["density"] / 160.0
        homes = clickables(nodes, "home")
        obs["large_text_keeps_48dp"] = all((n["y2"] - n["y1"]) >= px - 1 or truncated(n, homes, px) for n in homes)
    finally:
        if saved in ("", "null"):
            base.adb("shell", "settings", "delete", "system", "font_scale", check=False)
        else:
            base.adb("shell", "settings", "put", "system", "font_scale", saved, check=False)
    return obs


RUNNERS = [scenario_pseudo_accented, scenario_pseudo_mirrored, scenario_native_digits, scenario_twelve_twentyfour,
           scenario_targets_48dp, scenario_roles_large_text]


# ---------------------------------------------------------------- the run

def drive():
    ctx = {"shots": [], "width": screen_size()[0], "density": density()}
    saved_12_24 = base.adb("shell", "settings", "get", "system", "time_12_24", check=False).strip()
    results = {}
    base.adb("uninstall", PKG, check=False)
    base.adb("install", "-r", base.DEBUG_APK)
    # Gnomon's own language list holds English only at this phase, and Android applies only listed languages. For this
    # test run the list is overridden on the emulator (the app's manifest and resources are untouched), so the digit
    # scenario can ask for Arabic, Persian, Marathi and Thai without shipping any translation.
    base.adb("shell", "cmd", "locale", "set-app-localeconfig", PKG, "--user", "0", "--locales",
             "en-US,en-XA,ar-XB," + ",".join(DIGIT_BLOCKS), check=False)
    base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    base.launch()
    base.adb("shell", "cmd", "notification", "allow_listener", LISTENER)
    time.sleep(2)
    # Six plain notifications (a control: they start held back) and the five a stand-in app posts that surface cold.
    poster.install(base.adb)
    for i in range(1, 7):
        base.sh("cmd notification post -t 'Plain %d' gnplain%d 'Plain body %d'" % (i, i, i))
    poster.post_surfacing(base.sh)
    relaunch()
    try:
        for name, fn in zip(SCENARIOS, RUNNERS):
            try:
                results[name] = fn(ctx)
            except Exception as e:  # a scenario that cannot run is a failed scenario, with the reason on record
                print("scenario %s raised: %s" % (name, e), file=sys.stderr)
                results[name] = {"ran": False}
    finally:
        base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
        if STATE["mode"] == "system":
            base.adb("shell", "cmd", "locale", "set-locales", "--user", "0", "en-US", check=False)
        if saved_12_24 in ("", "null"):
            base.adb("shell", "settings", "delete", "system", "time_12_24", check=False)
        else:
            base.adb("shell", "settings", "put", "system", "time_12_24", saved_12_24, check=False)
        base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
        poster.uninstall(base.adb)
        base.adb("uninstall", PKG, check=False)
    return results, ctx["shots"]


def evaluate(results):
    """(scenarios that passed, failing check names). Every observation must be exactly True; no observation fails."""
    fails, passed = [], 0
    for name in SCENARIOS:
        obs = results.get(name) or {}
        if obs.get("precondition_ok") is False:
            # The harness could not reach a clean English state: reported apart from a product check that failed.
            bad = [name + ":PRECONDITION_FAIL " + str(obs.get("log", ""))]
        else:
            bad = [name + ":" + k for k, v in obs.items() if k != "log" and v is not True] \
                or ([] if obs and obs.get("ran", True) is not False else [name + ":not_run"])
        fails += bad
        passed += 0 if bad else 1
    return passed, fails


def run():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = base.start_emulator()
    try:
        results, shots = base.run_pinned(drive)
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = evaluate(results)
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "mode": STATE["mode"], "results": results, "shots": shots}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("language set through: " + STATE["mode"], file=sys.stderr)
    print("I18N_E2E_RESULT scenarios=%d pass=%d fails=%d" % (len(SCENARIOS), passed, len(fails)))
    return 0 if not fails else 1


def selftest():
    good = {name: {"a": True, "b": True} for name in SCENARIOS}
    passed, fails = evaluate(good)
    assert passed == len(SCENARIOS) and not fails, "the all-true control must pass"
    caught = 0
    for name in SCENARIOS[:3]:
        bad = copy.deepcopy(good)
        bad[name]["a"] = False
        caught += 1 if evaluate(bad)[1] else 0
    missing = copy.deepcopy(good)
    del missing["targets_48dp"]
    not_run = copy.deepcopy(good)
    not_run["roles_large_text"] = {"ran": False}
    print("I18N_E2E_SELFTEST caught=%d of 3 missing_scenario_caught=%s failed_scenario_caught=%s" % (
        caught, bool(evaluate(missing)[1]), bool(evaluate(not_run)[1])))
    return 0 if caught == 3 and evaluate(missing)[1] and evaluate(not_run)[1] else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
