#!/usr/bin/env python3
"""Emulator end to end for THE PLAY (spec S31 / K1), headless AVD, software rendering.

    run_play.py run     prints E2E_PLAY_RESULT pass=<0|1> fails=<n> steps=<n>; exits non-zero on any failed step

One real path, in order: open THE PLAY, deliver an ACTION_SEND share, see it counted in the staging banner, Keep it, export it
through the system file dialog (SAF, no permission), forget it. Screenshots for the owner's review go to e2e/out/play/. The app is
driven only through adb and uiautomator, the way run_chat_e2e.py drives the chat. No model is needed: the Play opens from the
chat screen's button without one.

The screen's contract with this script (test tags, set by the Compose code; the labels come from string resources):
    btn_open_play                        on the chat screen, where "What Gnomon knows" was
    play_screen                          the root of THE PLAY (inside SecureScreen)
    play_tab_story play_tab_acts play_tab_people play_tab_now         the four tabs and nothing else
    play_staging_banner                  only while proposals are pending; its text holds the count; a tap opens the review list
    play_proposal_text                   one pending proposal's words, with play_btn_keep, play_btn_edit and play_btn_drop under it
    play_fact_text                       one Your Story card's words (STORY tab)
    play_btn_export                      footer; opens the choice play_export_json / play_export_md, each opening the file dialog
    play_btn_forget                      footer; enters forget mode, where each card shows play_card_forget; a tap on it asks
                                         for play_btn_forget_confirm
    (no play_btn_workshop: WORKSHOP is K3)
Exported files are named gnomon-play*.json and gnomon-play*.md and land in the folder the dialog opens in (Downloads).
"""
import os
import re
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import run_chat_e2e as c  # noqa: E402  (boot, the AVD choice) and, through it, run_e2e as e
import run_e2e as e  # noqa: E402

OUT = os.path.join(e.ROOT, "e2e", "out", "play")
PKG = e.PKG
SHARED = "Parking is behind the library level 2 zxqplayshare"
SHOTS = ["01-play-open.png", "02-staging-banner.png", "03-review-proposal.png", "04-kept-in-story.png", "05-export-dialog.png", "06-forgotten.png"]
TABS = ["play_tab_story", "play_tab_acts", "play_tab_people", "play_tab_now"]
DOWNLOADS = "/sdcard/Download"


def send_share(text):
    e.adb("shell", "am", "start", "-a", "android.intent.action.SEND", "-t", "text/plain",
          "--es", "android.intent.extra.TEXT", "'%s'" % text, "-n", PKG + "/.MainActivity")
    time.sleep(2.5)


def open_play():
    """From wherever the app is: home, chat, the Play. True when THE PLAY is on screen."""
    if e.wait_for(e.rid("play_screen"), 3):
        return True
    if not e.wait_for(e.rid("btn_open_play"), 3):
        if e.wait_for(e.rid("chat_button"), 15):
            e.tap_rid("chat_button")
    if not e.wait_for(e.rid("btn_open_play"), 30):
        return False
    e.tap_rid("btn_open_play")
    return bool(e.wait_for(e.rid("play_screen"), 30))


def save_in_dialog():
    """The system file dialog is up (ACTION_CREATE_DOCUMENT): press its save button."""
    def save_node(nodes):
        return next((n for n in nodes if n["text"].strip().lower() == "save"), None)
    nodes = e.wait_for(lambda ns: save_node(ns) is not None, 30)
    if not nodes:
        return False
    e.screenshot(SHOTS[4])
    e.tap(save_node(nodes))
    time.sleep(2.5)
    return True


def exported(ext):
    out = e.sh("ls %s" % DOWNLOADS, check=False)
    names = [n for n in out.split() if n.startswith("gnomon-play") and n.endswith(ext)]
    if not names:
        return ""
    return e.sh("cat '%s/%s'" % (DOWNLOADS, names[-1]), check=False)


def requested_permissions():
    out = e.adb("shell", "dumpsys", "package", PKG, check=False)
    m = re.search(r"requested permissions:\n((?:\s+\S.*\n)*)", out)
    return [l.strip() for l in (m.group(1).splitlines() if m else []) if l.strip()]


def drive(steps):
    def step(name, ok):
        steps.append((name, bool(ok)))
        print("  %s: %s" % (name, "ok" if ok else "FAILED"), file=sys.stderr, flush=True)

    e.adb("uninstall", PKG, check=False)
    e.adb("install", "-r", e.DEBUG_APK)
    e.sh("rm -f %s/gnomon-play*" % DOWNLOADS, check=False)
    e.launch()
    step("the app starts and home shows the chat entry", e.wait_for(e.rid("chat_button"), 40))
    step("the app asks for no permission at all", requested_permissions() == [])

    # 1. Open THE PLAY.
    step("THE PLAY opens from where What Gnomon knows used to be", open_play())
    nodes = e.dump()
    step("the four tabs are there", all(any(n["rid"] == t for n in nodes) for t in TABS))
    step("the footer has EXPORT and FORGET and no WORKSHOP",
         any(n["rid"] == "play_btn_export" for n in nodes) and any(n["rid"] == "play_btn_forget" for n in nodes)
         and not any(n["rid"] == "play_btn_workshop" for n in nodes))
    step("no banner while nothing is pending", not any(n["rid"] == "play_staging_banner" for n in nodes))
    e.screenshot(SHOTS[0])

    # 2. A share arrives: it is counted, not kept.
    send_share(SHARED)
    step("THE PLAY is back on screen after the share", open_play())
    nodes = e.wait_for(e.rid("play_staging_banner"), 30)
    banner = next((n for n in nodes or [] if n["rid"] == "play_staging_banner"), None)
    step("the staging banner shows one pending suggestion", banner is not None and re.search(r"\b1\b", banner["text"] + " " + banner["desc"]) is not None)
    step("the shared words are not in the story yet", not any(SHARED.split(" zxq")[0] in n["text"] for n in e.dump() if n["rid"] == "play_fact_text"))
    e.screenshot(SHOTS[1])

    # 3. Review and Keep.
    e.tap_rid("play_staging_banner")
    nodes = e.wait_for(e.rid("play_proposal_text"), 20)
    step("the review shows the shared words with Keep, Edit and Drop",
         bool(nodes) and any("zxqplayshare" in n["text"] for n in nodes if n["rid"] == "play_proposal_text")
         and all(any(n["rid"] == r for n in nodes) for r in ("play_btn_keep", "play_btn_edit", "play_btn_drop")))
    e.screenshot(SHOTS[2])
    e.tap_rid("play_btn_keep")
    gone = e.wait_for(lambda ns: not any(n["rid"] == "play_staging_banner" for n in ns) and not any(n["rid"] == "play_proposal_text" for n in ns), 20)
    step("Keep clears the banner and the proposal", bool(gone))
    e.tap_rid("play_tab_story")
    nodes = e.wait_for(lambda ns: any("zxqplayshare" in n["text"] for n in ns if n["rid"] == "play_fact_text"), 20)
    step("the kept words are a card under STORY", bool(nodes))
    e.screenshot(SHOTS[3])

    # 4. Export through the system file dialog, JSON and Markdown.
    for kind, rid_name, ext in (("JSON", "play_export_json", ".json"), ("Markdown", "play_export_md", ".md")):
        e.tap_rid("play_btn_export")
        e.tap_rid(rid_name)
        step("%s export opens the file dialog and saves" % kind, save_in_dialog())
        body = exported(ext)
        if ext == ".json":
            step("the JSON file has the versioned header, the kept words and no proposals",
                 '"schema"' in body and "gnomon-play" in body and '"version"' in body and "zxqplayshare" in body and '"proposals"' not in body)
        else:
            step("the Markdown file has Your Story and the kept words", "Your Story" in body and "zxqplayshare" in body)
        e.wait_for(e.rid("play_screen"), 30)

    # 5. Forget it.
    e.tap_rid("play_btn_forget")
    e.tap_rid("play_card_forget")
    e.tap_rid("play_btn_forget_confirm")
    nodes = e.wait_for(lambda ns: not any("zxqplayshare" in n["text"] for n in ns), 20)
    step("the forgotten card is gone from the screen", bool(nodes))
    e.screenshot(SHOTS[5])

    # 6. Nothing crashed on the way.
    crashes = e.adb("logcat", "-d", "-b", "crash", check=False)
    step("no crash was logged for the app", PKG not in crashes)
    for name in SHOTS:
        step("screenshot %s was saved" % name, os.path.isfile(os.path.join(OUT, name)) and os.path.getsize(os.path.join(OUT, name)) > 0)


def run():
    c.use_chat_avd()
    e.OUT = OUT
    os.makedirs(OUT, exist_ok=True)
    for name in os.listdir(OUT):
        if name.endswith(".png"):
            os.remove(os.path.join(OUT, name))
    steps = []
    proc = None
    try:
        proc = c.boot()
        drive(steps)
    except Exception as exc:  # a failed step is reported, never swallowed
        steps.append(("run aborted: %s" % exc, False))
        print("  run aborted: %s" % exc, file=sys.stderr, flush=True)
    finally:
        # Kept beside the screenshots so a failed run can be read: the app's own log lines and any crash.
        with open(os.path.join(OUT, "logcat.txt"), "w") as f:
            f.write(e.adb("logcat", "-d", "-t", "6000", check=False))
        e.restore_animation_scales()
        if proc is not None:
            e.stop_emulator(proc)
    fails = sum(1 for _, ok in steps if not ok)
    print("E2E_PLAY_RESULT pass=%d fails=%d steps=%d" % (int(fails == 0 and len(steps) > 0), fails, len(steps)))
    return 0 if fails == 0 and steps else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
