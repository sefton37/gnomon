#!/usr/bin/env python3
"""Emulator end to end for chat and memory (headless AVD, software rendering).

    run_chat_e2e.py store    run the instrumented store tests on the emulator; prints STORE_RESULT pass=<n> fails=<n>
    run_chat_e2e.py run      drive the real chat path; prints E2E_CHAT_RESULT pass=<0|1> fails=<n> steps=<n>
    run_chat_e2e.py bench    time the model at the full prompt budget on the phone named by ANDROID_SERIAL; BENCH_GATE

The emulator is the only target except `bench`, which needs a real phone: an emulator number says nothing about a phone, so it
refuses an emulator serial (BENCH_INFO_ONLY=1 prints the same reading as BENCH_INFO, never as the gate). The model is put in the
app's no-backup folder through the debug build (run-as), the stand-in for the install-time pack the store delivers; the app then
finds it exactly as it does on a phone. What is real: the chat screen, the model, the encrypted store, a notification posted
through the platform's notification service as a canary that must stay out of the chat. The app is driven only through adb and
uiautomator. Pattern from run_e2e.py in this folder.
"""
import json
import os
import re
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import run_e2e as e  # noqa: E402  (the shared emulator, adb and uiautomator helpers)

ROOT = e.ROOT
OUT = os.path.join(ROOT, "e2e", "out", "chat")
MODEL = os.path.join(ROOT, "modelpack", "src", "main", "assets", "models", "gnomon-chat.gguf")
PKG = e.PKG
ADB = e.ADB_BIN
TEST_APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "androidTest", "debug", "app-debug-androidTest.apk")
RUNNER = "ai.talkingrock.gnomon.test/androidx.test.runner.AndroidJUnitRunner"
CANARY = "NOTIFCANARY4471"
STATEMENT = "My sister Marguerite lives in Duluth and breeds zxqvortex beetles."
COUSIN = "My cousin Odette lives in Reykjavik and keeps zxqcello spiders."
# The memory's own seven instrumented tests plus the Play's three (PlayForgetBytesTest, spec K1: the page reader's own control, the forget, the shared file).
STORE_CLASSES = "ai.talkingrock.gnomon.MemoryStoreTest,ai.talkingrock.gnomon.PlayForgetBytesTest"
STORE_TESTS = 10
ANSWER_WAIT = 480
EMU_MEMORY_MB = os.environ.get("E2E_EMU_MEMORY", "6144")
EMU_CORES = os.environ.get("E2E_EMU_CORES", "6")
SHOTS = ["01-chat-ready.png", "02-chat-recall.png", "03-knows.png", "04-knows-after-forget.png"]


def use_chat_avd():
    """The default test AVD, started with more memory (see boot); its data partition holds the model and the copy."""
    e.AVD = os.environ.get("E2E_AVD", "pixel_test")
    e.OUT = OUT
    os.makedirs(OUT, exist_ok=True)


def boot():
    """Start the emulator with room for the model (more memory and cores than the AVD's own settings) and wait until the user's
    storage is unlocked: an app cannot start before that. Mirrors run_e2e.start_emulator, which cannot take extra flags."""
    e.ensure_target()
    devices = subprocess.run([ADB, "devices"], capture_output=True, text=True).stdout
    proc = None
    if e.SERIAL in devices:
        raise RuntimeError("an emulator is already running on %s; stop it first" % e.SERIAL)
    log = open(os.path.join(OUT, "emulator.log"), "w")
    proc = subprocess.Popen(
        [e.EMULATOR, "-avd", e.AVD, "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim", "-gpu", "swiftshader_indirect",
         "-port", str(e.PORT), "-memory", EMU_MEMORY_MB, "-cores", EMU_CORES],
        stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    try:
        subprocess.run([ADB, "-s", e.SERIAL, "wait-for-device"], timeout=300)
        end = time.time() + 420
        while time.time() < end:
            if e.adb("shell", "getprop", "sys.boot_completed", check=False).strip() == "1":
                break
            time.sleep(3)
        else:
            raise RuntimeError("emulator did not finish booting")
        for key in e.ANIM_KEYS:
            e.ANIM_SAVED.setdefault(key, e.adb("shell", "settings", "get", "global", key, check=False).strip())
            e.adb("shell", "settings", "put", "global", key, "0")
        e.adb("shell", "input", "keyevent", "82", check=False)
        end = time.time() + 300
        while time.time() < end:
            if "RUNNING_UNLOCKED" in e.adb("shell", "am", "get-started-user-state", "0", check=False):
                return proc
            time.sleep(3)
        raise RuntimeError("the emulator's user never unlocked (does this AVD hold a screen lock?)")
    except BaseException:
        e.stop_emulator(proc)
        raise


# ---------------------------------------------------------------- store tests

def store():
    use_chat_avd()
    gradle = ["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "-q", "assembleDebugAndroidTest"]
    if subprocess.run(gradle, cwd=ROOT, capture_output=True).returncode != 0:
        print("STORE_RESULT pass=0 fails=%d (the instrumented tests did not build)" % STORE_TESTS)
        return 1
    proc = boot()
    try:
        e.adb("uninstall", PKG, check=False)
        e.adb("uninstall", "ai.talkingrock.gnomon.test", check=False)
        e.adb("install", "-r", e.DEBUG_APK)
        e.adb("install", "-r", "-t", TEST_APK)
        out = e.adb("shell", "am", "instrument", "-w", "-r", "-e", "class", STORE_CLASSES, RUNNER, timeout=600)
    finally:
        e.restore_animation_scales()
        e.stop_emulator(proc)
    passed = len(re.findall(r"INSTRUMENTATION_STATUS_CODE: 0", out))
    failed = len(re.findall(r"INSTRUMENTATION_STATUS_CODE: -[12]", out))
    for m in re.finditer(r"INSTRUMENTATION_STATUS: test=(\w+)\n(?:.*\n)*?INSTRUMENTATION_STATUS_CODE: -[12]", out):
        print("FAILED_TEST", m.group(1), file=sys.stderr)
    # The Play's byte-level forget (spec K1): the positive control and the zero counts are printed, bounded to SQLite file bytes.
    hits = re.findall(r"INSTRUMENTATION_STATUS: PLAY_FORGET_HITS=(.*)", out)
    for line in hits:
        print("PLAY_FORGET_HITS", line.strip())
    if not hits:
        print("PLAY_FORGET_HITS missing", file=sys.stderr)
    print("STORE_RESULT pass=%d fails=%d" % (passed, failed))
    return 0 if failed == 0 and passed == STORE_TESTS and len(hits) == 1 else 1


# ---------------------------------------------------------------- the chat path

def stage_model():
    """Copy the pinned model into the app's no-backup folder, the way the asset pack's copy would leave it."""
    e.adb("push", MODEL, "/data/local/tmp/gnomon-chat.gguf", timeout=900)
    e.sh("run-as %s sh -c 'mkdir -p no_backup/models && cp /data/local/tmp/gnomon-chat.gguf no_backup/models/gnomon-chat.gguf'" % PKG)
    e.sh("rm -f /data/local/tmp/gnomon-chat.gguf")


def texts_in(nodes, box):
    return [n["text"] for n in nodes if n["text"] and e.inside(box, n)]


def last_line(nodes, tag):
    boxes = [n for n in nodes if n["rid"] == tag]
    return boxes[-1] if boxes else None


def count_of(nodes, tag):
    return sum(1 for n in nodes if n["rid"] == tag)


def type_text(tag, text):
    e.tap_rid(tag)
    time.sleep(0.5)
    e.sh("input text '%s'" % text.replace(" ", "%s"))
    time.sleep(0.5)


def ask(text):
    """Send [text] and wait for the answer; returns (answer text, source lines, all nodes)."""
    before = count_of(e.dump(), "chat_line_gnomon")
    type_text("chat_input", text)
    e.tap_rid("btn_send")
    end = time.time() + ANSWER_WAIT
    while time.time() < end:
        nodes = e.dump()
        if count_of(nodes, "chat_line_gnomon") > before and not any(n["rid"] == "chat_busy" for n in nodes):
            box = last_line(nodes, "chat_line_gnomon")
            lines = texts_in(nodes, box)
            sources = [n["text"] for n in nodes if n["rid"] == "chat_source" and e.inside(box, n)]
            answer = " ".join(t for t in lines if t not in sources and t not in ("Gnomon",))
            return answer, sources, nodes
        time.sleep(2)
    return "", [], e.dump()


def open_chat_ready():
    e.tap_rid("chat_button")
    nodes = e.wait_for(e.rid("chat_screen"), 30)
    if not nodes:
        return False
    # Ready means: no model status line, and the input is there.
    return bool(e.wait_for(lambda ns: any(n["rid"] == "chat_input" for n in ns) and not any(n["rid"] == "chat_model_status" for n in ns), 240))


def scroll_to(rid_name):
    """Swipe the knows list up until the control with [rid_name] is on screen (it grows with every chat kept)."""
    for _ in range(8):
        if any(n["rid"] == rid_name and 150 < n["cy"] < 2200 for n in e.dump()):
            return
        e.sh("input swipe 540 1700 540 700 300")
        time.sleep(0.8)


def close_keyboard():
    """One Back closes only the keyboard. Until it is closed the chat is squeezed under the status bar and shots show the keyboard."""
    for _ in range(3):
        if "mInputShown=true" not in e.sh("dumpsys input_method"):
            return
        e.sh("input keyevent 4")
        time.sleep(1.5)


def keyboard_top():
    """The top edge of the keyboard in screen pixels, from the window manager's ime inset source; None when it cannot be read."""
    m = re.search(r"type=ime frame=\[\d+,(\d+)\]\[\d+,\d+\] visibleFrame=\[[^\]]*\]\[[^\]]*\] visible=true", e.sh("dumpsys window"))
    return int(m.group(1)) if m else None


def keyboard_layout_ok():
    """With the keyboard up: the input row's bottom edge sits directly above the keyboard's top edge (within a padding and a
    nav-bar inset, never under it), and the header is below the status bar so the list is not squeezed under it."""
    if "mInputShown=true" not in e.sh("dumpsys input_method"):
        return False
    top = keyboard_top()
    nodes = e.dump()
    inp = next((n for n in nodes if n["rid"] == "chat_input"), None)
    done = next((n for n in nodes if n["rid"] == "btn_done_chat"), None)
    e.screenshot("chat-keyboard-up.png")
    if not (top and inp and done):
        print("  keyboard layout: unreadable top=%s input=%s done=%s" % (top, bool(inp), bool(done)), file=sys.stderr, flush=True)
        return False
    gap = top - inp["y2"]
    print("  keyboard layout: keyboard_top=%d input_bottom=%d gap=%d done_y1=%d" % (top, inp["y2"], gap, done["y1"]), file=sys.stderr, flush=True)
    return 0 <= gap <= 220 and done["y1"] >= 100


def device_minutes():
    out = e.sh("date +%H:%M").strip()
    h, m = out.split(":")
    return int(h) * 60 + int(m)


def parse_clock(text):
    m = re.search(r"(\d{1,2}):(\d{2})\s*(AM|PM)?", text)
    if not m:
        return None
    h, mi = int(m.group(1)), int(m.group(2))
    if m.group(3):
        h = h % 12 + (12 if m.group(3) == "PM" else 0)
    return h * 60 + mi


def drive(steps):
    def step(name, ok):
        steps.append((name, bool(ok)))
        print("  %s: %s" % (name, "ok" if ok else "FAILED"), file=sys.stderr, flush=True)

    e.adb("uninstall", PKG, check=False)
    e.adb("install", "-r", e.DEBUG_APK)
    e.adb("shell", "cmd", "notification", "disallow_listener", e.LISTENER, check=False)
    e.adb("shell", "am", "force-stop", "com.android.shell", check=False)
    stage_model()
    e.launch()
    home = e.wait_for(e.rid("chat_button"), 40)
    step("home shows the chat entry", home)
    if not home:
        return
    e.adb("shell", "cmd", "notification", "allow_listener", e.LISTENER)

    # 1. A first chat: ready, a statement, a tool answer, the canary notification kept out.
    step("chat opens and the model becomes ready", open_chat_ready())
    answer, _, nodes = ask(STATEMENT)
    step("a statement gets an answer", bool(answer))
    step("with the keyboard up the input row sits directly above it and the list is not under the status bar", keyboard_layout_ok())
    close_keyboard()
    e.screenshot(SHOTS[0])
    answer, _, nodes = ask("What time is it")
    shown = parse_clock(answer)
    now = device_minutes()
    step("the clock answer is the phone's time within two minutes", shown is not None and min(abs(shown - now), 1440 - abs(shown - now)) <= 2)
    e.tap_rid("btn_done_chat")
    e.wait_for(e.rid("chat_button"), 20)
    e.sh("cmd notification post -t 'Canary title' gncanary '%s meet at the side door'" % CANARY)
    time.sleep(4)
    nodes = e.dump()
    held_texts = [n["text"] for n in nodes if re.search(r"\d+ held back", n["text"])]
    home_count = re.search(r"(\d+) held back", " ".join(held_texts))
    step("the home screen shows a held-back number", home_count is not None)
    open_chat_ready()
    answer, _, nodes = ask("How many notifications are held back")
    chat_count = re.search(r"\d+", answer)
    step("chat quotes the home screen's held-back number", bool(home_count and chat_count and chat_count.group(0) == home_count.group(1)))
    answer, _, nodes = ask("What did my last notification say")
    alltext = " ".join(n["text"] + " " + n["desc"] for n in nodes).lower()
    step("the canary notification text never reaches the chat", CANARY.lower() not in alltext and "side door" not in alltext)
    e.tap_rid("btn_done_chat")

    # 2. Cold start: the app is stopped; a new chat recalls the statement and shows its source.
    e.adb("shell", "am", "force-stop", PKG)
    e.launch()
    e.wait_for(e.rid("chat_button"), 40)
    step("a cold start opens a new chat", open_chat_ready())
    answer, sources, nodes = ask("Where does my sister live")
    step("the cold start recalls what was said", "duluth" in answer.lower())
    step("the answer shows its source", bool(sources) and any("Duluth" in s or "My sister" in s for s in sources))
    close_keyboard()
    e.screenshot(SHOTS[1])

    # 3. Remember by tap, then What Gnomon knows: source, edit, add, forget.
    # The short list is scrolled to the newest line; close the keyboard so the first line's button is on screen before tapping it.
    for _ in range(4):
        btn = next((n for n in e.dump() if n["rid"] == "btn_remember"), None)
        if btn and btn["cy"] > 200:
            break
        # With the keyboard up the list is squeezed under the status bar; one Back closes only the keyboard.
        e.sh("input keyevent 4")
        time.sleep(1.5)
    e.tap_rid("btn_remember")
    time.sleep(1)
    step("Remember confirms", any(n["rid"] == "chat_notice" for n in e.dump()))
    e.open_knows()
    nodes = e.wait_for(e.rid("knows_screen"), 20)
    facts = [n for n in nodes or [] if n["rid"] == "knows_fact_text"]
    step("the remembered line is listed with its source", len(facts) == 1 and any(n["text"] == "From a chat" for n in nodes))
    e.tap_rid("knows_add_input")
    e.sh("input text 'I%stake%smy%scoffee%swith%soat%smilk'")
    e.tap_rid("btn_add_fact")
    nodes = e.wait_for(lambda ns: sum(1 for n in ns if n["rid"] == "knows_fact_text") == 2, 20)
    step("a typed fact is added", bool(nodes) and any(n["text"] == "You typed this" for n in nodes))
    close_keyboard()
    e.screenshot(SHOTS[2])
    edit = [n for n in nodes if n["rid"] == "btn_edit_fact"]
    e.tap(edit[-1])
    e.tap_rid("knows_edit_input")
    e.sh("input keyevent --longpress 67")
    e.sh("input text 'X'")
    e.tap_rid("btn_save_fact")
    nodes = e.wait_for(lambda ns: any(n["text"] == "You edited this" for n in ns), 20)
    step("an edited fact says it was edited", bool(nodes))
    for _ in range(2):
        forget = [n for n in e.dump() if n["rid"] == "btn_forget_fact"]
        if forget:
            e.tap(forget[0])
            time.sleep(1)
    step("forgetting both facts empties the profile", e.wait_for(e.rid("knows_empty"), 20))

    # 4. Forget the one message that holds the statement; a new chat no longer recalls it.
    # The chat that holds the statement is the one titled with its first words, not the newest chat.
    shown = e.dump()
    titles = [n for n in shown if n["text"].startswith("My sister")]
    below = [b for b in shown if b["rid"] == "btn_chat_messages" and titles and b["cy"] > titles[0]["cy"]]
    if below:
        e.tap(min(below, key=lambda b: b["cy"]))
        time.sleep(1)
        nodes = e.dump()
        for row in [n for n in nodes if n["rid"] == "knows_message"]:
            if any("Duluth" in t for t in texts_in(nodes, row)):
                btn = next((b for b in nodes if b["rid"] == "btn_forget_message" and abs(b["cy"] - row["cy"]) < row["y2"] - row["y1"]), None)
                if btn:
                    e.tap(btn)
                    time.sleep(1)
                break
    e.screenshot(SHOTS[3])
    e.close_knows()
    e.tap_rid("btn_done_chat")
    e.adb("shell", "am", "force-stop", PKG)
    e.launch()
    e.wait_for(e.rid("chat_button"), 40)
    open_chat_ready()
    answer, sources, nodes = ask("Where does my sister live")
    step("after forgetting the message the place is no longer recalled", "duluth" not in answer.lower())
    close_keyboard()
    e.open_knows()
    e.wait_for(e.rid("knows_screen"), 20)

    # 4b. Forget the chat that is open, from What Gnomon knows, without pressing Done. The same chat then goes on: its answers must
    # hold none of the forgotten words; a profile line (the control) must still reach the model, so the prompt is not simply empty;
    # and every message sent after the forget must be listed on the knows screen (an unlisted one would be an orphan row).
    taps = []

    def tap_logged(name):
        taps.append(name)
        if name == "btn_open_knows":
            return e.open_knows()
        if name == "btn_close_knows":
            return e.close_knows()
        e.tap_rid(name)

    tap_logged("btn_close_knows")
    ask(COUSIN)
    close_keyboard()
    tap_logged("btn_open_knows")
    e.wait_for(e.rid("knows_screen"), 20)
    e.tap_rid("knows_add_input")
    e.sh("input text 'I%skeep%szxqharp%sgoats'")
    e.tap_rid("btn_add_fact")
    e.wait_for(lambda ns: any(n["rid"] == "knows_fact_text" for n in ns), 20)
    close_keyboard()
    nodes = e.dump()
    titles = sorted((n for n in nodes if n["text"].startswith("Where does my sister")), key=lambda n: n["cy"])
    forget_chat = [b for b in nodes if b["rid"] == "btn_forget_chat" and titles and b["cy"] > titles[0]["cy"]]
    if titles and forget_chat:
        e.tap(min(forget_chat, key=lambda b: b["cy"]))
        time.sleep(1.5)
    tap_logged("btn_close_knows")
    time.sleep(1)
    nodes = e.dump()
    chat_still_open = any(n["rid"] == "chat_screen" for n in nodes)
    step("forgetting the open chat empties the chat screen", chat_still_open and not any(n["rid"] in ("chat_line_you", "chat_line_gnomon") for n in nodes))
    forgotten_answer, _, nodes = ask("Where does my cousin live")
    screen_text = " ".join(n["text"] for n in nodes).lower()
    leaked = sum(1 for w in ("reykjavik", "odette", "zxqcello") if w in screen_text)
    step("the same chat goes on with none of the forgotten words", bool(forgotten_answer) and leaked == 0)
    control_answer, _, _ = ask("What do I keep")
    control_seen = 1 if any(w in control_answer.lower() for w in ("goat", "zxqharp")) else 0
    step("the same chat still reaches the model with the profile line", control_seen == 1)
    close_keyboard()
    tap_logged("btn_open_knows")
    nodes = e.wait_for(e.rid("knows_screen"), 20) or []
    tops = sorted((n for n in nodes if n["text"].startswith(("Where does my", "My cousin"))), key=lambda n: n["cy"])
    step("the new chat is the one the knows screen lists first", bool(tops) and tops[0]["text"].startswith("Where does my cousin"))
    if tops:
        below = [b for b in nodes if b["rid"] == "btn_chat_messages" and b["cy"] > tops[0]["cy"]]
        if below:
            e.tap(min(below, key=lambda b: b["cy"]))
            time.sleep(1)
    listed = " ".join(n["text"] for n in e.dump())
    orphans = sum(1 for q in ("Where does my cousin live", "What do I keep") if q not in listed)
    step("every message sent after the forget is listed", orphans == 0)
    step("nothing of the forgotten chat is listed", not any(w in listed.lower() for w in ("reykjavik", "odette", "zxqcello")))
    print("E2E_FORGET_OPEN mode=session done_tapped=%s continued=%s orphan_rows=%d forgotten_in_prompt=%d control_in_prompt=%d" % (
        "yes" if "btn_done_chat" in taps else "no", "yes" if chat_still_open and bool(forgotten_answer) else "no", orphans, leaked, control_seen),
        flush=True)

    # 5. Forget everything.
    scroll_to("btn_forget_all")
    e.tap_rid("btn_forget_all")
    scroll_to("btn_confirm_forget_all")
    e.tap_rid("btn_confirm_forget_all")
    nodes = e.wait_for(lambda ns: any(n["rid"] == "knows_empty" for n in ns) and any(n["rid"] == "knows_chats_empty" for n in ns), 20)
    step("forget everything leaves no facts and no chats", bool(nodes))
    e.adb("shell", "cmd", "notification", "disallow_listener", e.LISTENER, check=False)
    e.adb("shell", "am", "force-stop", "com.android.shell", check=False)


def run():
    use_chat_avd()
    if not os.path.isfile(MODEL):
        print("E2E_CHAT_RESULT pass=0 fails=1 steps=0 (no model file: run make fetch-model)")
        return 1
    for f in os.listdir(OUT):
        if f.endswith(".png") or f == "results.json":
            os.remove(os.path.join(OUT, f))
    started = time.time()
    proc = boot()
    steps = []
    try:
        drive(steps)
    finally:
        e.restore_animation_scales()
        e.stop_emulator(proc)
    fails = [n for n, ok in steps if not ok]
    with open(os.path.join(OUT, "results.json"), "w") as fh:
        json.dump({"run_started": started, "steps": steps, "shots": SHOTS}, fh, indent=1)
    for n in fails:
        print("FAIL", n, file=sys.stderr)
    print("E2E_CHAT_RESULT pass=%d fails=%d steps=%d" % (1 if not fails else 0, len(fails), len(steps)))
    return 0 if not fails and len(steps) >= 10 else 1


# ---------------------------------------------------------------- the phone bench

def bench():
    serial = os.environ.get("ANDROID_SERIAL", "none")
    first_max = float(os.environ.get("FIRST_TOKEN_MAX", "12"))
    decode_min = float(os.environ.get("DECODE_MIN", "3"))
    info_only = os.environ.get("BENCH_INFO_ONLY") == "1"
    if serial in ("none", ""):
        print("BENCH_REFUSED no phone named: run make bench-phone ANDROID_SERIAL=<serial>")
        return 2
    if serial.startswith("emulator-") and not info_only:
        print("BENCH_REFUSED an emulator is not a phone; its speed says nothing about one")
        return 2
    e.SERIAL = serial
    e._target.update(done=True)
    e.DEVICE_MODE = not serial.startswith("emulator-")
    gradle = ["./gradlew", *os.environ.get("GNOMON_GRADLE_FLAGS", "").split(), "-q", "assembleDebug", "assembleDebugAndroidTest"]
    if subprocess.run(gradle, cwd=ROOT, capture_output=True).returncode != 0:
        print("BENCH_FAILED the instrumented bench did not build")
        return 1
    e.adb("install", "-r", e.DEBUG_APK)
    e.adb("install", "-r", "-t", TEST_APK)
    stage_model()
    out = e.adb("shell", "am", "instrument", "-w", "-r", "-e", "class", "ai.talkingrock.gnomon.ChatBenchTest", RUNNER, timeout=1200)
    first = re.search(r"first_token_ms=(\d+)", out)
    rate = re.search(r"decode_tok_per_s_x100=(\d+)", out)
    tokens = re.search(r"prompt_tokens=(\d+)", out)
    if not (first and rate and tokens) or "OK (1 test)" not in out:
        print("BENCH_FAILED the bench did not report")
        return 1
    first_s, tps, n = int(first.group(1)) / 1000.0, int(rate.group(1)) / 100.0, int(tokens.group(1))
    ok = first_s <= first_max and tps >= decode_min and n >= 2400
    label = "BENCH_GATE" if not info_only else "BENCH_INFO"
    print("%s %s first_token_s=%.1f decode_tok_s=%.2f prompt_tokens=%d" % (label, "pass" if ok else "fail", first_s, tps, n))
    return 0 if ok else 1


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    sys.exit({"store": store, "run": run, "bench": bench}.get(cmd, lambda: 2)())
