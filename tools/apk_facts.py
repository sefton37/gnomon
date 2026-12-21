"""Facts about the release APK's manifest, read with aapt2. One KEY=value line per fact."""
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

BT = os.environ.get("BUILD_TOOLS", "")
APK = os.environ.get("RELEASE_APK", "")
NS = "http://schemas.android.com/apk/res/android:"
# The whole permission list Gnomon may ever declare. Contacts and calendar are read on the phone for the Play overlay, and
# usage access is opt-in reach counting; anything else (INTERNET, QUERY_ALL_PACKAGES, an accessibility bind) fails the build.
ALLOWED_PERMISSIONS = ("READ_CONTACTS", "READ_CALENDAR", "PACKAGE_USAGE_STATS")


def rejected_permissions(names):
    """The short names in `names` that are outside the allowlist."""
    short = [n.replace("android.permission.", "") for n in names]
    return sorted(n for n in set(short) if n not in ALLOWED_PERMISSIONS)


def allowlist_line(names):
    bad = rejected_permissions(names)
    return ("ALLOWLIST=rejected %s" % ",".join(bad)) if bad else "ALLOWLIST=ok"


def allowlist_manifest(path):
    """`apk_facts.py allowlist <manifest.xml>`: check a plain-XML manifest's uses-permission names."""
    ns = "{http://schemas.android.com/apk/res/android}"
    root = ET.parse(path).getroot()
    names = [e.get(ns + "name", "") for e in root.iter() if e.tag in ("uses-permission", "uses-permission-sdk-23")]
    line = allowlist_line(names)
    print(line)
    return 0 if line == "ALLOWLIST=ok" else 1


def run(*cmd):
    p = subprocess.run(cmd, capture_output=True, text=True)
    return p.stdout + p.stderr


class Node:
    def __init__(self, name, indent):
        self.name, self.indent, self.attrs, self.kids = name, indent, {}, []

    def walk(self):
        yield self
        for k in self.kids:
            yield from k.walk()


def parse_tree(text):
    """Parse `aapt2 dump xmltree` output into Node objects by indentation."""
    root = Node("root", -1)
    stack = [root]
    for line in text.splitlines():
        m = re.match(r"^(\s*)E: (\S+)", line)
        if m:
            node = Node(m.group(2), len(m.group(1)))
            while stack[-1].indent >= node.indent:
                stack.pop()
            stack[-1].kids.append(node)
            stack.append(node)
            continue
        m = re.match(r"^\s*A: (\S+?)(?:\(0x[0-9a-f]+\))?=(.*)$", line)
        if m and len(stack) > 1:
            key = m.group(1)
            if key.startswith(NS):
                key = key[len(NS):]
            val = m.group(2)
            val = re.sub(r' \(Raw: ".*"\)$', "", val).strip('"')
            stack[-1].attrs[key] = val
    return root


def yn(flag):
    return "yes" if flag else "no"


def main():
    if not os.path.exists(APK):
        print("APK_FACTS missing", APK)
        return 1
    aapt2 = os.path.join(BT, "aapt2")
    tree = parse_tree(run(aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", APK))
    badging = run(aapt2, "dump", "badging", APK)
    nodes = list(tree.walk())
    manifest = next(n for n in nodes if n.name == "manifest")
    sdk = next(n for n in nodes if n.name == "uses-sdk")
    app = next(n for n in nodes if n.name == "application")

    perms = sorted(re.findall(r"uses-permission(?:-sdk-23)?: name='([^']+)'", badging))
    components = [n for n in app.kids if n.name in ("activity", "service", "receiver", "provider", "activity-alias")]
    exported = sorted(n.attrs["name"] for n in components if n.attrs.get("exported") == "true")

    def filters(node):
        for f in node.kids:
            if f.name == "intent-filter":
                yield ({k.attrs.get("name") for k in f.kids if k.name == "action"},
                       {k.attrs.get("name") for k in f.kids if k.name == "category"})

    main_act = next((n for n in components if n.attrs.get("name", "").endswith(".MainActivity")), None)
    svc = next((n for n in components if n.attrs.get("name", "").endswith(".GnomonListenerService")), None)
    home = main_act is not None and any(
        "android.intent.action.MAIN" in a and {"android.intent.category.HOME", "android.intent.category.DEFAULT"} <= c
        for a, c in filters(main_act))
    launcher_filter = main_act is not None and any(
        "android.intent.action.MAIN" in a and "android.intent.category.LAUNCHER" in c for a, c in filters(main_act))
    listener = svc is not None and svc.attrs.get("permission") == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" and any(
        "android.service.notification.NotificationListenerService" in a for a, _ in filters(svc))
    query = any(
        n.name == "intent" and
        {k.attrs.get("name") for k in n.kids if k.name == "action"} == {"android.intent.action.MAIN"} and
        "android.intent.category.LAUNCHER" in {k.attrs.get("name") for k in n.kids if k.name == "category"}
        for q in nodes if q.name == "queries" for n in q.kids)

    print("APPLICATION_ID=%s" % manifest.attrs.get("package"))
    print("MIN_SDK=%s" % sdk.attrs.get("minSdkVersion"))
    print("TARGET_SDK=%s" % sdk.attrs.get("targetSdkVersion"))
    print("COMPILE_SDK=%s" % manifest.attrs.get("compileSdkVersion"))
    print("VERSION_NAME=%s" % manifest.attrs.get("versionName"))
    print("PERMISSIONS=%s" % (",".join(p.replace("android.permission.", "") for p in perms) or "none"))
    print(allowlist_line(perms))
    print("INTERNET=%s" % ("present" if "android.permission.INTERNET" in perms else "absent"))
    print("QUERY_ALL_PACKAGES=%s" % ("present" if "android.permission.QUERY_ALL_PACKAGES" in perms else "absent"))
    print("DEBUGGABLE=%s" % ("true" if app.attrs.get("debuggable") == "true" else "false"))
    print("ALLOW_BACKUP=%s" % ("false" if app.attrs.get("allowBackup") == "false" else "true"))
    print("EXPORTED=%s" % ",".join(exported))
    print("HOME_FILTER=%s" % yn(home))
    print("LISTENER_BIND_PERMISSION=%s" % yn(listener))
    print("LAUNCHER_QUERY=%s" % yn(query))
    print("LAUNCHER_FILTER=%s" % yn(launcher_filter))
    return 1 if rejected_permissions(perms) else 0


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "allowlist":
        sys.exit(allowlist_manifest(sys.argv[2]))
    sys.exit(main())
