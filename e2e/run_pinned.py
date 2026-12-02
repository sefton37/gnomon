#!/usr/bin/env python3
"""Emulator end to end for the home pages (headless AVD, software rendering). Spec 662.

    run_pinned.py run        six scenarios: drawer icons, the swipe between pages (the pinned page is to the right of
                             home: a left swipe brings it up, a right swipe goes back; its ground must match home's),
                             pinning, arranging, folders, and persistence. Writes e2e/out/pinned/results.json and the screenshots the pixel judge reads.
    run_pinned.py a11y       five scenarios: 48 dp targets, roles and long press, the non-swipe route, the mirrored
                             language, the expanded pseudolanguage and large text.
    run_pinned.py perf       cold start with an empty layout and with 24 pins and two folders, in two eras.
    run_pinned.py selftest   prove the verdicts catch flipped observations.

Everything is driven the way a person drives it: taps, long presses, drags and swipes through adb, read back through
uiautomator. The app is never given its layout by an intent or a debug hook. The one exception is the perf run, which
writes a stored layout into the app's private settings file through run-as (a debug build), so the app's real loader
reads it. Every adb call goes through run_e2e.adb, which refuses any serial that is not the emulator; nothing here
touches a real phone. The emulator settings this run changes are saved first and restored on every path.
Pattern from e2e/run_e2e.py, e2e/run_eras.py and e2e/run_i18n.py in this repository (MIT).
"""
import copy
import json
import os
import re
import shutil
import statistics
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import poster  # noqa: E402
import run_e2e as base  # noqa: E402  (helpers only; its own run is guarded by __main__)
import run_eras as eras  # noqa: E402

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tools"))
import pinned_shots  # noqa: E402  (the pixel judge, so the run and the judge share one definition of "same background")

ROOT = base.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "pinned")
PKG = base.PKG
LISTENER = base.LISTENER
HOME_ROLE = base.HOME_ROLE
FILLER = "gnomon.e2e.filler"
FILLER_COUNT = 8
SCENARIOS = ["drawer_icons", "swipe_between_pages", "pin_and_unpin", "arrange_by_drag_and_buttons", "folders", "persistence"]
A11Y = ["targets_48dp", "roles_and_long_press", "non_swipe_route", "mirrored_language", "expanded_and_large_text"]
ERA_LABELS = {era: base.S("era_%s_label" % era) for era in ("field16", "phosphor70")}
COLD_BUDGET_MS = 1500
COLD_DELTA_MS = 150
PREFS_FILE = "shared_prefs/gnomon_era.xml"


# ---------------------------------------------------------------- device helpers

def dump():
    """Every node of the app's own window: text, description, id, class, flags and bounds."""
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
                          "long": n.get("long-clickable") == "true",
                          "x1": x1, "y1": y1, "x2": x2, "y2": y2, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2})
    return nodes


def wait(pred, timeout=15, step=0.8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        nodes = dump()
        if pred(nodes):
            return nodes
        time.sleep(step)
    return None


def has(name):
    return lambda nodes: any(n["rid"] == name for n in nodes)


def lacks(name):
    return lambda nodes: not any(n["rid"] == name for n in nodes)


def find(nodes, rid, desc=None, text=None):
    for n in nodes:
        if n["rid"] == rid and (desc is None or n["desc"] == desc) and (text is None or n["text"] == text):
            return n
    return None


def tap_id(name, timeout=15):
    nodes = wait(has(name), timeout)
    if not nodes:
        raise RuntimeError("no node with id " + name)
    base.tap(find(nodes, name))


def hold(node, ms=900):
    """A long press with no movement."""
    base.adb("shell", "input", "swipe", str(node["cx"]), str(node["cy"]), str(node["cx"]), str(node["cy"]), str(ms))


def drag(src, dst_x, dst_y, ms=1000):
    """Press and hold the node, then drag to a point. input draganddrop does the press, the wait and the move."""
    base.adb("shell", "input", "draganddrop", str(src["cx"]), str(src["cy"]), str(dst_x), str(dst_y), str(ms))


def tevent(kind, x, y):
    base.adb("shell", "input", "motionevent", kind, str(int(x)), str(int(y)))


HOLD_S = 0.9     # a touch held this long is a long press
DWELL_S = 1.2    # held over the target this long is past the 450 ms pause, with room for slow adb round trips


def paused_drag(src, dst, pause_s=DWELL_S, probe=None, release=True, back_to=None):
    """Press and hold at [src] (a long press), move to [dst], hold there for [pause_s], run [probe] with the finger still
    down, then lift (at [back_to] when given, for instance off the grid so the release changes nothing)."""
    (sx, sy), (dx, dy) = src, dst
    tevent("DOWN", sx, sy)
    time.sleep(HOLD_S)
    for i in (1, 2, 3):
        tevent("MOVE", sx + (dx - sx) * i // 4, sy + (dy - sy) * i // 4)
    tevent("MOVE", dx, dy)
    time.sleep(pause_s)
    seen = probe() if probe else None
    if back_to:
        tevent("MOVE", back_to[0], back_to[1])
        time.sleep(0.3)
    if release:
        end = back_to or dst
        tevent("UP", end[0], end[1])
    return seen


def fold(src, dst):
    """Make a folder: hold [src] over [dst] past the pause, then let go. Both are nodes."""
    paused_drag((src["cx"], src["cy"]), (dst["cx"], dst["cy"]))


def screen():
    out = base.adb("shell", "wm", "size")
    w, h = map(int, re.search(r"(\d+)x(\d+)", out.splitlines()[-1]).groups())
    dens = int(re.findall(r"(\d+)", base.adb("shell", "wm", "density").splitlines()[-1])[-1])
    return w, h, dens


def swipe_x(frac_from, frac_to, w, h):
    base.adb("shell", "input", "swipe", str(int(w * frac_from)), str(h // 2), str(int(w * frac_to)), str(h // 2), "250")


def reveal_pinned(w, h, rtl=False):
    """The finger swipe that brings up the pinned page, which sits after home: right to left in a left-to-right language,
    left to right in a right-to-left one. It starts at 70 or 30 percent of the width to stay clear of the back edge."""
    if rtl:
        swipe_x(0.30, 0.90, w, h)
    else:
        swipe_x(0.70, 0.10, w, h)


def back_to_home_swipe(w, h, rtl=False):
    """The opposite finger swipe, back to home."""
    if rtl:
        swipe_x(0.70, 0.10, w, h)
    else:
        swipe_x(0.30, 0.90, w, h)


def go_home_page(w, h, rtl=False):
    """The finger move that returns to home (the same as back_to_home_swipe), named without the verb for drivers that must not hold it."""
    back_to_home_swipe(w, h, rtl)


def scroll_page(w, h, up=True):
    """A vertical finger move across the middle of the screen: up scrolls a list toward its end."""
    a, b = (0.70, 0.25) if up else (0.25, 0.70)
    base.adb("shell", "input", "swipe", str(w // 2), str(int(h * a)), str(w // 2), str(int(h * b)), "400")


def screencap():
    from PIL import Image
    import io
    return Image.open(io.BytesIO(base.adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")


def on_home(nodes):
    return any(n["rid"] == "led_clock" for n in nodes) and not any(n["rid"] == "pinned_page" for n in nodes)


def on_pinned(nodes):
    return any(n["rid"] == "pinned_page" for n in nodes) and not any(n["rid"] == "led_clock" for n in nodes)


def cold_launch():
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    base.launch()
    wait(has("prompt_bar"))


def go_pinned(w, h, rtl=False):
    nodes = dump()
    if on_pinned(nodes):
        return nodes
    reveal_pinned(w, h, rtl)
    return wait(on_pinned, 8) or []


def cells(nodes):
    """The cells of the pinned page in reading order, as (kind, description)."""
    cs = [n for n in nodes if n["rid"] in ("pinned_cell", "folder_cell")]
    cs.sort(key=lambda n: (n["y1"] // 100, n["x1"]))
    return cs


def order(nodes):
    return [n["desc"] for n in cells(nodes)]


def drawer_rows(nodes):
    rows = [n for n in nodes if n["rid"] == "app_row"]
    rows.sort(key=lambda n: n["y1"])
    return rows


def open_drawer():
    tap_id("prompt_bar")
    return wait(lambda ns: has("drawer")(ns) and len(drawer_rows(ns)) >= 5, 15) or []


def close_drawer():
    tap_id("btn_close_drawer")
    wait(lacks("drawer"))


def pin_visible_row(index):
    """Open the drawer, long-press the index-th visible row, tap Pin, close the drawer; return the row's label."""
    nodes = open_drawer()
    row = drawer_rows(nodes)[index]
    label = row["text"]
    hold(row)
    tap_id("btn_pin_app")
    wait(lacks("pin_menu"))
    close_drawer()
    return label


def scroll_drawer_to(label, tries=8):
    nodes = dump()
    for _ in range(tries):
        row = find(nodes, "app_row", text=label)
        if row and row["y2"] < screen()[1] - 220:
            return row
        base.adb("shell", "input", "swipe", "540", "1900", "540", "900", "300")
        time.sleep(0.6)
        nodes = dump()
    raise RuntimeError("the drawer never showed " + label)


def pin_by_label(label):
    open_drawer()
    row = scroll_drawer_to(label)
    hold(row)
    tap_id("btn_pin_app")
    wait(lacks("pin_menu"))
    close_drawer()


def shot(name, shots, kind, era=None, nodes=None):
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, name)
    with open(path, "wb") as fh:
        fh.write(base.adb("exec-out", "screencap", "-p", binary=True))
    entry = {"file": name, "kind": kind, "era": era, "bytes": os.path.getsize(path)}
    if nodes is not None:
        entry["nodes"] = [{k: n[k] for k in ("rid", "text", "desc", "x1", "y1", "x2", "y2")} for n in nodes
                          if n["rid"] in ("app_row", "app_icon", "pinned_cell", "folder_cell", "folder_member", "prompt_bar",
                                          "btn_open_home", "pinned_page", "folder_pane", "drawer", "btn_dial", "pinned_grid",
                                          "drop_target_ring")]
    shots.append(entry)


# ---------------------------------------------------------------- the stand-in apps that fill the drawer

FILLER_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="%s">
    <application android:label="Zz filler" android:allowBackup="false">
        <activity android:name=".Nowhere" android:exported="true" />
%s    </application>
</manifest>
"""
FILLER_ALIAS = """        <activity-alias android:name=".A%d" android:targetActivity=".Nowhere" android:label="Zz %d" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity-alias>
"""
FILLER_JAVA = "package %s;\n\nimport android.app.Activity;\n\npublic class Nowhere extends Activity {\n}\n"


def build_filler(work):
    """One package with several launcher entries, so the drawer holds enough distinct apps for a 24 slot page."""
    src = os.path.join(work, "src", *FILLER.split("."))
    os.makedirs(src, exist_ok=True)
    os.makedirs(os.path.join(work, "classes"), exist_ok=True)
    os.makedirs(os.path.join(work, "dex"), exist_ok=True)
    java = os.path.join(src, "Nowhere.java")
    with open(java, "w", encoding="utf-8") as fh:
        fh.write(FILLER_JAVA % FILLER)
    manifest = os.path.join(work, "AndroidManifest.xml")
    with open(manifest, "w", encoding="utf-8") as fh:
        fh.write(FILLER_MANIFEST % (FILLER, "".join(FILLER_ALIAS % (i, i) for i in range(1, FILLER_COUNT + 1))))
    javac = os.path.join(os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-21-openjdk-amd64"), "bin", "javac")
    poster._run([javac, "--release", "17", "-cp", poster.ANDROID_JAR, "-d", os.path.join(work, "classes"), java])
    classes = [os.path.join(dp, f) for dp, _, fs in os.walk(os.path.join(work, "classes")) for f in fs if f.endswith(".class")]
    poster._run([os.path.join(poster.BUILD_TOOLS, "d8"), "--lib", poster.ANDROID_JAR, "--min-api", "29", "--output",
                 os.path.join(work, "dex"), *classes])
    raw = os.path.join(work, "base.apk")
    poster._run([os.path.join(poster.BUILD_TOOLS, "aapt2"), "link", "-o", raw, "--manifest", manifest, "-I", poster.ANDROID_JAR,
                 "--min-sdk-version", "29", "--target-sdk-version", "35"])
    import zipfile
    with zipfile.ZipFile(raw, "a") as z:
        z.write(os.path.join(work, "dex", "classes.dex"), "classes.dex")
    aligned = os.path.join(work, "aligned.apk")
    poster._run([os.path.join(poster.BUILD_TOOLS, "zipalign"), "-f", "4", raw, aligned])
    final = os.path.join(work, "filler.apk")
    poster._run([os.path.join(poster.BUILD_TOOLS, "apksigner"), "sign", "--ks", poster.DEBUG_KEYSTORE, "--ks-pass", "pass:android",
                 "--out", final, aligned])
    return final


def install_filler():
    work = tempfile.mkdtemp(prefix="gnomon-filler.")
    try:
        base.adb("install", "-r", build_filler(work))
    finally:
        shutil.rmtree(work, ignore_errors=True)


def uninstall_filler():
    base.adb("shell", "am", "force-stop", FILLER, check=False)
    base.adb("uninstall", FILLER, check=False)


def launcher_components():
    """Every launcher component on the device, as the keys a stored layout uses (package/class), Gnomon itself left out."""
    out = base.adb("shell", "cmd", "package", "query-activities", "--brief", "-a", "android.intent.action.MAIN",
                   "-c", "android.intent.category.LAUNCHER")
    keys = []
    for line in out.splitlines():
        line = line.strip()
        if re.fullmatch(r"[\w.$]+/[\w.$]+", line) and not line.startswith(PKG + "/"):
            pkg, cls = line.split("/", 1)
            if cls.startswith("."):
                cls = pkg + cls
            keys.append(pkg + "/" + cls)
    return sorted(set(keys))


# ---------------------------------------------------------------- the stored layout, written the way the app reads it

def layout_text(slots):
    """slots: ("A", key) or ("F", name, [keys]), seated in cells 0 up; the codec's version 2 text, one entry a line."""
    lines = ["gnomon-layout 2"]
    for cell, s in enumerate(slots):
        lines.append("A\t%d\t%s" % (cell, s[1]) if s[0] == "A" else "F\t%d\t%s\t%s" % (cell, s[1], "\t".join(s[2])))
    return "\n".join(lines)


def prefs_xml(era, layout):
    esc = layout.replace("&", "&amp;").replace("<", "&lt;").replace("\t", "&#9;").replace("\n", "&#10;")
    layout_entry = '    <string name="home_layout">%s</string>\n' % esc if layout else ""
    return "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"era\">%s</string>\n%s</map>\n" % (era, layout_entry)


def seed_prefs(era, layout):
    """Write the settings file into the app's private directory with run-as (debug build), the app force-stopped."""
    base.adb("shell", "am", "force-stop", PKG)
    tmp = tempfile.mkdtemp(prefix="gnomon-prefs.")
    try:
        path = os.path.join(tmp, "prefs.xml")
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(prefs_xml(era, layout))
        base.adb("push", path, "/data/local/tmp/gn_prefs.xml")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    base.adb("shell", "run-as", PKG, "mkdir", "-p", "shared_prefs")
    base.adb("shell", "run-as", PKG, "cp", "/data/local/tmp/gn_prefs.xml", PREFS_FILE)
    base.adb("shell", "rm", "-f", "/data/local/tmp/gn_prefs.xml")


def read_prefs():
    return base.adb("shell", "run-as", PKG, "cat", PREFS_FILE, check=False)


# ---------------------------------------------------------------- scenarios (run)

def scenario_drawer_icons(ctx):
    obs = {}
    w, h, dens = ctx["w"], ctx["h"], ctx["dens"]
    nodes = open_drawer()
    rows = drawer_rows(nodes)[:8]
    icons = [n for n in nodes if n["rid"] == "app_icon"]
    px40 = 40 * dens / 160.0 - 2
    held = 0
    for r in rows:
        inside = [i for i in icons if r["x1"] <= i["x1"] and i["x2"] <= r["x2"] and r["y1"] <= i["y1"] and i["y2"] <= r["y2"]]
        held += 1 if inside and (inside[0]["x2"] - inside[0]["x1"]) >= px40 and (inside[0]["y2"] - inside[0]["y1"]) >= px40 else 0
    obs["first_eight_rows_hold_a_40dp_icon"] = len(rows) == 8 and held == 8
    labels = [n["text"] for n in drawer_rows(nodes)]
    obs["drawer_sorted"] = len(labels) >= 5 and labels == sorted(labels, key=str.lower)
    ctx["drawer_labels"] = labels
    shot("drawer-icons.png", ctx["shots"], "drawer", None, nodes)
    # Search narrows the list to labels holding the text.
    base.tap(find(nodes, "drawer_search"))
    base.adb("shell", "input", "text", "Cal")
    time.sleep(1)
    found = [n["text"] for n in drawer_rows(dump())]
    obs["search_filters_by_label"] = bool(found) and all("cal" in t.lower() for t in found) and len(found) < len(labels)
    # Launching: tapping a row starts that app and Gnomon is no longer in front.
    tap_id("btn_close_drawer")
    wait(lacks("drawer"))
    nodes = open_drawer()
    row = next((r for r in drawer_rows(nodes) if r["text"] == "Clock"), drawer_rows(nodes)[0])
    base.tap(row)
    time.sleep(2.5)
    obs["tap_launches_the_app"] = PKG not in base.resumed()
    base.launch()
    wait(has("prompt_bar"))
    return obs


def scenario_swipe_between_pages(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    nodes = dump()
    obs["starts_on_home"] = on_home(nodes) and has("btn_open_pinned")(nodes)
    # The pinned page is to the right of home: a finger moving left to right from home goes nowhere.
    back_to_home_swipe(w, h)
    time.sleep(1.2)
    obs["swipe_right_from_home_does_not_open_pinned"] = on_home(dump())
    # Home and the pinned page wear the same ground: judged in pixels on the margins no pane or cell reaches.
    matched = False
    for _ in range(2):  # a retry only for the sky's ten-minute step falling between the two shots
        time.sleep(0.6)
        home_img = screencap()
        reveal_pinned(w, h)
        nodes = wait(on_pinned, 8) or []
        time.sleep(0.8)
        pinned_img = screencap()
        matched = on_pinned(nodes) and pinned_shots.backdrop_matches(home_img, pinned_img, ctx["dens"])
        if matched:
            break
        back_to_home_swipe(w, h)
        wait(on_home, 8)
    obs["swipe_left_shows_pinned_and_hides_the_clock"] = on_pinned(nodes)
    obs["pinned_background_matches_home"] = matched
    back_to_home_swipe(w, h)
    obs["reverse_swipe_returns_home"] = bool(wait(on_home, 8))
    go_pinned(w, h)
    base.adb("shell", "input", "keyevent", "4")
    obs["back_returns_home"] = bool(wait(on_home, 8))
    go_pinned(w, h)
    tap_id("btn_open_home")
    obs["button_returns_home"] = bool(wait(on_home, 8))
    go_pinned(w, h)
    base.adb("shell", "input", "keyevent", "3")
    time.sleep(1.5)
    obs["home_button_returns_home"] = bool(wait(on_home, 8))
    go_pinned(w, h)
    cold_launch()
    obs["relaunch_starts_on_home"] = on_home(dump())
    return obs


def scenario_pin_and_unpin(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    label = pin_visible_row(0)
    nodes = go_pinned(w, h)
    cell = find(nodes, "pinned_cell", desc=label)
    obs["pinned_app_shows_on_the_page"] = cell is not None
    obs["pinned_page_has_exactly_one_cell"] = len(cells(nodes)) == 1
    if cell:
        hold(cell)
        wait(has("arrange_sheet"))
        tap_id("btn_unpin")
        nodes = wait(lacks("arrange_sheet")) or []
        obs["unpin_removes_the_cell"] = find(dump(), "pinned_cell", desc=label) is None
    else:
        obs["unpin_removes_the_cell"] = False
    # Pinning from the drawer again, then unpinning from the drawer menu.
    pin_visible_row(0)
    nodes = open_drawer()
    hold(drawer_rows(nodes)[0])
    obs["menu_offers_unpin_for_a_pinned_app"] = wait(has("btn_drawer_unpin"), 8) is not None
    tap_id("btn_drawer_unpin")
    wait(lacks("pin_menu"))
    close_drawer()
    obs["drawer_unpin_empties_the_page"] = not cells(go_pinned(w, h))
    obs["empty_page_says_so"] = has("pinned_empty")(dump())
    return obs


def scenario_arrange_by_drag_and_buttons(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    labels = [pin_visible_row(i) for i in range(4)]
    ctx["arrange_labels"] = labels
    nodes = go_pinned(w, h)
    obs["four_pins_in_drawer_order"] = order(nodes) == labels
    cs = cells(nodes)
    # Drag the first onto the fourth and let go at once: no pause, so no folder; the two exchange cells.
    for attempt in range(2):
        drag(cs[0], cs[3]["cx"], cs[3]["cy"])
        time.sleep(1.2)
        nodes = dump()
        if has("folder_pane")(nodes):
            tap_id("btn_close_folder")
        if order(nodes) != labels:
            break
    want = [labels[3], labels[1], labels[2], labels[0]]
    obs["drag_swaps_the_first_and_the_fourth_cell"] = order(nodes) == want
    ctx["order_after_drag"] = order(nodes)
    shot("pinned-arranged.png", ctx["shots"], "pinned_arranged", None, nodes)
    # The same reorder through the buttons alone: the first entry later, twice.
    cs = cells(nodes)
    hold(cs[0])
    wait(has("arrange_sheet"))
    obs["first_entry_has_no_move_earlier"] = not has("btn_move_earlier")(dump())
    tap_id("btn_move_later")
    time.sleep(0.8)
    tap_id("btn_move_later")
    time.sleep(0.8)
    tap_id("btn_close_sheet")
    wait(lacks("arrange_sheet"))
    nodes = dump()
    first = want[0]
    expect = want[1:3] + [first] + want[3:]
    obs["buttons_alone_move_an_entry_two_places_later"] = order(nodes) == expect
    ctx["order_after_buttons"] = order(nodes)
    return obs


def type_name(name):
    nodes = wait(has("folder_name_field"), 8) or []
    f = find(nodes, "folder_name_field")
    if f:
        base.tap(f)
        base.adb("shell", "input", "text", name)
        time.sleep(0.8)


def scenario_folders(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    nodes = go_pinned(w, h)
    before = order(nodes)
    cs = cells(nodes)
    fold(cs[1], cs[0])
    nodes = wait(has("folder_pane"), 8) or []
    obs["a_paused_drop_on_an_app_makes_a_folder_and_opens_its_name_field"] = bool(nodes) and has("folder_name_field")(nodes)
    obs["folder_holds_both_apps"] = len([n for n in nodes if n["rid"] == "folder_member"]) == 2
    type_name("Tools")
    shot("folder-open.png", ctx["shots"], "folder_open", None, dump())
    tap_id("btn_close_folder")
    nodes = wait(lacks("folder_pane")) or dump()
    fc = [n for n in nodes if n["rid"] == "folder_cell"]
    obs["folder_cell_shows_the_typed_name_and_count"] = len(fc) == 1 and fc[0]["desc"] == base.P("folder_description", 2, "Tools", 2)
    obs["page_has_one_slot_fewer"] = len(cells(nodes)) == len(before) - 1
    ctx["folder_state"] = order(nodes)
    # Reopen, remove one app: the folder dissolves to a single app cell.
    base.tap(fc[0])
    nodes = wait(has("folder_pane"), 8) or []
    members = [n for n in nodes if n["rid"] == "folder_member"]
    if members:
        hold(members[0])
        wait(has("arrange_sheet"))
        tap_id("btn_remove_from_folder")
        time.sleep(1.0)
    nodes = dump()
    obs["removing_one_of_two_dissolves_the_folder"] = not any(n["rid"] == "folder_cell" for n in nodes) and \
        len([n for n in nodes if n["rid"] == "pinned_cell"]) == len(before) and not has("folder_pane")(nodes)
    return obs


def scenario_persistence(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    # A folder again, with a name, and a filler app pinned as well, then the era changed through the picker.
    nodes = go_pinned(w, h)
    cs = cells(nodes)
    fold(cs[1], cs[0])
    wait(has("folder_pane"), 8)
    type_name("Tools")
    tap_id("btn_close_folder")
    wait(lacks("folder_pane"))
    pin_by_label("Zz 1")
    base.adb("shell", "input", "keyevent", "4")
    base.launch()
    eras.pick("phosphor70", ERA_LABELS["phosphor70"])
    eras.close_picker()
    nodes = go_pinned(w, h)
    state = order(nodes)
    ctx["persist_state"] = state
    cold_launch()
    nodes = go_pinned(w, h)
    obs["order_folder_and_name_survive_a_force_stop"] = order(nodes) == state and any(d.startswith("Tools, ") for d in state)
    eras.open_picker()
    obs["the_chosen_era_is_unchanged"] = eras.desc_of(eras.dump_app(), "era_current") == ERA_LABELS["phosphor70"]
    eras.close_picker()
    # Disable the filler app: it leaves the page, every other entry stays; enable it again.
    base.adb("shell", "pm", "disable-user", "--user", "0", FILLER)
    base.adb("shell", "am", "start", "-a", "android.settings.SETTINGS")
    time.sleep(2)
    base.launch()
    gone = [d for d in state if d != "Zz 1"]
    nodes = []
    for _ in range(6):
        time.sleep(1.5)
        nodes = go_pinned(w, h)
        if order(nodes) == gone:
            break
    obs["a_disabled_app_leaves_the_page_and_the_rest_stay"] = "Zz 1" in state and order(nodes) == gone
    base.adb("shell", "pm", "enable", FILLER)
    return obs


RUNNERS = [scenario_drawer_icons, scenario_swipe_between_pages, scenario_pin_and_unpin, scenario_arrange_by_drag_and_buttons,
           scenario_folders, scenario_persistence]


# ---------------------------------------------------------------- the era shots for the pixel judge

def era_shots(ctx):
    """A fresh page with five pins and a folder, drawn in two eras: the drawer, the pinned page and an open folder."""
    w, h = ctx["w"], ctx["h"]
    base.adb("shell", "am", "force-stop", PKG)
    seed_prefs("field16", "")
    base.launch()
    wait(has("prompt_bar"))
    labels = [pin_visible_row(i) for i in range(6)]
    nodes = go_pinned(w, h)
    cs = cells(nodes)
    fold(cs[5], cs[4])  # the folder takes cell 4 and leaves cell 5 empty
    wait(has("folder_pane"), 8)
    tap_id("btn_close_folder")
    wait(lacks("folder_pane"))
    nodes = dump()
    grid = find(nodes, "pinned_grid")
    cw, rh = (grid["x2"] - grid["x1"]) / 4, (grid["y2"] - grid["y1"]) / 6

    def center(cell):
        return int(grid["x1"] + (cell % 4 + 0.5) * cw), int(grid["y1"] + (cell // 4 + 0.5) * rh)
    c2 = next(n for n in cells(nodes) if n["rid"] == "pinned_cell" and abs(n["cx"] - center(2)[0]) < cw / 3 and abs(n["cy"] - center(2)[1]) < rh / 3)
    drag(c2, center(14)[0], center(14)[1])  # a free placement: cell 2 is left empty, cell 14 holds the icon
    time.sleep(1.5)
    ctx["grid_facts"] = {"free_cell": 14, "holes": [2, 5], "ring_from": 0, "ring_over": 1}
    ctx["shot_labels"] = labels
    for era in ("field16", "phosphor70"):
        text = read_prefs()
        text = re.sub(r'(<string name="era">)[^<]*(</string>)', r"\g<1>%s\g<2>" % era, text)
        base.adb("shell", "am", "force-stop", PKG)
        tmp = tempfile.mkdtemp(prefix="gnomon-prefs.")
        try:
            path = os.path.join(tmp, "prefs.xml")
            with open(path, "w", encoding="utf-8") as fh:
                fh.write(text)
            base.adb("push", path, "/data/local/tmp/gn_prefs.xml")
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        base.adb("shell", "run-as", PKG, "cp", "/data/local/tmp/gn_prefs.xml", PREFS_FILE)
        base.adb("shell", "rm", "-f", "/data/local/tmp/gn_prefs.xml")
        base.launch()
        wait(has("prompt_bar"))
        time.sleep(0.8)
        shot("%s-home.png" % era, ctx["shots"], "home", era, dump())
        nodes = open_drawer()
        time.sleep(1.0)
        nodes = dump()
        shot("%s-drawer.png" % era, ctx["shots"], "drawer", era, nodes)
        close_drawer()
        nodes = go_pinned(w, h)
        time.sleep(0.8)
        nodes = dump()
        shot("%s-pinned.png" % era, ctx["shots"], "pinned", era, nodes)
        # The ring: hold the first icon over its neighbour past the pause, look, then lead it off the grid and let go (nothing changes).
        grid = find(nodes, "pinned_grid")
        if grid:
            cw, rh = (grid["x2"] - grid["x1"]) / 4, (grid["y2"] - grid["y1"]) / 6
            at = lambda c: (int(grid["x1"] + (c % 4 + 0.5) * cw), int(grid["y1"] + (c // 4 + 0.5) * rh))  # noqa: E731
            paused_drag(at(0), at(1), probe=lambda: shot("%s-ring.png" % era, ctx["shots"], "ring", era, dump()), back_to=(at(0)[0], max(10, grid["y1"] - 60)))
            time.sleep(1.0)
        fc = find(nodes, "folder_cell")
        if fc:
            base.tap(fc)
            wait(has("folder_pane"), 8)
            time.sleep(0.8)
            shot("%s-folder.png" % era, ctx["shots"], "folder", era, dump())
            tap_id("btn_close_folder")
            wait(lacks("folder_pane"))
        back_to_home_swipe(w, h)
        wait(on_home, 8)


# ---------------------------------------------------------------- scenarios (a11y)

def clickable_small(nodes, layer, px):
    """Clickable nodes of one layer that are under 48 dp in either direction (a scrolled-out part of a control is excused
    when the same control is full size elsewhere in the dump)."""
    # A text field is a control too, though the platform does not flag it clickable: it is measured as well.
    cs = [n for n in nodes if (n["clickable"] or n["rid"] in ("folder_name_field", "drawer_search")) and layer(n)]
    small = []
    for n in cs:
        too_small = (n["x2"] - n["x1"]) < px - 1 or (n["y2"] - n["y1"]) < px - 1
        partial = any(m is not n and m["rid"] == n["rid"] and (m["y2"] - m["y1"]) >= px - 1 for m in cs)
        if too_small and not partial:
            small.append(n["rid"] or n["desc"])
    return cs, small


def inside(outer, n):
    return outer["x1"] <= n["x1"] and outer["y1"] <= n["y1"] and outer["x2"] >= n["x2"] and outer["y2"] >= n["y2"]


def seed_for_a11y(ctx):
    """Four pins and a folder through the real screens, so every layer exists to be measured."""
    w, h = ctx["w"], ctx["h"]
    ctx["drawer_labels"] = [r["text"] for r in drawer_rows(open_drawer())]
    close_drawer()
    for i in range(5):
        pin_visible_row(i)
    nodes = go_pinned(w, h)
    cs = cells(nodes)
    fold(cs[4], cs[3])
    wait(has("folder_pane"), 8)
    tap_id("btn_close_folder")
    wait(lacks("folder_pane"))
    return dump()


def collect_layers():
    """Dumps of the drawer, the pinned page, the open folder and the arrange sheet, each with its own layer test."""
    out = {}
    nodes = open_drawer()
    out["drawer"] = (nodes, lambda n: n["rid"] != "prompt_bar")
    close_drawer()
    w, h, _ = screen()
    nodes = go_pinned(w, h)
    out["pinned"] = (nodes, lambda n: True)
    fc = find(nodes, "folder_cell")
    base.tap(fc)
    nodes = wait(has("folder_pane"), 8) or []
    pane = find(nodes, "folder_pane")
    out["folder"] = (nodes, lambda n, p=pane: p is not None and inside(p, n))
    tap_id("btn_close_folder")
    wait(lacks("folder_pane"))
    nodes = dump()
    app_cell = find(nodes, "pinned_cell")
    hold(app_cell)
    nodes = wait(has("arrange_sheet"), 8) or []
    sheet = find(nodes, "arrange_sheet")
    out["sheet"] = (nodes, lambda n, s=sheet: s is not None and inside(s, n))
    tap_id("btn_close_sheet")
    wait(lacks("arrange_sheet"))
    return out


def scenario_targets_48dp(ctx):
    seed_for_a11y(ctx)
    px = 48 * ctx["dens"] / 160.0
    layers = collect_layers()
    obs = {}
    named = set()
    for name, (nodes, layer) in layers.items():
        cs, small = clickable_small(nodes, layer, px)
        if small:
            print("below 48 dp on %s: %s" % (name, small), file=sys.stderr)
        obs["all_clickables_48dp_" + name] = len(cs) >= 3 and not small
        named |= {n["rid"] for n in cs}
    obs["the_named_controls_were_measured"] = {"pinned_cell", "folder_cell", "btn_open_home", "folder_name_field", "folder_member",
                                               "btn_move_later", "btn_unpin", "app_row", "btn_close_sheet"} <= named
    return obs


def scenario_roles_and_long_press(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    nodes = go_pinned(w, h)
    cs = cells(nodes)
    descs = [n["desc"] for n in cs]
    obs["cells_exist"] = len(cs) >= 4
    obs["every_cell_is_long_clickable"] = bool(cs) and all(n["long"] for n in cs)
    obs["every_cell_exposes_a_button_role"] = bool(cs) and all(n["cls"] == "android.widget.Button" for n in cs)
    obs["descriptions_are_unique_and_natural_case"] = len(set(descs)) == len(descs) and all(d and d != d.upper() for d in descs)
    folders = [n for n in cs if n["rid"] == "folder_cell"]
    obs["folder_description_is_name_and_count"] = bool(folders) and all(re.fullmatch(r".+, \d+ apps?", n["desc"]) for n in folders)
    labels = ctx.get("drawer_labels") or []
    apps = [n["desc"] for n in cs if n["rid"] == "pinned_cell"]
    obs["app_description_is_the_app_label"] = bool(apps) and all(d in labels for d in apps)
    return obs


def scenario_non_swipe_route(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    back_to_home_swipe(w, h)
    wait(on_home, 8)
    tap_id("btn_open_pinned")
    obs["the_button_shows_the_pinned_page"] = bool(wait(on_pinned, 8))
    tap_id("btn_open_home")
    obs["the_other_button_returns_home"] = bool(wait(on_home, 8))
    return obs


def locale_setup():
    base.adb("shell", "cmd", "locale", "set-app-localeconfig", PKG, "--user", "0", "--locales", "en-US,en-XA,ar-XB", check=False)


def set_app_locale(tag):
    base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", "--locales", tag, check=False)
    got = base.adb("shell", "cmd", "locale", "get-app-locales", PKG, "--user", "0", check=False)
    if tag.lower() not in got.lower():
        raise RuntimeError("the app language was not accepted: " + got.strip()[:100])
    cold_launch()


def clear_app_locale():
    base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
    cold_launch()


def crop_equal(a_path, b_path, box, tol=3.0):
    from PIL import Image, ImageChops, ImageStat
    a = Image.open(a_path).convert("RGB").crop(box)
    b = Image.open(b_path).convert("RGB").crop(box)
    diff = ImageChops.difference(a, b)
    return max(ImageStat.Stat(diff).mean) <= tol


def plain(text):
    """The text without the invisible direction marks a right-to-left language wraps names in."""
    return "".join(c for c in text if c not in "\u200e\u200f\u061c" and not "\u202a" <= c <= "\u202e" and not "\u2066" <= c <= "\u2069")


def scenario_mirrored_language(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    os.makedirs(OUT, exist_ok=True)
    ltr_path = os.path.join(OUT, "a11y-mirror-ltr.png")
    rtl_path = os.path.join(OUT, "a11y-mirror-rtl.png")
    # The left-to-right page order first, and the home for the clock and sky regions the mirrored run must equal.
    clear_app_locale()
    ltr_order = order(go_pinned(w, h))
    cold_launch()
    ltr_nodes = None
    matched = False
    for _ in range(3):
        ltr_nodes = dump()
        with open(ltr_path, "wb") as fh:
            fh.write(base.adb("exec-out", "screencap", "-p", binary=True))
        set_app_locale("ar-XB")
        rtl_nodes = dump()
        with open(rtl_path, "wb") as fh:
            fh.write(base.adb("exec-out", "screencap", "-p", binary=True))
        a, b = find(ltr_nodes, "led_clock"), find(rtl_nodes, "led_clock")
        if a and b and a["desc"].split()[0] == b["desc"].split()[0]:
            matched = True
            break
        clear_app_locale()
    a, b = find(ltr_nodes, "led_clock"), find(rtl_nodes, "led_clock")
    if not matched:
        set_app_locale("ar-XB")  # the loop ended in the left-to-right language; the swipes below need the mirrored one
    obs["clock_stays_where_it_was"] = bool(a and b and (a["x1"], a["y1"], a["x2"], a["y2"]) == (b["x1"], b["y1"], b["x2"], b["y2"]))
    obs["clock_and_sky_pixels_equal_the_left_to_right_run"] = matched and \
        crop_equal(ltr_path, rtl_path, (a["x1"], a["y1"], a["x2"], a["y2"])) and crop_equal(ltr_path, rtl_path, (0, a["y2"] + 70, w, a["y2"] + 130))
    # In a right-to-left language the pager mirrors: the pinned page is the next page, on the left, so the reveal swipe is
    # the finger moving left to right, the mirror image of the left-to-right one.
    reveal_pinned(w, h, rtl=False)
    time.sleep(1.2)
    obs["the_unmirrored_swipe_does_not_reveal_it"] = on_home(dump())
    reveal_pinned(w, h, rtl=True)
    nodes = wait(on_pinned, 8) or []
    obs["the_mirrored_swipe_reveals_the_pinned_page"] = on_pinned(nodes)
    cs = sorted(cells(nodes), key=lambda n: (n["y1"] // 100, -n["x1"]))
    obs["first_cell_is_at_the_right"] = len(cs) >= 2 and [plain(n["desc"]) for n in cs] == [plain(d) for d in ltr_order] and \
        cs[0]["cx"] > cs[1]["cx"] and cs[0]["cx"] > w / 2
    time.sleep(0.8)
    shot("a11y-pinned-rtl.png", ctx["shots"], "pinned_rtl", None, nodes)
    # The mirrored language draws the same ground on the pinned page as on its home.
    from PIL import Image
    obs["pinned_background_matches_home_in_the_mirrored_language"] = pinned_shots.backdrop_matches(
        Image.open(rtl_path).convert("RGB"), Image.open(os.path.join(OUT, "a11y-pinned-rtl.png")).convert("RGB"), ctx["dens"])
    clear_app_locale()
    return obs


def labels_unclipped(nodes, w, h):
    """No text or description node runs past the screen, and every cell and button label sits inside its container."""
    bad = []
    for n in nodes:
        if (n["text"] or n["desc"]) and (n["x1"] < 0 or n["x2"] > w or n["y1"] < 0 or n["y2"] > h):
            bad.append(n["rid"] or n["desc"][:20])
    return bad


def scenario_expanded_and_large_text(ctx):
    obs = {}
    w, h = ctx["w"], ctx["h"]
    saved = base.adb("shell", "settings", "get", "system", "font_scale", check=False).strip()
    try:
        set_app_locale("en-XA")
        base.adb("shell", "settings", "put", "system", "font_scale", "2.0")
        cold_launch()
        nodes = go_pinned(w, h)
        bad = labels_unclipped(nodes, w, h)
        cs = cells(nodes)
        # A cell's text must stay inside its own cell.
        in_cell = all(any(inside(c, t) or c["x1"] <= t["x1"] < c["x2"] for c in cs) for t in nodes if t["rid"] == "" and t["text"] and t["y1"] > 200 and t["y2"] < h - 300)
        obs["pinned_page_labels_are_not_clipped"] = not bad and len(cs) >= 4 and in_cell
        shot("a11y-pinned-expanded.png", ctx["shots"], "pinned_expanded", None, nodes)
        fc = find(nodes, "folder_cell")
        base.tap(fc)
        nodes = wait(has("folder_pane"), 8) or []
        pane = find(nodes, "folder_pane")
        members = [n for n in nodes if n["rid"] == "folder_member"]
        obs["folder_pane_labels_are_not_clipped"] = bool(pane) and not labels_unclipped(nodes, w, h) and \
            bool(members) and all(pane["x1"] <= m["x1"] and m["x2"] <= pane["x2"] for m in members)
        tap_id("btn_close_folder")
        wait(lacks("folder_pane"))
        nodes = dump()
        hold(find(nodes, "pinned_cell"))
        nodes = wait(has("arrange_sheet"), 8) or []
        sheet = find(nodes, "arrange_sheet")
        obs["arrange_sheet_labels_are_not_clipped"] = bool(sheet) and not labels_unclipped(nodes, w, h)
        seen = set()
        for _ in range(8):
            nodes = dump()
            seen |= {n["rid"] for n in nodes if n["rid"].startswith("btn_") and sheet and inside(sheet, n)}
            if "btn_close_sheet" in seen and "btn_unpin" in seen:
                break
            base.adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.62)), str(w // 2), str(int(h * 0.38)), "300")
            time.sleep(0.6)
        obs["every_arrange_button_is_reachable_by_scrolling"] = {"btn_move_later", "btn_unpin", "btn_close_sheet"} <= seen
        shot("a11y-sheet-expanded.png", ctx["shots"], "sheet_expanded", None, dump())
        if "btn_close_sheet" in seen:
            tap_id("btn_close_sheet")
    finally:
        if saved in ("", "null"):
            base.adb("shell", "settings", "delete", "system", "font_scale", check=False)
        else:
            base.adb("shell", "settings", "put", "system", "font_scale", saved, check=False)
        clear_app_locale()
    return obs


A11Y_RUNNERS = [scenario_targets_48dp, scenario_roles_and_long_press, scenario_non_swipe_route, scenario_mirrored_language,
                scenario_expanded_and_large_text]


# ---------------------------------------------------------------- the runs

def prepare(ctx):
    """A clean install, the listener left off, the home role on Gnomon (so the Home button returns to it), the filler apps."""
    ctx["original_home"] = base.holders()
    base.adb("uninstall", PKG, check=False)
    base.adb("install", "-r", base.DEBUG_APK)
    install_filler()
    base.adb("shell", "cmd", "notification", "disallow_listener", LISTENER, check=False)
    base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, PKG, check=False)
    base.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    base.launch()
    wait(has("prompt_bar"))


def finish(ctx):
    original = ctx.get("original_home")
    if original and original != PKG:
        base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, original, check=False)
    uninstall_filler()
    base.adb("uninstall", PKG, check=False)


def drive_scenarios(names, runners, with_shots=False):
    w, h, dens = screen()
    ctx = {"w": w, "h": h, "dens": dens, "shots": []}
    results = {}
    try:
        prepare(ctx)
        if names is A11Y:
            locale_setup()
        for name, fn in zip(names, runners):
            try:
                results[name] = fn(ctx)
            except Exception as e:  # a scenario that cannot run is a failed scenario, with the reason on record
                print("scenario %s raised: %s" % (name, e), file=sys.stderr)
                results[name] = {"ran": False}
        if with_shots:
            try:
                era_shots(ctx)
            except Exception as e:
                print("era shots raised: %s" % e, file=sys.stderr)
                ctx["shots_failed"] = str(e)
    finally:
        base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
        finish(ctx)
    return results, ctx


def evaluate(names, results):
    """(scenarios that passed, failing check names). Every observation must be exactly True."""
    fails, passed = [], 0
    for name in names:
        obs = results.get(name) or {}
        bad = [name + ":" + k for k, v in obs.items() if k != "log" and v is not True] \
            or ([] if obs and obs.get("ran", True) is not False else [name + ":not_run"])
        fails += bad
        passed += 0 if bad else 1
    return passed, fails


def run_mode(names, runners, label, results_name, with_shots=False):
    os.makedirs(OUT, exist_ok=True)
    # Each mode clears only its own files, so the a11y run does not delete the shots the pixel judge reads.
    mine = results_name == "a11y.json"
    for f in os.listdir(OUT):
        if (f.endswith(".png") and f.startswith("a11y-") == mine) or f == results_name:
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = base.start_emulator()
    try:
        results, ctx = base.run_pinned(lambda: drive_scenarios(names, runners, with_shots))
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = evaluate(names, results)
    if ctx.get("shots_failed"):
        fails.append("era_shots:" + ctx["shots_failed"])
    with open(os.path.join(OUT, results_name), "w") as fh:
        json.dump({"run_started": started, "results": results, "shots": ctx["shots"],
                   "shot_labels": ctx.get("shot_labels"), "grid_facts": ctx.get("grid_facts"), "width": ctx["w"], "height": ctx["h"], "density": ctx["dens"]}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    print("%s scenarios=%d pass=%d fails=%d" % (label, len(names), passed, len(fails)))
    return 0 if not fails else 1


def run():
    return run_mode(SCENARIOS, RUNNERS, "PINNED_E2E_RESULT", "results.json", with_shots=True)


def run_a11y():
    return run_mode(A11Y, A11Y_RUNNERS, "PINNED_A11Y_RESULT", "a11y.json")


# ---------------------------------------------------------------- cold start

def cold_start_ms():
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1.2)
    out = base.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    m = re.search(r"TotalTime:\s*(\d+)", out)
    if not m:
        raise RuntimeError("no TotalTime in: " + out[-200:])
    return int(m.group(1))


def full_layout(keys):
    """24 cells, all taken: three folders (three, two and two apps) and 21 single apps."""
    assert len(keys) >= 28, "the device holds too few launcher entries: %d" % len(keys)
    slots = [("F", "Work", keys[0:3]), ("F", "Play", keys[3:5]), ("F", "Read", keys[5:7])] + [("A", k) for k in keys[7:28]]
    assert len(slots) == 24
    return layout_text(slots)


def perf_drive():
    ctx = {}
    medians = {}
    try:
        ctx["original_home"] = base.holders()
        base.adb("uninstall", PKG, check=False)
        base.adb("install", "-r", base.DEBUG_APK)
        install_filler()
        base.adb("shell", "cmd", "role", "add-role-holder", "--user", "0", HOME_ROLE, PKG, check=False)
        base.launch()
        wait(has("prompt_bar"))
        keys = launcher_components()
        for era in ("phosphor70", "field16"):
            for name, layout in (("empty", ""), ("full24", full_layout(keys))):
                seed_prefs(era, layout)
                cold_start_ms()  # one warm-up start, not counted: the first start after a write reads the file cold
                runs = [cold_start_ms() for _ in range(3)]
                medians[(era, name)] = (int(statistics.median(runs)), runs)
        # The seeded layout was read by the real loader: the stored text is still there after the starts.
        ctx["stored_intact"] = "home_layout" in read_prefs()
    finally:
        finish(ctx)
    return medians, ctx


def perf():
    proc = base.start_emulator()
    try:
        medians, ctx = base.run_pinned(perf_drive)
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    ok = bool(ctx.get("stored_intact"))
    for (era, name), (median, runs) in sorted(medians.items()):
        print("PINNED_COLD era=%s layout=%s median_ms=%d runs=3" % (era, name, median))
        print("  runs: %s" % runs, file=sys.stderr)
        ok = ok and median <= COLD_BUDGET_MS
    for era in ("phosphor70", "field16"):
        ok = ok and medians[(era, "full24")][0] - medians[(era, "empty")][0] <= COLD_DELTA_MS
    if ok:
        print("PINNED_PERF_OK budget_ms=%d delta_ms=%d" % (COLD_BUDGET_MS, COLD_DELTA_MS))
    return 0 if ok else 1


# ---------------------------------------------------------------- selftest

def selftest():
    good = {name: {"a": True, "b": True} for name in SCENARIOS}
    passed, fails = evaluate(SCENARIOS, good)
    assert passed == len(SCENARIOS) and not fails, "the all-true control must pass"
    caught = 0
    for name in SCENARIOS:
        bad = copy.deepcopy(good)
        bad[name]["a"] = False
        caught += 1 if evaluate(SCENARIOS, bad)[1] else 0
    missing = copy.deepcopy(good)
    del missing["folders"]
    not_run = copy.deepcopy(good)
    not_run["persistence"] = {"ran": False}
    truthy = copy.deepcopy(good)
    truthy["swipe_between_pages"]["a"] = 1  # a truthy value that is not True must not pass
    a11y_good = {name: {"a": True} for name in A11Y}
    a11y_bad = copy.deepcopy(a11y_good)
    a11y_bad["mirrored_language"]["a"] = False
    print("PINNED_E2E_SELFTEST flips_caught=%d of %d missing=%s not_run=%s truthy=%s a11y=%s" % (
        caught, len(SCENARIOS), bool(evaluate(SCENARIOS, missing)[1]), bool(evaluate(SCENARIOS, not_run)[1]),
        bool(evaluate(SCENARIOS, truthy)[1]), bool(evaluate(A11Y, a11y_bad)[1]) and not evaluate(A11Y, a11y_good)[1]))
    ok = caught == len(SCENARIOS) and evaluate(SCENARIOS, missing)[1] and evaluate(SCENARIOS, not_run)[1] and evaluate(SCENARIOS, truthy)[1]
    return 0 if ok else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else run_a11y() if cmd == ["a11y"] else perf() if cmd == ["perf"]
             else selftest() if cmd == ["selftest"] else 2)
