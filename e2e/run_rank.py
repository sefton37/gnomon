#!/usr/bin/env python3
"""Emulator end to end for the learned ranking (headless AVD, software rendering). Spec 661.

    run_rank.py run        seven scenarios on the debug build, with real notifications posted by a stand-in app and read
                           by the real listener: a flood with real items, Not important, Always show, persistence, a
                           foreground revoke, Reset learning, and the new screens in both pseudolocales.
                           Writes e2e/out/rank/results.json and screenshots.
    run_rank.py selftest   prove the verdict catches flipped observations

Everything is driven the way a person drives it: taps through adb and uiautomator, the listener granted through the
platform's own notification service. Every adb call goes through run_e2e.adb, which refuses any serial that is not the
emulator, and the emulator settings this run changes (the time zone, the app language, the system language) are saved
first and restored on every path. Nothing here touches a real phone.
Pattern from e2e/run_e2e.py and e2e/run_i18n.py in this repository (MIT).
"""
import copy
import json
import os
import re
import shutil
import sys
import tempfile
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poster  # noqa: E402
import run_e2e as base  # noqa: E402  (helpers only; its own run is guarded by __main__)
import run_i18n as i18n  # noqa: E402

PKG = base.PKG
LISTENER = base.LISTENER
OUT = os.path.join(base.ROOT, "e2e", "out", "rank")
SCENARIOS = ["flood_with_real_items", "not_important_teaches", "always_show_surfaces", "teaching_persists_and_holds_no_text",
             "foreground_revoke_says_no_access", "reset_learning_clears", "new_screens_in_pseudolocales"]
APP = "poster"  # the stand-in app's launcher label, as the home screen shows it
BANNED_WORDS = ("handled", "dealt with")


# ---------------------------------------------------------------- small helpers

def post(tag, **kw):
    base.sh(poster.post_command(tag, **kw))


def shot(name, shots):
    shots.append({"file": name, "bytes": base.screenshot(name)})


def home():
    """Bring Gnomon to the front and read the home screen."""
    base.launch()
    return base.wait_for(base.rid("gnomon_line")) or []


def rows(nodes):
    """(need_row text parts, reason) for each needs-you row, in screen order."""
    out = []
    for r in sorted((n for n in nodes if n["rid"] == "need_row"), key=lambda n: n["y1"]):
        inner = [c for c in nodes if c["text"] and base.inside(r, c)]
        reason = next((c["text"] for c in inner if c["rid"] == "need_reason"), "")
        head = " | ".join(c["text"] for c in inner if c["rid"] != "need_reason")
        out.append((head, reason, r))
    return out


def button_in(nodes, tag, container):
    return next((n for n in nodes if n["rid"] == tag and base.inside(container, n)), None)


def held_count(nodes):
    m = re.match(base.plural_regex("held_back_title"), base.pane_text(nodes, "held_back_pane"))
    return int(m.group(1)) if m else -1


def wait_rows(predicate, timeout=25):
    return base.wait_for(lambda ns: predicate(rows(ns)) and any(n["rid"] == "needs_pane" for n in ns), timeout) or []


def open_held_list():
    base.tap_rid("btn_show_held")
    return base.wait_for(base.rid("held_screen")) or []


def held_rows(nodes):
    out = []
    for r in sorted((n for n in nodes if n["rid"] == "held_row"), key=lambda n: n["y1"]):
        inner = [c for c in nodes if c["text"] and base.inside(r, c)]
        reason = next((c["text"] for c in inner if c["rid"] == "held_reason"), "")
        head = " | ".join(c["text"] for c in inner if c["rid"] != "held_reason")
        out.append((head, reason, r))
    return out


def close_held():
    base.tap_rid("btn_close_held")
    base.wait_for(base.rid("gnomon_line"))


def noimp_line(): return base.S("reason_held_not_important")


def no_access_line(hours):
    return {base.S("line_no_access", base.greeting_for(h)) for h in hours}


def reset_state():
    """Cancel the stand-in app's notifications and the shell's; the learned state is cleared by the scenarios that need it."""
    base.adb("shell", "am", "force-stop", poster.PKG, check=False)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    time.sleep(1)


def learned_file_bytes():
    return base.adb("exec-out", "run-as", PKG, "cat", "no_backup/learner.bin", binary=True, check=False)


def learned_file_listing():
    return base.adb("shell", "run-as", PKG, "ls", "no_backup", check=False)


# ---------------------------------------------------------------- scenarios

def scenario_flood(ctx):
    obs = {}
    reset_state()
    promos = ["deals_a", "deals_b", "price_c"]
    for i in range(1, 17):
        post("sale%d" % i, channel=promos[i % 3], title="Sale %d" % i, text="Everything 50 percent off %d" % i)
    post("ada", channel="chat", person="ada", conv=True, title="ada", text="Lunch at noon?")
    post("bob", channel="chat", person="bob", conv=True, title="bob", text="Call me when you land")
    post("rem", channel="agenda", category="reminder", title="Dentist", text="Tomorrow at three")
    # A MessagingStyle notification the system does not flag as a conversation: held, whatever it looks like.
    post("fake", channel="inbox", person="carol", title="carol", text="You have won a prize", category="msg", reply=True)
    nodes = wait_rows(lambda r: len(r) == 3)
    rs = rows(nodes)
    heads = " ".join(h for h, _, _ in rs)
    obs["only_the_real_items_are_listed"] = len(rs) == 3 and "Sale" not in heads and "prize" not in heads \
        and all(x in heads for x in ("ada", "bob", "Dentist"))
    reasons = [r for _, r, _ in rs]
    obs["every_row_shows_its_reason"] = len(rs) == 3 and all(reasons) and base.S("reason_reminder", APP) in reasons \
        and reasons.count(base.S("reason_conversation", APP)) == 2
    held = held_count(nodes)
    obs["the_flood_is_counted_as_held_back"] = held >= 17
    line = next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "")
    hour = int(base.adb("shell", "date", "+%H").strip())
    obs["gnomon_line_matches"] = line == base.expected_line(hour, 3, held) or line == base.expected_line((hour - 1) % 24, 3, held)
    seen = " ".join(n["text"] + " " + n["desc"] for n in nodes).lower()
    obs["no_handled_wording"] = not any(w in seen for w in BANNED_WORDS)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    shot("01-flood.png", ctx["shots"])
    return obs


def scenario_not_important(ctx):
    obs = {}
    reset_state()
    home()
    post("up1", channel="updates", category="event", title="Build", text="Build one finished")
    nodes = wait_rows(lambda r: any("Build one" in h for h, _, _ in r))
    row = next(((h, r, n) for h, r, n in rows(nodes) if "Build one" in h), None)
    obs["event_surfaces_cold"] = row is not None and row[1] == base.S("reason_event", APP)
    for _ in range(2):
        nodes = base.dump()
        row = next(((h, r, n) for h, r, n in rows(nodes) if "Build one" in h), None)
        if row is None:
            break
        btn = button_in(nodes, "btn_not_important", row[2])
        if btn:
            base.tap(btn)
            time.sleep(1.2)
    nodes = wait_rows(lambda r: not any("Build one" in h for h, _, _ in r))
    obs["two_taps_move_it_off_the_list"] = bool(nodes) and not any("Build one" in h for h, _, _ in rows(nodes))
    listed = open_held_list()
    hr = next(((h, r, n) for h, r, n in held_rows(listed) if "Build one" in h), None)
    obs["it_is_in_the_held_list_with_its_reason"] = hr is not None and hr[1] == noimp_line()
    shot("02-held-list.png", ctx["shots"])
    close_held()
    post("up2", channel="updates", category="event", title="Build", text="Build two finished")
    time.sleep(2.5)
    nodes = base.dump()
    obs["the_next_post_of_that_channel_is_held"] = not any("Build two" in h for h, _, _ in rows(nodes)) and held_count(nodes) >= 2
    return obs


def scenario_always_show(ctx):
    obs = {}
    reset_state()
    home()
    post("o1", channel="orders", title="Shipped", text="Your parcel is on its way")
    time.sleep(2.5)
    nodes = base.dump()
    obs["plain_post_starts_held"] = not any("Shipped" in h for h, _, _ in rows(nodes)) and held_count(nodes) >= 1
    listed = open_held_list()
    hr = next(((h, r, n) for h, r, n in held_rows(listed) if "Shipped" in h), None)
    obs["held_reason_is_the_unknown_one"] = hr is not None and hr[1] == base.S("reason_held_unknown")
    if hr:
        btn = button_in(listed, "btn_always_show", hr[2])
        if btn:
            base.tap(btn)
            time.sleep(1.2)
    close_held()
    nodes = wait_rows(lambda r: any("Shipped" in h for h, _, _ in r))
    row = next(((h, r, n) for h, r, n in rows(nodes) if "Shipped" in h), None)
    obs["always_show_surfaces_it"] = row is not None and row[1] == base.S("reason_always_show", APP)
    post("o2", channel="orders", title="Delivered", text="Left at the door")
    nodes = wait_rows(lambda r: any("Delivered" in h for h, _, _ in r))
    obs["the_next_post_of_that_channel_surfaces"] = any("Delivered" in h for h, _, _ in rows(nodes))
    shot("03-always-show.png", ctx["shots"])
    return obs


def scenario_persists(ctx):
    obs = {}
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    home()
    base.adb("shell", "cmd", "notification", "allow_listener", LISTENER, check=False)
    time.sleep(2)
    post("o3", channel="orders", title="Out for delivery", text="Arrives today")
    nodes = wait_rows(lambda r: any("Out for delivery" in h for h, _, _ in r))
    obs["teaching_survives_force_stop"] = any("Out for delivery" in h for h, _, _ in rows(nodes))
    listing = learned_file_listing()
    obs["private_file_exists_in_no_backup"] = "learner.bin" in listing
    data = learned_file_bytes()
    obs["file_is_not_empty_and_is_not_text"] = len(data) > 40
    planted = [b"Shipped", b"parcel", b"Delivered", b"Out for delivery", b"Arrives today", b"Sale", b"50 percent", b"Dentist",
               b"Lunch at noon", b"ada", b"bob", b"orders", b"poster", b"deals_a", b"updates", b"Build"]
    obs["file_holds_none_of_the_posted_text"] = len(data) > 0 and not any(p in data for p in planted)
    return obs


def scenario_revoke(ctx):
    obs = {}
    nodes = home()
    obs["precondition_access_on"] = any(n["rid"] == "needs_pane" for n in nodes) and \
        next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "") not in no_access_line(base.device_hours())
    started = time.time()
    base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER)
    got = None
    deadline = started + 3.0
    while time.time() < deadline:
        nodes = base.dump()
        line = next((n["text"] for n in nodes if n["rid"] == "gnomon_line"), "")
        if line in no_access_line(base.device_hours()):
            got = time.time() - started
            break
        time.sleep(0.2)
    obs["no_access_line_within_three_seconds"] = got is not None
    ctx["revoke_seconds"] = got
    title = base.pane_text(nodes, "needs_pane")
    obs["needs_you_title_is_unknown_not_zero"] = title == base.S("needs_you_unknown_description")
    obs["no_timed_all_clear_claimed"] = not any("as of" in n["text"] for n in nodes)
    shot("04-revoked.png", ctx["shots"])
    base.adb("shell", "cmd", "notification", "allow_listener", LISTENER, check=False)
    time.sleep(2.5)
    nodes = base.wait_for(lambda ns: next((n["text"] for n in ns if n["rid"] == "gnomon_line"), "") not in no_access_line(base.device_hours())
                          and any(n["rid"] == "gnomon_line" for n in ns), 30) or []
    obs["access_returns_after_regrant"] = bool(nodes)
    return obs


def scenario_reset(ctx):
    obs = {}
    nodes = home()
    base.tap_rid("prompt_bar")
    base.wait_for(base.rid("drawer"))
    base.tap_rid("drawer_learned_button")
    nodes = base.wait_for(base.rid("learned_screen")) or []
    lines = [n for n in nodes if n["rid"] == "learned_line"]
    obs["learned_screen_lists_the_pin"] = any(n["text"] == base.S("learned_always_item", APP, "orders") for n in nodes) and len(lines) >= 1
    texts = " ".join(n["text"] for n in nodes)
    obs["learned_text_names_no_notification_text"] = not any(w in texts for w in ("Shipped", "Delivered", "Out for delivery", "parcel"))
    shot("05-learned.png", ctx["shots"])
    base.tap_rid("btn_reset_learning")
    base.wait_for(base.rid("btn_confirm_reset"))
    base.tap_rid("btn_confirm_reset")
    nodes = base.wait_for(base.rid("learned_empty")) or []
    obs["reset_leaves_nothing_listed"] = bool(nodes) and not any(n["rid"] == "learned_line" for n in nodes)
    obs["reset_deletes_the_file"] = "learner.bin" not in learned_file_listing()
    base.tap_rid("btn_close_learned")
    base.adb("shell", "input", "keyevent", "4")
    time.sleep(1)
    home()
    post("o4", channel="orders", title="Order placed", text="Thank you")
    time.sleep(2.5)
    nodes = base.dump()
    obs["the_channel_is_held_again"] = not any("Order placed" in h for h, _, _ in rows(nodes))
    return obs


HELD_BUTTONS = {"btn_close_held", "btn_open_held", "btn_always_show"}
LEARNED_BUTTONS = {"btn_close_learned", "btn_undo", "btn_reset_learning", "btn_confirm_reset", "btn_cancel_reset"}


def clickables_ok(nodes, layer, dpi, names):
    """Every named button inside [layer] is at least 48 dp square and carries a spoken description (its own or one inside it)."""
    need = int(round(48 * dpi / 160.0)) - 1
    bad = []
    for n in nodes:
        if n["rid"] in names and base.inside(layer, n):
            described = bool(n["desc"]) or any(c["desc"] and base.inside(n, c) for c in nodes if c is not n)
            if n["x2"] - n["x1"] < need or n["y2"] - n["y1"] < need or not described:
                bad.append((n["rid"], n["x2"] - n["x1"], n["y2"] - n["y1"], described))
    if bad:
        print("48 dp check failed: need %d px, %s" % (need, bad), file=sys.stderr)
    return not bad, bad


def screens_in_locale(ctx, tag, label):
    obs = {}
    i18n.set_locale(tag)
    home()
    post("x1", channel="orders", title="Xa", text="Xb")
    post("x2", channel="deals_a", title="Xc", text="Xd")
    time.sleep(3)
    nodes = base.dump()
    base.tap_rid("btn_show_held")
    nodes = base.wait_for(base.rid("held_screen")) or []
    layer = next((n for n in nodes if n["rid"] == "held_screen"), None)
    width = i18n.screen_size()[0]
    ok, bad = clickables_ok(nodes, layer, ctx["density"], HELD_BUTTONS) if layer else (False, ["no held screen"])
    obs[label + "_held_list_targets_48dp"] = ok and any(n["rid"] == "btn_close_held" for n in nodes)
    obs[label + "_held_list_inside_the_screen"] = bool(layer) and i18n.within_screen(nodes, width)
    shot("held-%s.png" % label, ctx["shots"])
    base.tap_rid("btn_close_held")
    base.wait_for(base.rid("gnomon_line"))
    base.tap_rid("prompt_bar")
    base.wait_for(base.rid("drawer"))
    base.tap_rid("drawer_learned_button")
    nodes = base.wait_for(base.rid("learned_screen")) or []
    layer = next((n for n in nodes if n["rid"] == "learned_screen"), None)
    ok, bad = clickables_ok(nodes, layer, ctx["density"], LEARNED_BUTTONS) if layer else (False, ["no learned screen"])
    obs[label + "_learned_targets_48dp"] = ok and any(n["rid"] == "btn_reset_learning" for n in nodes)
    obs[label + "_learned_inside_the_screen"] = bool(layer) and i18n.within_screen(nodes, width)
    shot("learned-%s.png" % label, ctx["shots"])
    base.tap_rid("btn_close_learned")
    base.adb("shell", "input", "keyevent", "4")
    return obs


def scenario_pseudolocales(ctx):
    obs = {}
    reset_state()
    try:
        obs.update(screens_in_locale(ctx, "en-XA", "accented"))
        obs.update(screens_in_locale(ctx, "ar-XB", "mirrored"))
    finally:
        i18n.clear_locale()
    return obs


RUNNERS = [scenario_flood, scenario_not_important, scenario_always_show, scenario_persists, scenario_revoke, scenario_reset,
           scenario_pseudolocales]


# ---------------------------------------------------------------- the run

def drive():
    work = tempfile.mkdtemp(prefix="gnomon-poster.")
    ctx = {"shots": [], "density": i18n.density()}
    results = {}
    saved_system_locales = base.adb("shell", "settings", "get", "system", "system_locales", check=False).strip()
    saved_prop_locale = base.adb("shell", "getprop", "persist.sys.locale", check=False).strip()
    try:
        apk = poster.build(work)
        base.adb("uninstall", PKG, check=False)
        base.adb("uninstall", poster.PKG, check=False)
        base.adb("install", "-r", base.DEBUG_APK)
        base.adb("install", "-r", apk)
        base.adb("shell", "pm", "grant", poster.PKG, "android.permission.POST_NOTIFICATIONS")
        base.adb("shell", "cmd", "locale", "set-app-localeconfig", PKG, "--user", "0", "--locales", "en-US,en-XA,ar-XB", check=False)
        base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
        base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
        base.launch()
        base.adb("shell", "cmd", "notification", "allow_listener", LISTENER)
        time.sleep(2)
        for name, fn in zip(SCENARIOS, RUNNERS):
            try:
                results[name] = fn(ctx)
            except Exception as e:  # a scenario that cannot run is a failed scenario, with the reason on record
                print("scenario %s raised: %s" % (name, e), file=sys.stderr)
                results[name] = {"ran": False}
    finally:
        base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
        if i18n.STATE["mode"] == "system":
            base.adb("shell", "cmd", "locale", "set-locales", "--user", "0", "en-US", check=False)
        now_locales = base.adb("shell", "settings", "get", "system", "system_locales", check=False).strip()
        if now_locales != saved_system_locales:
            if saved_system_locales in ("", "null"):
                base.adb("shell", "settings", "delete", "system", "system_locales", check=False)
            else:
                base.adb("shell", "settings", "put", "system", "system_locales", saved_system_locales, check=False)
        if base.adb("shell", "getprop", "persist.sys.locale", check=False).strip() != saved_prop_locale:
            base.adb("shell", "setprop", "persist.sys.locale", saved_prop_locale, check=False)
        base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
        base.adb("shell", "am", "force-stop", poster.PKG, check=False)
        base.adb("uninstall", poster.PKG, check=False)
        base.adb("uninstall", PKG, check=False)
        shutil.rmtree(work, ignore_errors=True)
    return results, ctx


def evaluate(results):
    """(scenarios that passed, failing check names). Every observation must be exactly True."""
    fails, passed = [], 0
    for name in SCENARIOS:
        obs = results.get(name) or {}
        bad = [name + ":" + k for k, v in obs.items() if v is not True] \
            or ([] if obs and obs.get("ran", True) is not False else [name + ":not_run"])
        fails += bad
        passed += 0 if bad else 1
    return passed, fails


def run():
    os.makedirs(OUT, exist_ok=True)
    base.OUT = OUT  # screenshots land in e2e/out/rank
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = base.start_emulator()
    try:
        results, ctx = base.run_pinned(drive)
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = evaluate(results)
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "results": results, "shots": ctx["shots"],
                   "revoke_seconds": ctx.get("revoke_seconds")}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("E2E_RANK passed=%d failed=%d" % (passed, len(SCENARIOS) - passed))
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
    del missing["reset_learning_clears"]
    not_run = copy.deepcopy(good)
    not_run["foreground_revoke_says_no_access"] = {"ran": False}
    print("E2E_RANK_SELFTEST caught=%d of 3 missing_scenario_caught=%s failed_scenario_caught=%s" % (
        caught, bool(evaluate(missing)[1]), bool(evaluate(not_run)[1])))
    return 0 if caught == 3 and evaluate(missing)[1] and evaluate(not_run)[1] else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:] == ["run"] else selftest() if sys.argv[1:] == ["selftest"] else 2)
