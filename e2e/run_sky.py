#!/usr/bin/env python3
"""Emulator end to end for the real sky (headless AVD, software rendering).

    run_sky.py run        eight scenarios with the device clock and time zone set by adb (the emulator image is a
                          root-capable build, and only an emulator is ever driven here, never a phone): a Chicago noon in
                          June, an hour either side of the computed Chicago sunset, a Sydney waxing crescent in the
                          evening, the moon at one UTC instant over Sydney and London, a polar-night zone in December, a
                          picked place that differs from the zone by hours, that pick surviving a force stop, and a zone
                          with no table row falling back to the clock sky. Writes e2e/out/sky/results.json with the
                          screenshots for tools/sky_truth_check.py.
    run_sky.py selftest   prove the verdict of this run catches flipped observations

The place is picked through the screen a person uses: the drawer, ERA, PLACE, the search field, a row. Nothing here sets
the place by an intent extra or a debug hook. The home-screen strings must equal the first phase's copy in every
scenario. The expected places and instants come from the judge's own astronomy (tools/sky_truth_check.py).
"""
import copy
import datetime as dt
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tools"))
import run_e2e as base  # noqa: E402  (helpers only; its own run is guarded by __main__)
import run_eras as eras  # noqa: E402  (ui helpers)
import sky_truth_check as truth  # noqa: E402

ROOT = base.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "sky")
eras.OUT = OUT  # eras.shot() writes into its OUT; the sky shots go to their own folder
PKG = base.PKG
FROM_ZONE = "estimated from your time zone"
SET_BY_YOU = "set by you"
NO_PLACE = "No place found"
SCENARIOS = list(range(1, 9))
WANTED = {
    1: ["shot_taken", "home_line_is_p1"],
    2: ["shots_taken", "home_line_is_p1"],
    3: ["shot_taken", "home_line_is_p1"],
    4: ["shots_taken", "home_line_is_p1"],
    5: ["shot_taken", "home_line_is_p1"],
    6: ["zone_place_labelled_estimated", "pick_row_found", "pick_shows_set_by_you", "shots_taken", "home_line_is_p1"],
    7: ["pick_survives_relaunch", "shot_taken", "home_line_is_p1"],
    8: ["place_screen_says_no_place", "shot_taken", "home_line_is_p1"],
}


def utc_ms(y, mo, d, h=0, mi=0):
    return int(dt.datetime(y, mo, d, h, mi, tzinfo=dt.timezone.utc).timestamp() * 1000)


def set_clock(zone, ms):
    """The device clock and zone, then a check that the device agrees to within a minute."""
    base.adb("shell", "settings", "put", "global", "auto_time", "0", check=False)
    base.adb("shell", "settings", "put", "global", "auto_time_zone", "0", check=False)
    base.adb("shell", "cmd", "alarm", "set-timezone", zone, check=False)
    base.adb("shell", "cmd", "alarm", "set-time", str(ms), check=False)
    time.sleep(1.0)
    now = int(base.adb("shell", "date", "+%s").strip())
    if abs(now - ms // 1000) > 90:
        raise RuntimeError("the device clock did not take %s at %d (it reads %d)" % (zone, ms // 1000, now))


def relaunch():
    base.adb("shell", "am", "force-stop", base.PKG, check=False)
    time.sleep(1.0)
    base.launch()
    if not eras.wait_app(base.rid("prompt_bar")):
        raise RuntimeError("the home screen did not come up")
    time.sleep(1.5)


def home_line_is_p1():
    home = eras.dump_app()
    line = next((n["text"] for n in home if n["rid"] == "gnomon_line"), "")
    return any(line == base.S("line_no_access", eras.greeting(h)) for h in eras.device_hours())


def open_place():
    eras.open_picker()
    eras.tap_id("era_place_entry")
    nodes = eras.wait_app(base.rid("place_screen"))
    if not nodes:
        raise RuntimeError("the place screen did not open")
    return nodes


def current_text(nodes):
    return next((n["text"] for n in nodes if n["rid"] == "place_current"), "")


def close_place():
    eras.tap_id("btn_close_place")
    eras.wait_app(lambda ns: not any(n["rid"] == "place_screen" for n in ns))
    eras.close_picker()


def pick_city(name):
    """Type the name into the search field and tap the first row. Returns whether a row was found."""
    eras.tap_id("place_search")
    time.sleep(0.5)
    base.adb("shell", "input", "text", name)
    nodes = eras.wait_app(lambda ns: any(n["rid"] == "place_option_0" for n in ns), 15)
    if not nodes:
        return False
    eras.tap_id("place_option_0")
    return eras.wait_app(lambda ns: SET_BY_YOU in current_text(ns), 15) is not None


def drive():
    original = base.holders()
    try:
        return _drive_body()
    finally:
        if original and original != PKG:
            base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", base.HOME_ROLE, original, check=False)


def _drive_body():
    obs = {n: {} for n in SCENARIOS}
    shots = []

    def keep(scenario, name, zone, ms, place, kind):
        """The home screenshot and the pinned page's, with everything the judge needs to compute what they must show.
        The home panes cover much of the sky; the pinned page draws the same backdrop with almost nothing over it, and
        that is the shot the judge measures the sun and moon on."""
        size = eras.shot(name)
        pinned_name = name.replace(".png", "-pinned.png")
        pinned_size = 0
        node = next((n for n in eras.dump_app() if n["rid"] == "btn_open_pinned"), None)
        if node:
            base.tap(node)
            if eras.wait_app(base.rid("pinned_page"), 15):
                time.sleep(1.5)
                pinned_size = eras.shot(pinned_name)
            base.adb("shell", "input", "keyevent", "4")
            eras.wait_app(base.rid("prompt_bar"), 15)
        shots.append({"file": name, "pinned_file": pinned_name, "scenario": scenario, "zone": zone, "utc_ms": ms, "kind": kind,
                      "place": None if place is None else {"lat": place[0], "lon": place[1]}, "bytes": size,
                      "pinned_bytes": pinned_size})
        return size > 0 and pinned_size > 0

    base.adb("uninstall", PKG, check=False)
    base.adb("install", "-r", base.DEBUG_APK)
    base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", base.HOME_ROLE, PKG, check=False)
    base.adb("shell", "cmd", "notification", "disallow_listener", base.LISTENER, check=False)

    # 1. Chicago, local noon in June (CDT, UTC-5).
    chicago = truth.zone_point("America/Chicago")
    noon = utc_ms(2026, 6, 21, 17)
    set_clock("America/Chicago", noon)
    relaunch()
    obs[1]["shot_taken"] = keep(1, "s1-chicago-noon.png", "America/Chicago", noon, chicago, "sun")
    obs[1]["home_line_is_p1"] = home_line_is_p1()

    # 2. An hour either side of the computed Chicago sunset.
    sunset = truth.sun_event_ms(chicago[0], chicago[1], 2026, 6, 21, -300, rising=False)
    ok = []
    for tag, delta in (("before", -3600000), ("after", 3600000)):
        set_clock("America/Chicago", sunset + delta)
        relaunch()
        ok.append(keep(2, "s2-chicago-sunset-%s.png" % tag, "America/Chicago", sunset + delta, chicago, "sun"))
    obs[2]["shots_taken"] = all(ok)
    obs[2]["home_line_is_p1"] = home_line_is_p1()

    # 3. Sydney, a waxing crescent in the evening (new moon was 2026-03-19; AEDT is UTC+11).
    sydney = truth.zone_point("Australia/Sydney")
    crescent = utc_ms(2026, 3, 22, 8, 30)
    set_clock("Australia/Sydney", crescent)
    relaunch()
    obs[3]["shot_taken"] = keep(3, "s3-sydney-crescent.png", "Australia/Sydney", crescent, sydney, "moon")
    obs[3]["home_line_is_p1"] = home_line_is_p1()

    # 4. The same UTC instant over Sydney and over London, for the moon's side.
    london = truth.zone_point("Europe/London")
    pair = truth.pair_instant(sydney[0], sydney[1], london[0], london[1], utc_ms(2026, 12, 5))
    if pair is None:
        raise RuntimeError("no instant with the moon up over both Sydney and London")
    ok = []
    for zone, point, tag in (("Australia/Sydney", sydney, "sydney"), ("Europe/London", london, "london")):
        set_clock(zone, pair)
        relaunch()
        ok.append(keep(4, "s4-moon-%s.png" % tag, zone, pair, point, "moon"))
    obs[4]["shots_taken"] = all(ok)
    obs[4]["home_line_is_p1"] = home_line_is_p1()

    # 5. A polar-night zone in December: no sun disc at all.
    svalbard = truth.zone_point("Arctic/Longyearbyen")
    polar = utc_ms(2026, 12, 21, 11)
    set_clock("Arctic/Longyearbyen", polar)
    relaunch()
    obs[5]["shot_taken"] = keep(5, "s5-polar-night.png", "Arctic/Longyearbyen", polar, svalbard, "polar")
    obs[5]["home_line_is_p1"] = home_line_is_p1()

    # 6. A picked place that differs from the zone by hours: New York on the clock, Honolulu picked.
    ny = truth.zone_point("America/New_York")
    honolulu = truth.city_point("Honolulu")
    when = utc_ms(2026, 6, 21, 21)
    set_clock("America/New_York", when)
    relaunch()
    nodes = open_place()
    obs[6]["zone_place_labelled_estimated"] = FROM_ZONE in current_text(nodes)
    obs[6]["pick_row_found"] = pick_city("Honolulu")
    obs[6]["pick_shows_set_by_you"] = SET_BY_YOU in current_text(eras.dump_app())
    close_place()
    time.sleep(1.5)
    obs[6]["shots_taken"] = keep(6, "s6-picked-honolulu.png", "America/New_York", when, honolulu, "sun")
    obs[6]["home_line_is_p1"] = home_line_is_p1()

    # 7. The pick survives a force stop and a relaunch.
    relaunch()
    nodes = open_place()
    obs[7]["pick_survives_relaunch"] = SET_BY_YOU in current_text(nodes)
    close_place()
    time.sleep(1.5)
    obs[7]["shot_taken"] = keep(7, "s7-after-relaunch.png", "America/New_York", when, honolulu, "sun")
    obs[7]["home_line_is_p1"] = home_line_is_p1()

    # 8. A zone with no table row: the clock sky, and the place screen says so. Back to the time zone first.
    nodes = open_place()
    eras.tap_id("place_use_zone")
    time.sleep(1.0)
    close_place()
    clock_zone = "Etc/GMT+5"
    fallback = utc_ms(2026, 6, 21, 17)
    set_clock(clock_zone, fallback)
    relaunch()
    nodes = open_place()
    obs[8]["place_screen_says_no_place"] = NO_PLACE in current_text(nodes)
    close_place()
    time.sleep(1.5)
    obs[8]["shot_taken"] = keep(8, "s8-fallback.png", clock_zone, fallback, None, "fallback")
    obs[8]["home_line_is_p1"] = home_line_is_p1()

    base.adb("uninstall", PKG, check=False)
    return obs, shots


def evaluate(obs):
    """(scenarios that passed, failing check names). Every observation must be exactly True; a missing one fails."""
    fails, passed = [], 0
    for n in SCENARIOS:
        bad = ["scenario%d:%s" % (n, k) for k in WANTED[n] if obs.get(n, {}).get(k) is not True]
        fails += bad
        passed += 0 if bad else 1
    return passed, fails


def clear_out():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))


def run():
    clear_out()
    started = time.time()
    proc = base.start_emulator()
    saved = base.save_timezone()
    clock_auto = base.adb("shell", "settings", "get", "global", "auto_time", check=False).strip()
    try:
        obs, shots = drive()
    finally:
        base.restore_timezone(saved)
        if clock_auto in ("0", "1"):
            base.adb("shell", "settings", "put", "global", "auto_time", clock_auto, check=False)
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = evaluate(obs)
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "observations": {str(k): v for k, v in obs.items()}, "shots": shots}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("SKY_E2E_RESULT scenarios=%d pass=%d fails=%d" % (len(SCENARIOS), passed, len(fails)))
    return 0 if not fails else 1


def selftest():
    good = {n: {k: True for k in WANTED[n]} for n in SCENARIOS}
    passed, fails = evaluate(good)
    assert passed == len(SCENARIOS) and not fails, "the all-true control must pass"
    flips = [(1, "home_line_is_p1"), (6, "pick_shows_set_by_you"), (7, "pick_survives_relaunch"), (8, "place_screen_says_no_place")]
    caught = 0
    for n, k in flips:
        bad = copy.deepcopy(good)
        bad[n][k] = False
        caught += 1 if evaluate(bad)[1] else 0
    bad = copy.deepcopy(good)
    del bad[3]["shot_taken"]
    missing = bool(evaluate(bad)[1])
    print("SKY_E2E_SELFTEST caught=%d of %d missing_observation_caught=%s" % (caught, len(flips), missing))
    return 0 if caught == len(flips) and missing else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else selftest() if cmd == ["selftest"] else 2)
