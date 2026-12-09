"""Static rules over the app's main source for the zero-trust work (spec 675, DOD-7).

    zt_static.py run          scans app/src/main and prints ZT_STATIC ... hits=0
    zt_static.py chatpaths    prints notif_paths_into_chat=<n> (rule c) with its planted control

Every rule names what may NOT appear, and where a few declared exceptions exist they are pinned by file and count, so a new
hit anywhere fails. The selftest plants one violation per rule in a scratch copy of the sources (planted >= 14) and requires
that every one is flagged by its own rule. Comments are removed before scanning so prose cannot trip a rule.
"""
import os
import re
import sys

ROOT = os.environ.get("ZT_ROOT") or os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PKG = "ai/talkingrock/" + "gnomon/"
MAIN = "app/src/main/java/" + PKG

# (rule id, regex, {file under MAIN: max count or None for any}). A hit outside the listed files, or above its count, fails.
RULES = [
    ("no_log", r"\bLog\.(?:[dviwef]|wtf|println)\(|\bprintln\(|(?<![.\w])print\(|\bSystem\.(?:out|err)\b|printStackTrace\(", {}),
    ("no_clipboard", r"ClipboardManager|ClipData|CLIPBOARD_SERVICE", {}),
    ("no_network", r"\bWebView\b|java\.net\.|\bSocket\b|URLConnection|HttpClient", {}),
    ("no_exec", r"Runtime\.getRuntime\(\)\.exec|\bProcessBuilder\b", {}),
    ("no_world_files", r"MODE_WORLD_|openFileOutput|\bFileProvider\b", {}),
    ("no_hardcoded_key", r"\bSecretKeySpec\b", {}),
    ("no_dynamic_code", r"DexClassLoader|PathClassLoader|System\.load\(", {}),
    ("notification_extras_only_in_listener",
     r"Notification\.EXTRA_(?:TEXT|BIG_TEXT|TITLE|BIG_TITLE|MESSAGES|CONVERSATION_TITLE|TEXT_LINES|SUB_TEXT|SUMMARY_TEXT|INFO_TEXT)\b",
     {"GnomonListenerService.kt": None}),
    ("pending_intent_send_only_in_hub", r"\.send\(\)", {"NotificationHub.kt": 1}),
    ("start_activity_pinned", r"\bstartActivity\(", {"MainActivity.kt": 2, "PhoneAction.kt": 1, "HealthScreen.kt": 2}),
    ("intent_construction_pinned", r"(?<![A-Za-z])Intent\(", {"MainActivity.kt": 3, "PhoneAction.kt": 1, "HealthScreen.kt": 2}),
    ("view_and_send_actions_only_in_health", r"Intent\.ACTION_(?:VIEW|SEND)\b", {"HealthScreen.kt": 2}),
    ("default_crash_handler_only_in_app", r"setDefaultUncaughtExceptionHandler", {"GnomonApp.kt": 1}),
    ("window_guards_only_in_screen_guard", r"FLAG_SECURE|filterTouchesWhenObscured|setRecentsScreenshotEnabled", {"ScreenGuard.kt": None}),
]

# Files that read the notification model: everything else must not reference it (the storage classes among them).
NOTIFINFO_READERS = {
    "Ranking.kt", "NotificationHub.kt", "Learner.kt", "Features.kt", "HomeScreen.kt", "GnomonListenerService.kt",
}
LOAD_LIBRARY_NAMES = {"sqlcipher", "gnomon_jni"}
CHAT_SIDE = [r"^%schat/" % re.escape(MAIN), r"^%smemory/" % re.escape(MAIN), r"^%sllm/" % re.escape(MAIN),
             r"^%sui/Chat[A-Za-z]*\.kt$" % re.escape(MAIN), r"^%sDiag[A-Za-z]*\.kt$" % re.escape(MAIN),
             r"^%s(?:Quarantine|ToolGate)\.kt$" % re.escape(MAIN)]
CHAT_BANNED = r"NotifInfo|NotificationHub|GnomonListenerService|Notification\.EXTRA_"


def strip_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)^\s*//.*$", "", text)


def call_span(text, open_idx):
    """The text of one call expression: from its opening parenthesis to the matching close (nothing beyond it)."""
    depth = 0
    for i in range(open_idx, len(text)):
        if text[i] == "(":
            depth += 1
        elif text[i] == ")":
            depth -= 1
            if depth == 0:
                return text[open_idx:i + 1]
    return text[open_idx:]


def load_sources():
    files = {}
    base = os.path.join(ROOT, "app", "src", "main", "java")
    for d, _dirs, names in os.walk(base):
        for n in names:
            if n.endswith(".kt"):
                full = os.path.join(d, n)
                with open(full, encoding="utf-8") as f:
                    files[os.path.relpath(full, ROOT).replace(os.sep, "/")] = strip_comments(f.read())
    return files


def short(path):
    return path[len(MAIN):] if path.startswith(MAIN) else path


def scan(files):
    """Every violation found in [files] (a dict of path to stripped text) as (rule id, path)."""
    hits = []
    for rule, rx, allowed in RULES:
        pat = re.compile(rx)
        for path, text in sorted(files.items()):
            n = len(pat.findall(text))
            if not n:
                continue
            key = short(path)
            if key in allowed:
                cap = allowed[key]
                if cap is None or n <= cap:
                    continue
            hits.append((rule, path))
    for path, text in sorted(files.items()):
        for name in re.findall(r'System\.loadLibrary\("([^"]+)"\)', text):
            if name not in LOAD_LIBRARY_NAMES:
                hits.append(("load_library_names", path))
        for m in re.finditer(r"(?<!un)(?<!Un)registerReceiver\(", text):
            if "RECEIVER_NOT_EXPORTED" not in call_span(text, m.end() - 1):
                hits.append(("receiver_not_exported", path))
        if "NotifInfo" in text and short(path) not in NOTIFINFO_READERS:
            hits.append(("notifinfo_read_by_allow_listed_files_only", path))
        if any(re.search(p, path) for p in CHAT_SIDE) and re.search(CHAT_BANNED, text):
            hits.append(("no_notification_path_into_chat", path))
    hits += sensitive_screens(files)
    return hits


def sensitive_screens(files):
    """Every screen named in SensitiveScreens must be drawn inside SecureScreen(SensitiveScreens.<NAME>) outside the guard."""
    guard = files.get(MAIN + "ScreenGuard.kt", "")
    obj = re.search(r"object SensitiveScreens \{(.*?)\n\}", guard, flags=re.S)
    names = re.findall(r"const val ([A-Z_]+) = ", obj.group(1)) if obj else []
    if not names:
        return [("sensitive_screens_listed", MAIN + "ScreenGuard.kt")]
    others = "\n".join(t for p, t in files.items() if not p.endswith("/ScreenGuard.kt"))
    return [("sensitive_screen_wrapped:" + n, MAIN + "ScreenGuard.kt") for n in names if ("SecureScreen(SensitiveScreens.%s)" % n) not in others]


def planted_cases(files):
    """One scratch input per rule: (rule id, files dict that must be flagged under that rule)."""
    def with_extra(name, text):
        copy = dict(files)
        copy[MAIN + name] = strip_comments(text)
        return copy

    cases = [
        ("no_log", with_extra("Planted.kt", "fun f() { Log" + ".d(\"t\", \"m\") }")),
        ("no_log", with_extra("Planted.kt", "fun f() { Log" + ".wtf(\"t\", \"m\") }")),
        ("no_log", with_extra("Planted.kt", "fun f() { System" + ".out.print(\"m\") }")),
        ("no_log", with_extra("Planted.kt", "fun f() { print" + "(\"m\") }")),
        ("no_clipboard", with_extra("Planted.kt", "val c: Clipboard" + "Manager? = null")),
        ("no_network", with_extra("Planted.kt", "val u = java" + ".net.URL(\"x\")")),
        ("no_exec", with_extra("Planted.kt", "val p = Process" + "Builder(\"ls\")")),
        ("no_world_files", with_extra("Planted.kt", "val m = MODE_WORLD_" + "READABLE")),
        ("no_hardcoded_key", with_extra("Planted.kt", "val k = SecretKey" + "Spec(b, \"AES\")")),
        ("no_dynamic_code", with_extra("Planted.kt", "val l = Dex" + "ClassLoader(a, b, c, d)")),
        ("load_library_names", with_extra("Planted.kt", "fun f() { System.load" + "Library(\"evil\") }")),
        ("receiver_not_exported", with_extra("Planted.kt", "fun f() { ctx.register" + "Receiver(r, filter) }\n")),
        # Passes under a fixed look-ahead window: the flag belongs to the second call, not the first.
        ("receiver_not_exported", with_extra("Planted.kt", "fun f() { ctx.register" + "Receiver(r, filter)\n"
                                             "    ContextCompat.register" + "Receiver(c, r2, f2, RECEIVER_NOT_" + "EXPORTED) }\n")),
        ("notification_extras_only_in_listener", with_extra("Planted.kt", "val t = Notification.EXTRA_" + "TEXT")),
        ("notifinfo_read_by_allow_listed_files_only", with_extra("Planted.kt", "val n: Notif" + "Info? = null")),
        ("pending_intent_send_only_in_hub", with_extra("Planted.kt", "fun f(p: P) { p.send" + "() }")),
        ("start_activity_pinned", with_extra("Planted.kt", "fun f() { start" + "Activity(i) }")),
        ("intent_construction_pinned", with_extra("Planted.kt", "val i = Int" + "ent(\"x\")")),
        ("view_and_send_actions_only_in_health", with_extra("Planted.kt", "val a = Intent.ACTION_" + "VIEW")),
        ("default_crash_handler_only_in_app", with_extra("Planted.kt", "fun f() { Thread.setDefault" + "UncaughtExceptionHandler(h) }")),
        ("window_guards_only_in_screen_guard", with_extra("Planted.kt", "val f = FLAG_" + "SECURE")),
        ("no_notification_path_into_chat", with_extra("chat/Planted.kt", "val h = Notification" + "Hub.items")),
    ]
    stripped = dict(files)
    for path in list(stripped):
        stripped[path] = stripped[path].replace("SecureScreen(SensitiveScreens.HEALTH)", "NotSecure(SensitiveScreens.HEALTH)")
    cases.append(("sensitive_screen_wrapped:HEALTH", stripped))
    return cases


def selftest(files):
    caught = 0
    cases = planted_cases(files)
    for rule, scratch in cases:
        if any(h[0] == rule for h in scan(scratch)):
            caught += 1
        else:
            print("NOT_CAUGHT", rule, file=sys.stderr)
    return len(cases), caught


def run():
    files = load_sources()
    hits = scan(files)
    planted, caught = selftest(files)
    for rule, path in hits:
        print("HIT", rule, short(path), file=sys.stderr)
    print("ZT_STATIC rules=%d files=%d hits=%d planted=%d caught=%d" % (len(RULES) + 5, len(files), len(hits), planted, caught))
    return 0 if (not hits and planted >= 14 and caught == planted and files) else 1


def chatpaths():
    files = load_sources()
    n = sum(1 for h in scan(files) if h[0] == "no_notification_path_into_chat")
    scratch = dict(files)
    scratch[MAIN + "chat/Planted.kt"] = "val h = Notification" + "Hub.items"
    control = sum(1 for h in scan(scratch) if h[0] == "no_notification_path_into_chat")
    chat_files = sum(1 for p in files if any(re.search(c, p) for c in CHAT_SIDE))
    print("notif_paths_into_chat=%d chat_side_files=%d planted_control=%d" % (n, chat_files, control))
    return 0 if (n == 0 and control == 1 and chat_files > 0) else 1


def main(argv):
    if argv and argv[0] == "run":
        return run()
    if argv and argv[0] == "chatpaths":
        return chatpaths()
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
