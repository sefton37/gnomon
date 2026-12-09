#!/usr/bin/env python3
"""End to end for the pinned grid and the PHONE button (spec 682).

    run_grid.py run         eight scenarios on the emulator: free placement, swap, pause-to-fold, folder life, the page
                            boundary, unpin leaving a hole, persistence and the version 1 migration, the dial button.
    run_grid.py a11y        five scenarios on the emulator: target sizes, the actions that replace dragging, the mirrored
                            language, the expanded language, large text.
    run_grid.py device      five scenarios on ONE dev phone named in the environment (see e2e/run_e2e.py check_target):
                            real touch, real long-press timing, the real dialer, and the phone's own settings unchanged.
    run_grid.py selftest    prove the verdicts catch flipped observations.

Everything is driven the way a person drives it: long presses, drags and pauses through adb, read back through
uiautomator. A pause at the drop target needs touch events with a hold, so the folder drag is sent as a sequence of
touch events; a drop with no pause is a single drag. The app is never handed its layout by a hook: the stored layout is
written into the app's private settings file (a debug build) with the app stopped, and the real loader reads it. The
stored value is sealed (enc1:), so it is read back through the debug-only layout dump (LayoutDumpReceiver), never from the file.
Every adb call goes through run_e2e.adb, which owns the target guard. Pattern from e2e/run_pinned.py (MIT).
"""
import base64
import copy
import json
import os
import re
import shutil
import sys
import tempfile
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import run_e2e as base  # noqa: E402
import run_pinned as rp  # noqa: E402  (its helpers: dump, wait, seeding, drawer, locale)

OUT = os.path.join(base.ROOT, "e2e", "out", "grid")
PKG = base.PKG
COLUMNS, ROWS = 4, 6
SCENARIOS = ["empty_cell_placement", "swap_without_pause", "pause_makes_folder", "folder_life", "page_boundary",
             "unpin_leaves_a_hole", "persistence_and_migration", "dial_button"]
A11Y = ["targets_48dp", "actions_replace_dragging", "mirrored_language", "expanded_language", "large_text"]
DEVICE = ["device_empty_cell_survives_stop", "device_swap", "device_paused_folder", "device_dial", "device_settings_unchanged"]
HOLD_S = 0.9     # a touch held this long is a long press on any phone
DWELL_S = 1.2    # held over the target this long is past the 450 ms pause, with room for slow adb round trips
ANIM = base.ANIM_KEYS


# ---------------------------------------------------------------- geometry

def grid_of(nodes):
    return rp.find(nodes, "pinned_grid")


def cell_rect(g, cell, rtl=False):
    cw, rh = (g["x2"] - g["x1"]) / COLUMNS, (g["y2"] - g["y1"]) / ROWS
    col = cell % COLUMNS
    col = COLUMNS - 1 - col if rtl else col
    x, y = g["x1"] + col * cw, g["y1"] + (cell // COLUMNS) * rh
    return x, y, x + cw, y + rh


def cell_center(g, cell, rtl=False):
    x1, y1, x2, y2 = cell_rect(g, cell, rtl)
    return int((x1 + x2) / 2), int((y1 + y2) / 2)


def cell_of(g, n, rtl=False):
    cw, rh = (g["x2"] - g["x1"]) / COLUMNS, (g["y2"] - g["y1"]) / ROWS
    col = int((n["cx"] - g["x1"]) / cw)
    col = COLUMNS - 1 - col if rtl else col
    return int((n["cy"] - g["y1"]) / rh) * COLUMNS + col


def occupied(nodes, rtl=False):
    """{cell: node} for every app and folder cell on the page."""
    g = grid_of(nodes)
    if not g:
        return {}
    return {cell_of(g, n, rtl): n for n in nodes if n["rid"] in ("pinned_cell", "folder_cell")}


def box(n):
    return (n["x1"], n["y1"], n["x2"], n["y2"])


def sits_in_cell(g, n, cell, rtl=False):
    """The node's centre is within a fifth of a cell of the cell's centre."""
    cx, cy = cell_center(g, cell, rtl)
    cw, rh = (g["x2"] - g["x1"]) / COLUMNS, (g["y2"] - g["y1"]) / ROWS
    return abs(n["cx"] - cx) <= cw / 5 and abs(n["cy"] - cy) <= rh / 5


# ---------------------------------------------------------------- touch

tevent = rp.tevent
HOLD_S = rp.HOLD_S
DWELL_S = rp.DWELL_S
paused_drag = rp.paused_drag


def quick_drag(src, dst, ms=1000):
    """A drag that lets go the moment it arrives: no pause over the target."""
    base.adb("shell", "input", "draganddrop", str(int(src[0])), str(int(src[1])), str(int(dst[0])), str(int(dst[1])), str(ms))


# ---------------------------------------------------------------- the stored layout

def v2_text(entries):
    """entries: {cell: key | ("F", name, [keys])}; the codec's version 2 text."""
    lines = ["gnomon-layout 2"]
    for cell in sorted(entries):
        e = entries[cell]
        lines.append("A\t%d\t%s" % (cell, e) if isinstance(e, str) else "F\t%d\t%s\t%s" % (cell, e[1], "\t".join(e[2])))
    return "\n".join(lines)


def v1_text(entries):
    lines = ["gnomon-layout 1"]
    for e in entries:
        lines.append("A\t%s" % e if isinstance(e, str) else "F\t%s\t%s" % (e[1], "\t".join(e[2])))
    return "\n".join(lines)


def start_with(ctx, text, era="field16"):
    """Store [text] as the layout, start Gnomon cold and show the pinned page."""
    rp.seed_prefs(era, text)
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(0.8)
    base.launch()
    rp.wait(rp.has("prompt_bar"))
    return rp.go_pinned(ctx["w"], ctx["h"])


def settle(timeout=6, until=None):
    time.sleep(1.0)
    return rp.wait(until or rp.has("pinned_grid"), timeout) or rp.dump()


def close_folder_pane():
    if rp.has("folder_pane")(rp.dump()):
        rp.tap_id("btn_close_folder")
        rp.wait(rp.lacks("folder_pane"))


# ---------------------------------------------------------------- scenarios (run)

def scenario_empty_cell_placement(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2], 7: k[3]}))
    g = grid_of(nodes)
    before = occupied(nodes)
    obs = {"four_icons_start_in_their_stored_cells": sorted(before) == [0, 1, 2, 7] and all(sits_in_cell(g, n, c) for c, n in before.items())}
    quick_drag(cell_center(g, 0), cell_center(g, 21))
    nodes = settle()
    after = occupied(nodes)
    obs["the_icon_sits_at_the_far_empty_cell"] = 21 in after and sits_in_cell(g, after[21], 21)
    obs["the_cell_it_left_is_empty"] = 0 not in after
    obs["nothing_else_moved"] = all(c in after and box(after[c]) == box(before[c]) for c in (1, 2, 7)) and sorted(after) == [1, 2, 7, 21]
    rp.shot("grid-free-cell.png", ctx["shots"], "grid_free", None, nodes)
    obs["moved_to_the_bottom_right_corner"] = False
    quick_drag(cell_center(g, 21), cell_center(g, 23))
    nodes = settle()
    obs["moved_to_the_bottom_right_corner"] = 23 in occupied(nodes) and sits_in_cell(g, occupied(nodes)[23], 23)
    return obs


def scenario_swap_without_pause(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2], 9: k[3]}))
    g = grid_of(nodes)
    before = occupied(nodes)
    quick_drag(cell_center(g, 0), cell_center(g, 9))
    nodes = settle()
    after = occupied(nodes)
    obs = {"the_two_exchange_cells": sorted(after) == sorted(before) and after[0]["desc"] == before[9]["desc"] and after[9]["desc"] == before[0]["desc"]}
    obs["no_folder_was_made"] = not any(n["rid"] == "folder_cell" for n in nodes) and not rp.has("folder_pane")(nodes)
    obs["the_others_did_not_move"] = all(box(after[c]) == box(before[c]) for c in (1, 2))
    return obs


def scenario_pause_makes_folder(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2], 5: ("F", "", [k[3], k[4]])}))
    g = grid_of(nodes)
    before = occupied(nodes)
    ring = {}

    def probe():
        ns = rp.dump()
        ring["seen"] = rp.has("drop_target_ring")(ns)
        if ring["seen"]:
            ring["shot"] = True
            rp.shot("grid-ring.png", ctx["shots"], "grid_ring", None, ns)
        return ns
    ns = paused_drag(cell_center(g, 0), cell_center(g, 1), probe=probe)
    obs = {"a_ring_shows_during_the_pause": bool(ring.get("seen"))}
    nodes = rp.wait(rp.has("folder_pane"), 8) or []
    obs["release_after_the_pause_makes_a_folder_and_opens_it"] = bool(nodes) and len([n for n in nodes if n["rid"] == "folder_member"]) == 2
    close_folder_pane()
    nodes = settle()
    after = occupied(nodes)
    obs["the_folder_is_in_the_target_cell"] = 1 in after and after[1]["rid"] == "folder_cell" and sits_in_cell(g, after[1], 1)
    obs["the_origin_cell_is_empty"] = 0 not in after
    # An app let go at once over the folder it was just next to swaps; and a folder dropped on an app swaps, never nests.
    quick_drag(cell_center(g, 1), cell_center(g, 2))
    nodes = settle()
    after = occupied(nodes)
    folders = [n for n in nodes if n["rid"] == "folder_cell"]
    obs["a_folder_dropped_on_an_app_swaps_and_never_nests"] = (
        len(folders) == 2 and 2 in after and after[2]["rid"] == "folder_cell" and 1 in after and after[1]["rid"] == "pinned_cell"
        and not rp.has("folder_pane")(nodes) and sorted(f["desc"] for f in folders) == sorted(
            [base.P("folder_description", 2, base.S("folder_default_name"), 2)] * 2))
    return obs


def pick_unpinned_row(nodes):
    pinned = {n["desc"] for n in nodes if n["rid"] in ("pinned_cell", "folder_member")}
    rows = [n for n in nodes if n["rid"] == "folder_add_row"]
    return next((r for r in rows if r["desc"] not in pinned), None)


def scenario_folder_life(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({3: ("F", "", [k[0], k[1]]), 4: k[2]}))
    g = grid_of(nodes)
    obs = {}
    base.tap(rp.find(nodes, "folder_cell"))
    nodes = rp.wait(rp.has("folder_pane"), 8) or []
    rp.type_name("Tools")
    obs["the_name_field_takes_a_name"] = rp.has("folder_name_field")(rp.dump())
    nodes = rp.dump()
    obs["add_app_button_is_offered"] = rp.has("btn_folder_add_app")(nodes)
    rp.tap_id("btn_folder_add_app")
    nodes = rp.wait(rp.has("folder_add_list"), 8) or []
    row = pick_unpinned_row(nodes)
    obs["the_picker_lists_apps_to_add"] = bool(row) and len([n for n in nodes if n["rid"] == "folder_add_row"]) >= 3
    rp.shot("grid-folder-picker.png", ctx["shots"], "grid_picker", None, nodes)
    if row:
        base.tap(row)
    nodes = rp.wait(lambda ns: len([n for n in ns if n["rid"] == "folder_member"]) == 3, 8) or []
    obs["an_unpinned_app_joins_and_is_pinned"] = len([n for n in nodes if n["rid"] == "folder_member"]) == 3
    # Remove down to one app: the folder dissolves into the folder's own cell.
    for _ in range(2):
        members = [n for n in rp.dump() if n["rid"] == "folder_member"]
        if not members:
            break
        rp.hold(members[0])
        rp.wait(rp.has("arrange_sheet"))
        rp.tap_id("btn_remove_from_folder")
        time.sleep(1.2)
    nodes = settle()
    after = occupied(nodes)
    obs["the_folder_dissolves_into_its_own_cell"] = 3 in after and after[3]["rid"] == "pinned_cell" and not any(n["rid"] == "folder_cell" for n in nodes)
    # Remove the last: unpin it and the cell is empty.
    if 3 in after:
        rp.hold(after[3])
        rp.wait(rp.has("arrange_sheet"))
        rp.tap_id("btn_unpin")
        nodes = settle()
    obs["removing_the_last_app_leaves_the_cell_empty"] = 3 not in occupied(nodes)
    return obs


def scenario_page_boundary(ctx):
    k = ctx["keys"]
    w, h = ctx["w"], ctx["h"]
    nodes = start_with(ctx, v2_text({0: k[0], 5: k[1]}))
    g = grid_of(nodes)
    before = occupied(nodes)
    # Toward the screen edge the page would turn if the pager were free; the finger lifts outside the grid.
    paused_drag(cell_center(g, 0), (w - 2, cell_center(g, 0)[1]), pause_s=0.6)
    nodes = settle()
    obs = {"a_drag_toward_the_edge_never_turns_the_page": rp.on_pinned(nodes)}
    after = occupied(nodes)
    obs["a_release_outside_the_grid_returns_the_icon"] = sorted(after) == sorted(before) and all(box(after[c]) == box(before[c]) for c in before)
    paused_drag(cell_center(g, 5), (w // 2, 60), pause_s=0.4)
    nodes = settle()
    after = occupied(nodes)
    obs["a_release_above_the_grid_returns_the_icon"] = rp.on_pinned(nodes) and sorted(after) == sorted(before) and all(box(after[c]) == box(before[c]) for c in before)
    return obs


def scenario_unpin_leaves_a_hole(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2], 3: k[3], 5: k[4]}))
    before = occupied(nodes)
    rp.hold(before[1])
    rp.wait(rp.has("arrange_sheet"))
    rp.tap_id("btn_unpin")
    nodes = settle(until=rp.lacks("arrange_sheet"))
    nodes = settle()
    after = occupied(nodes)
    obs = {"the_cell_is_empty": 1 not in after and sorted(after) == [0, 2, 3, 5]}
    obs["every_other_icon_keeps_its_bounds"] = all(c in after and box(after[c]) == box(before[c]) for c in (0, 2, 3, 5))
    rp.shot("grid-hole.png", ctx["shots"], "grid_hole", None, nodes)
    return obs


DUMP_RECEIVER = "ai.talkingrock.gnomon.debug.LayoutDumpReceiver"


def parse_dump(out):
    """The layout text inside the broadcast's reply (`data="<base64>"`), or "" when there is none."""
    m = re.search(r'data="([A-Za-z0-9+/=]*)"', out or "")
    return base64.b64decode(m.group(1)).decode("utf-8", "replace") if m else ""


def stored_layout():
    """The stored layout as plain text, decrypted by the app's own path and handed over by the debug-only dump receiver."""
    return parse_dump(base.adb("shell", "am", "broadcast", "-n", PKG + "/" + DUMP_RECEIVER, check=False))


def scenario_persistence_and_migration(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v1_text([k[0], ("F", "Work", [k[1], k[2]]), k[3]]))
    g = grid_of(nodes)
    occ = occupied(nodes)
    obs = {"version_one_loads_in_cells_zero_up_in_order": sorted(occ) == [0, 1, 2] and occ[1]["rid"] == "folder_cell"
           and occ[1]["desc"] == base.P("folder_description", 2, "Work", 2) and occ[0]["rid"] == "pinned_cell" and occ[2]["rid"] == "pinned_cell"}
    obs["loading_alone_leaves_the_old_text_in_place"] = "gnomon-layout 1" in stored_layout()
    mover = occ[0]["desc"]
    quick_drag(cell_center(g, 0), cell_center(g, 10))
    nodes = settle()
    obs["one_change_rewrites_it_as_version_two"] = stored_layout().startswith("gnomon-layout 2")
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(0.8)
    base.launch()
    rp.wait(rp.has("prompt_bar"))
    nodes = rp.go_pinned(ctx["w"], ctx["h"])
    occ = occupied(nodes)
    obs["after_a_stop_every_icon_is_in_the_same_cell"] = sorted(occ) == [1, 2, 10] and occ[10]["desc"] == mover and sits_in_cell(g, occ[10], 10)
    obs["the_folder_keeps_its_name"] = 1 in occ and occ[1]["desc"] == base.P("folder_description", 2, "Work", 2)
    return obs


def call_state_idle():
    out = base.adb("shell", "dumpsys", "telephony.registry", check=False)
    states = re.findall(r"mCallState=(\d+)", out)
    return bool(states) and all(s == "0" for s in states)


def dialer_package():
    out = base.adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.DIAL")
    for line in reversed(out.splitlines()):
        m = re.match(r"^\s*([\w.]+)/[\w.$]+\s*$", line)
        if m:
            return m.group(1)
    return ""


def foreground_package():
    return base.resumed().split("/")[0]


def dial_from(ctx, where):
    """Tap the dial button on the current page; True when the system dialer, and only it, came to the front."""
    dialer = dialer_package()
    rp.tap_id("btn_dial")
    deadline = time.time() + 12
    front = ""
    while time.time() < deadline:
        front = foreground_package()
        if front == dialer:
            break
        time.sleep(0.8)
    ok = bool(dialer) and front == dialer
    idle = call_state_idle()
    nodes = rp.dump()
    no_dialog = "permissioncontroller" not in front and "permission" not in " ".join(n["text"].lower() for n in nodes)
    back = False
    for _ in range(4):  # the dialer may spend the first Back on its own screen
        base.adb("shell", "input", "keyevent", "4")
        time.sleep(1.5)
        if foreground_package() == PKG:
            back = True
            break
    if not back:
        base.launch()
    return ok, idle, no_dialog, back


def scenario_dial_button(ctx):
    k = ctx["keys"]
    start_with(ctx, v2_text({0: k[0]}))
    rp.go_home_page(ctx["w"], ctx["h"])
    rp.wait(rp.on_home, 8)
    nodes = rp.dump()
    obs = {"the_dial_button_is_on_home": rp.has("btn_dial")(nodes)}
    rp.shot("grid-home-dial.png", ctx["shots"], "grid_home", None, nodes)
    ok, idle, no_dialog, back = dial_from(ctx, "home")
    obs.update({"home_button_hands_over_to_the_resolved_dialer": ok, "the_call_state_stays_idle": idle,
                "no_permission_dialog_appears": no_dialog, "back_returns_to_gnomon": back})
    nodes = rp.go_pinned(ctx["w"], ctx["h"])
    obs["the_pinned_page_has_the_dial_button_too"] = rp.has("btn_dial")(nodes)
    ok2, idle2, no_dialog2, back2 = dial_from(ctx, "pinned")
    obs["pinned_button_hands_over_to_the_resolved_dialer"] = ok2 and idle2 and no_dialog2 and back2
    return obs


RUNNERS = [scenario_empty_cell_placement, scenario_swap_without_pause, scenario_pause_makes_folder, scenario_folder_life,
           scenario_page_boundary, scenario_unpin_leaves_a_hole, scenario_persistence_and_migration, scenario_dial_button]


# ---------------------------------------------------------------- scenarios (a11y)

def sheet_buttons(nodes):
    sheet = rp.find(nodes, "arrange_sheet")
    return {n["rid"] for n in nodes if sheet and n["rid"].startswith("btn_") and rp.inside(sheet, n)}


def scenario_targets_48dp(ctx):
    k = ctx["keys"]
    px = 48 * ctx["dens"] / 160.0
    nodes = start_with(ctx, v2_text({5: ("F", "", [k[0], k[1]]), 6: k[2], 9: k[3]}))
    measured, small, descs = {}, [], []

    def measure(ns, rids, layer=lambda n: True):
        for n in ns:
            if n["rid"] in rids and layer(n):
                measured[n["rid"]] = measured.get(n["rid"], 0) + 1
                w_, h_ = n["x2"] - n["x1"], n["y2"] - n["y1"]
                if w_ < px - 1 or h_ < px - 1:
                    small.append(n["rid"])
                descs.append((n["rid"], n["desc"], n["cls"]))
    measure(nodes, {"btn_dial"})
    rp.hold(occupied(nodes)[6])
    sheet_nodes = rp.wait(rp.has("arrange_sheet"), 8) or []
    measure(sheet_nodes, {"btn_move_earlier", "btn_move_later", "btn_move_up", "btn_move_down"})
    rp.tap_id("btn_close_sheet")
    rp.wait(rp.lacks("arrange_sheet"))
    base.tap(occupied(rp.dump())[5])
    nodes = rp.wait(rp.has("folder_pane"), 8) or []
    measure(nodes, {"btn_folder_add_app"})
    rp.tap_id("btn_folder_add_app")
    nodes = rp.wait(rp.has("folder_add_list"), 8) or []
    measure(nodes, {"folder_add_row"})
    rp.tap_id("btn_folder_add_cancel")
    rp.wait(rp.lacks("folder_add_list"))
    close_folder_pane()
    rp.go_home_page(ctx["w"], ctx["h"])
    rp.wait(rp.on_home, 8)
    nodes = rp.dump()
    measure(nodes, {"btn_dial"})
    named = set(measured)
    obs = {"every_new_control_is_48dp": not small and {"btn_dial", "btn_move_up", "btn_move_down", "btn_move_earlier", "btn_move_later",
                                                       "btn_folder_add_app", "folder_add_row"} <= named}
    obs["every_new_control_exposes_a_button_role"] = bool(descs) and all(c == "android.widget.Button" for r, d, c in descs if r != "folder_add_row") \
        and all(c in ("android.widget.Button", "android.view.View") for r, d, c in descs if r == "folder_add_row")
    plain_descs = [d for r, d, c in descs if r not in ("folder_add_row", "btn_dial")] + [d for r, d, c in descs if r == "btn_dial"][:1]
    obs["descriptions_are_unique_and_natural_case"] = len(set(plain_descs)) == len(plain_descs) and all(d and (d != d.upper() or r == "folder_add_row") for r, d, c in descs)
    obs["dial_description_says_it_opens_the_dialer"] = ("btn_dial", base.S("phone_description"), "android.widget.Button") in descs
    return obs


def scenario_actions_replace_dragging(ctx):
    k = ctx["keys"]
    nodes = start_with(ctx, v2_text({5: ("F", "", [k[0], k[1]]), 6: k[2], 9: k[3]}))
    occ = occupied(nodes)
    obs = {}
    rp.hold(occ[6])
    nodes = rp.wait(rp.has("arrange_sheet"), 8) or []
    app_buttons = sheet_buttons(nodes)
    obs["an_app_sheet_lists_the_four_moves"] = {"btn_move_earlier", "btn_move_later", "btn_move_up", "btn_move_down"} <= app_buttons
    obs["an_app_sheet_lists_new_folder_and_unpin"] = {"btn_new_folder", "btn_unpin"} <= app_buttons and any(b.startswith("btn_add_to_folder_") for b in app_buttons)
    rp.tap_id("btn_close_sheet")
    rp.wait(rp.lacks("arrange_sheet"))
    rp.hold(occupied(rp.dump())[5])
    nodes = rp.wait(rp.has("arrange_sheet"), 8) or []
    folder_buttons = sheet_buttons(nodes)
    obs["a_folder_sheet_lists_rename_and_the_moves"] = {"btn_rename_folder", "btn_move_up", "btn_move_down"} <= folder_buttons
    rp.tap_id("btn_close_sheet")
    rp.wait(rp.lacks("arrange_sheet"))
    # A move by buttons alone reaches the same place a drag would: down one row from cell 6 is cell 10.
    rp.hold(occupied(rp.dump())[6])
    rp.wait(rp.has("arrange_sheet"))
    rp.tap_id("btn_move_down")
    time.sleep(1.0)
    rp.tap_id("btn_close_sheet")
    nodes = settle(until=rp.lacks("arrange_sheet"))
    nodes = settle()
    occ = occupied(nodes)
    obs["move_down_by_button_lands_one_row_lower"] = 10 in occ and 6 not in occ
    # The actions come from one list: the page builds the sheet and the screen-reader actions from arrangeActions.
    src = open(os.path.join(base.ROOT, "app/src/main/java/ai/talkingrock/gnomon/PinnedPage.kt"), encoding="utf-8").read()
    obs["the_screen_reader_actions_use_the_same_list"] = src.count("arrangeActions(layout, target)") >= 2 and "customActions" in src
    return obs


def scenario_mirrored_language(ctx):
    k = ctx["keys"]
    w, h = ctx["w"], ctx["h"]
    start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2], 4: k[3]}))
    rp.set_app_locale("ar-XB")
    rp.reveal_pinned(w, h, rtl=True)
    nodes = rp.wait(rp.on_pinned, 8) or []
    time.sleep(0.8)
    nodes = rp.dump()
    g = grid_of(nodes)
    occ = occupied(nodes, rtl=True)
    obs = {"the_pinned_page_opens": rp.on_pinned(nodes)}
    obs["cell_zero_is_at_the_end_side"] = sorted(occ) == [0, 1, 2, 4] and occ[0]["cx"] > occ[1]["cx"] > occ[2]["cx"] and occ[0]["cx"] > w / 2
    obs["cell_four_is_in_the_first_column_of_row_two_at_the_end_side"] = 4 in occ and occ[4]["cx"] == occ[0]["cx"] and occ[4]["cy"] > occ[0]["cy"]
    dial = rp.find(nodes, "btn_dial")
    obs["the_dial_button_is_on_screen"] = bool(dial) and 0 <= dial["x1"] and dial["x2"] <= w and 0 <= dial["y1"] and dial["y2"] <= h
    rp.shot("a11y-grid-rtl.png", ctx["shots"], "grid_rtl", None, nodes)
    rp.clear_app_locale()
    return obs


def scenario_expanded_language(ctx):
    k = ctx["keys"]
    w, h = ctx["w"], ctx["h"]
    start_with(ctx, v2_text({0: k[0], 1: ("F", "", [k[1], k[2]]), 7: k[3]}))
    rp.set_app_locale("en-XA")
    nodes = rp.go_pinned(w, h)
    time.sleep(0.8)
    nodes = rp.dump()
    dial = rp.find(nodes, "btn_dial")
    obs = {"nothing_is_clipped_on_the_pinned_page": not rp.labels_unclipped(nodes, w, h) and bool(dial)}
    obs["the_dial_button_is_whole_and_48dp"] = bool(dial) and 0 <= dial["x1"] and dial["x2"] <= w and (dial["y2"] - dial["y1"]) >= 48 * ctx["dens"] / 160.0 - 1
    obs["the_dial_button_keeps_its_own_row_space"] = bool(dial) and all(
        not (rp.inside(dial, n) is False and n["rid"] in ("prompt_bar", "btn_open_home") and n["x1"] < dial["x2"] and n["x2"] > dial["x1"] and n["y1"] < dial["y2"] and n["y2"] > dial["y1"])
        for n in nodes)
    rp.shot("a11y-grid-expanded.png", ctx["shots"], "grid_expanded", None, nodes)
    rp.go_home_page(w, h)
    rp.wait(rp.on_home, 8)
    nodes = rp.dump()
    obs["nothing_is_clipped_on_home"] = not rp.labels_unclipped(nodes, w, h) and rp.has("btn_dial")(nodes)
    rp.clear_app_locale()
    return obs


def scenario_large_text(ctx):
    k = ctx["keys"]
    w, h = ctx["w"], ctx["h"]
    saved = base.adb("shell", "settings", "get", "system", "font_scale", check=False).strip()
    obs = {}
    try:
        start_with(ctx, v2_text({0: k[0], 1: k[1]}))
        # A short window, so that six rows at large text are taller than the screen: more density, fewer dp.
        base.adb("shell", "wm", "density", str(int(ctx["dens"] * 1.4)))
        base.adb("shell", "settings", "put", "system", "font_scale", "2.0")
        base.adb("shell", "am", "force-stop", PKG)
        time.sleep(0.8)
        base.launch()
        rp.wait(rp.has("prompt_bar"))
        nodes = rp.go_pinned(w, h)
        g = grid_of(nodes)
        dial = rp.find(nodes, "btn_dial")
        obs["the_dial_button_stays_reachable"] = bool(dial) and 0 <= dial["x1"] and dial["x2"] <= w and 0 <= dial["y1"] and dial["y2"] <= h
        first_h = g["y2"] - g["y1"] if g else 0
        # The grid's own box is clipped to the window, so it is shorter than six full rows when the page scrolls.
        scale = ctx["dens"] * 1.4 / 160.0
        obs["the_grid_is_taller_than_the_window_so_it_scrolls"] = bool(g) and first_h > 0 and first_h < 6 * 114 * scale - 1
        # Scroll the grid up: the clipped part of it now shows, so the bounds of the first cell change.
        before = rp.find(nodes, "pinned_cell")
        rp.scroll_page(w, h, up=True)
        time.sleep(1.0)
        nodes2 = rp.dump()
        after = rp.find(nodes2, "pinned_cell")
        # The first row either moved or left the window altogether: either way the page scrolled.
        obs["the_grid_scrolls"] = bool(before) and (after is None or after["y1"] != before["y1"])
        rp.scroll_page(w, h, up=False)
        time.sleep(0.8)
        # Button moves reach a cell that is off screen: five rows down is cell 20, whatever the window shows.
        nodes = rp.dump()
        cell = rp.find(nodes, "pinned_cell")
        rp.hold(cell)
        rp.wait(rp.has("arrange_sheet"))
        reached = True
        for _ in range(5):
            if not rp.has("btn_move_down")(rp.dump()):
                reached = False
                break
            rp.tap_id("btn_move_down")
            time.sleep(0.9)
        stored = stored_layout()
        obs["a_move_by_buttons_reaches_an_offscreen_cell"] = reached and bool(re.search(r"(^|\n)A\t20\t", stored))
    finally:
        base.adb("shell", "wm", "density", "reset", check=False)
        if saved in ("", "null"):
            base.adb("shell", "settings", "delete", "system", "font_scale", check=False)
        else:
            base.adb("shell", "settings", "put", "system", "font_scale", saved, check=False)
        rp.clear_app_locale()
    return obs


A11Y_RUNNERS = [scenario_targets_48dp, scenario_actions_replace_dragging, scenario_mirrored_language, scenario_expanded_language,
                scenario_large_text]


# ---------------------------------------------------------------- scenarios (device)

def device_settings():
    """The phone's own settings this run could disturb, as they read now."""
    out = {}
    for key in ANIM:
        out[key] = base.adb("shell", "settings", "get", "global", key, check=False).strip()
    out["screen_off_timeout"] = base.adb("shell", "settings", "get", "system", "screen_off_timeout", check=False).strip()
    out["locale"] = base.adb("shell", "getprop", "persist.sys.locale", check=False).strip()
    out["font_scale"] = base.adb("shell", "settings", "get", "system", "font_scale", check=False).strip()
    return out


def wake():
    base.adb("shell", "input", "keyevent", "224", check=False)
    time.sleep(0.8)
    base.adb("shell", "wm", "dismiss-keyguard", check=False)
    base.adb("shell", "input", "keyevent", "82", check=False)


def scenario_device_empty_cell_survives_stop(ctx):
    k = ctx["keys"]
    wake()
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 2: k[2]}))
    g = grid_of(nodes)
    quick_drag(cell_center(g, 0), cell_center(g, 14))
    nodes = settle()
    ok_now = 14 in occupied(nodes) and sits_in_cell(g, occupied(nodes)[14], 14)
    mover = occupied(nodes).get(14, {}).get("desc")
    base.adb("shell", "am", "force-stop", PKG)
    time.sleep(1.0)
    base.launch()
    rp.wait(rp.has("prompt_bar"))
    nodes = rp.go_pinned(ctx["w"], ctx["h"])
    occ = occupied(nodes)
    return {"the_icon_sits_at_the_empty_cell": ok_now, "it_is_in_the_same_cell_after_a_force_stop": sorted(occ) == [1, 2, 14] and occ[14]["desc"] == mover}


def scenario_device_swap(ctx):
    k = ctx["keys"]
    wake()
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 6: k[2]}))
    g = grid_of(nodes)
    before = occupied(nodes)
    quick_drag(cell_center(g, 0), cell_center(g, 6))
    nodes = settle()
    after = occupied(nodes)
    return {"the_two_exchange_cells": sorted(after) == sorted(before) and after[0]["desc"] == before[6]["desc"] and after[6]["desc"] == before[0]["desc"],
            "no_folder_was_made": not any(n["rid"] == "folder_cell" for n in nodes)}


def scenario_device_paused_folder(ctx):
    k = ctx["keys"]
    wake()
    nodes = start_with(ctx, v2_text({0: k[0], 1: k[1], 6: k[2]}))
    g = grid_of(nodes)
    seen = {}
    paused_drag(cell_center(g, 0), cell_center(g, 1), probe=lambda: seen.setdefault("ring", rp.has("drop_target_ring")(rp.dump())))
    nodes = rp.wait(rp.has("folder_pane"), 10) or []
    made = bool(nodes) and len([n for n in nodes if n["rid"] == "folder_member"]) == 2
    close_folder_pane()
    after = occupied(settle())
    return {"a_ring_shows_during_the_pause": bool(seen.get("ring")), "the_paused_release_makes_a_folder": made,
            "the_folder_is_in_the_target_cell": 1 in after and after[1]["rid"] == "folder_cell" and 0 not in after}


def scenario_device_dial(ctx):
    k = ctx["keys"]
    wake()
    start_with(ctx, v2_text({0: k[0]}))
    rp.go_home_page(ctx["w"], ctx["h"])
    rp.wait(rp.on_home, 8)
    ok, idle, no_dialog, back = dial_from(ctx, "home")
    return {"the_real_dialer_opens": ok, "the_call_state_stays_idle": idle, "no_permission_dialog_appears": no_dialog, "back_returns_to_gnomon": back}


def scenario_device_settings_unchanged(ctx):
    return {"animation_scales_locale_timeout_and_font_scale_read_the_same": ctx.get("settings_after") == ctx.get("settings_before")
            and bool(ctx.get("settings_before"))}


DEVICE_RUNNERS = [scenario_device_empty_cell_survives_stop, scenario_device_swap, scenario_device_paused_folder, scenario_device_dial,
                  scenario_device_settings_unchanged]


# ---------------------------------------------------------------- the runs

def pick_keys():
    """Launcher components to pin, Gnomon itself left out; stable order."""
    keys = rp.launcher_components()
    if len(keys) < 12:
        raise RuntimeError("the device holds too few launcher entries: %d" % len(keys))
    return keys


def prepare_device(ctx):
    """Install over the existing build (never removing anything), clear only Gnomon's own data, start it."""
    before = device_settings()
    # The animation scales were already turned off by start_emulator, which saved what they were; that is "before".
    for key, value in base.ANIM_SAVED.items():
        before[key] = value
    ctx["settings_before"] = before
    wake()
    base.adb("install", "-r", base.DEBUG_APK)
    base.adb("shell", "pm", "clear", PKG)
    base.launch()
    rp.wait(rp.has("prompt_bar"))


def drive(names, runners, mode):
    w, h, dens = rp.screen()
    ctx = {"w": w, "h": h, "dens": dens, "shots": []}
    results = {}
    try:
        if mode == "device":
            prepare_device(ctx)
        else:
            rp.prepare(ctx)
            if names is A11Y:
                rp.locale_setup()
        ctx["keys"] = pick_keys()
        for name, fn in zip(names, runners):
            try:
                if name == "device_settings_unchanged":
                    base.restore_animation_scales()
                    ctx["settings_after"] = device_settings()
                results[name] = fn(ctx)
            except Exception as e:  # a scenario that cannot run is a failed scenario, with the reason on record
                print("scenario %s raised: %s" % (name, str(e)[:300]), file=sys.stderr)
                results[name] = {"ran": False}
    finally:
        if mode == "device":
            base.adb("shell", "am", "force-stop", PKG, check=False)
        else:
            base.adb("shell", "cmd", "locale", "set-app-locales", PKG, "--user", "0", check=False)
            rp.finish(ctx)
    return results, ctx


def run_mode(names, runners, label, results_name, mode="emulator"):
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if (f.endswith(".png") and f.startswith("a11y-") == (results_name == "a11y.json")) or f == results_name:
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = base.start_emulator()
    try:
        if mode == "device":
            results, ctx = drive(names, runners, mode)
        else:
            results, ctx = base.run_pinned(lambda: drive(names, runners, mode))
    finally:
        base.restore_animation_scales()
        base.stop_emulator(proc)
    passed, fails = rp.evaluate(names, results)
    with open(os.path.join(OUT, results_name), "w") as fh:
        json.dump({"run_started": started, "results": results, "shots": ctx["shots"], "width": ctx["w"], "height": ctx["h"],
                   "density": ctx["dens"]}, fh, indent=1)
    for k in fails:
        print("FAIL", k, file=sys.stderr)
    tail = " device=listed model=ok serial=redacted" if mode == "device" else ""
    print("%s scenarios=%d pass=%d fails=%d%s" % (label, len(names), passed, len(fails), tail))
    return 0 if not fails else 1


def run():
    return run_mode(SCENARIOS, RUNNERS, "GRID_E2E_RESULT", "results.json")


def run_a11y():
    return run_mode(A11Y, A11Y_RUNNERS, "GRID_A11Y_RESULT", "a11y.json")


def run_device():
    if base.DEVICE_SERIAL_ENV not in os.environ:
        print("DEVICE_SKIPPED: no dev phone is named in the environment; this target does nothing without one")
        return 1
    base.ensure_target()  # the guard decides here, before anything is installed
    if not base.DEVICE_MODE:
        print("DEVICE_SKIPPED: the named target is not a listed dev phone")
        return 1
    return run_mode(DEVICE, DEVICE_RUNNERS, "GRID_DEVICE_RESULT", "device.json", mode="device")


def selftest():
    good = {name: {"a": True, "b": True} for name in SCENARIOS}
    passed, fails = rp.evaluate(SCENARIOS, good)
    assert passed == len(SCENARIOS) and not fails, "the all-true control must pass"
    caught = 0
    for name in SCENARIOS:
        bad = copy.deepcopy(good)
        bad[name]["a"] = False
        caught += 1 if rp.evaluate(SCENARIOS, bad)[1] else 0
    sample = "gnomon-layout 2\nA\t20\tp.a/p.a.M"
    reply = 'Broadcast completed: result=0, data="%s"' % base64.b64encode(sample.encode()).decode()
    dump_ok = parse_dump(reply) == sample and parse_dump("Broadcast completed: result=0") == "" and parse_dump(None) == ""
    print("GRID_E2E_SELFTEST flips_caught=%d of %d dump_parse=%d" % (caught, len(SCENARIOS), int(dump_ok)))
    return 0 if caught == len(SCENARIOS) and dump_ok else 1


if __name__ == "__main__":
    cmd = sys.argv[1:]
    sys.exit(run() if cmd == ["run"] else run_a11y() if cmd == ["a11y"] else run_device() if cmd == ["device"]
             else selftest() if cmd == ["selftest"] else 2)
