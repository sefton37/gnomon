"""Merged-manifest assertions for the zero-trust work (spec 675, DOD-5).

    zt_manifest.py run [--xml PATH] [--apk PATH]

The release manifest is read two independent ways, the processed merged manifest XML (Gradle's output) and the manifest
inside the built release APK (aapt2 dump xmltree). Each is turned into the same tree, the same assertions run over both, and
the two trees must agree on the facts. The selftest feeds twelve mutated trees (and one mutated aapt-style dump) and must
reject every one while accepting the real one.
"""
import copy
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
XML_DEFAULT = os.path.join(ROOT, "app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")
APK_DEFAULT = os.path.join(ROOT, "app/build/outputs/apk/release/app-release-unsigned.apk")
AAPT2 = os.path.join(os.environ.get("BUILD_TOOLS", os.path.expanduser("~/Android/Sdk/build-tools/36.0.0")), "aapt2")
RES_XML = os.path.join(ROOT, "app/src/main/res/xml")
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
COMPONENTS = ("activity", "activity-alias", "service", "receiver", "provider")
EXPECTED_EXPORTED = {"ai.talkingrock.gnomon.MainActivity", "ai.talkingrock.gnomon.GnomonListenerService"}
APP_CLASS = "ai.talkingrock.gnomon.GnomonApp"
LISTENER_PERMISSION = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
LISTENER_ACTION = "android.service.notification.NotificationListenerService"
MAIN_FILTERS = {
    frozenset({"action:android.intent.action.MAIN", "category:android.intent.category.LAUNCHER"}),
    frozenset({"action:android.intent.action.MAIN", "category:android.intent.category.HOME", "category:android.intent.category.DEFAULT"}),
}
# Spec S31 (K1): the one share-sheet filter MainActivity gains.
SEND_ACTION = "android.intent.action.SEND"
SEND_FILTER = frozenset({"action:" + SEND_ACTION, "category:android.intent.category.DEFAULT"})


class Node:
    def __init__(self, tag, attrs=None):
        self.tag = tag
        self.attrs = attrs or {}
        self.kids = []

    def find(self, tag):
        return [k for k in self.kids if k.tag == tag]

    def walk(self):
        yield self
        for k in self.kids:
            yield from k.walk()


def from_xml(text):
    def conv(el):
        n = Node(el.tag, {k.replace(ANDROID_NS, ""): v for k, v in el.attrib.items()})
        n.kids = [conv(c) for c in el]
        return n
    return conv(ET.fromstring(text))


def from_aapt(text):
    root, stack = None, []
    for line in text.splitlines():
        m = re.match(r"^(\s*)E: ([\w-]+)", line)
        if m:
            node = Node(m.group(2))
            indent = len(m.group(1))
            while stack and stack[-1][0] >= indent:
                stack.pop()
            if stack:
                stack[-1][1].kids.append(node)
            else:
                root = node
            stack.append((indent, node))
            continue
        m = re.match(r"^\s*A: (?:[^\s=(]*:)?([A-Za-z0-9_.-]+)(?:\(0x[0-9a-f]+\))?=(.*)$", line)
        if m and stack:
            raw = m.group(2)
            q = re.match(r'^"(.*?)"(?: \(Raw:.*)?$', raw)
            value = q.group(1) if q else ("@ref" if raw.startswith("@0x") else raw)
            stack[-1][1].attrs[m.group(1)] = value
    return root


def exported(comp):
    flag = comp.attrs.get("exported")
    if flag is None:
        return bool(comp.find("intent-filter"))
    return flag == "true"


def filters(comp):
    out = []
    for f in comp.find("intent-filter"):
        out.append(frozenset({"action:" + a.attrs.get("name", "") for a in f.find("action")}
                             | {"category:" + c.attrs.get("name", "") for c in f.find("category")}))
    return out


def facts(tree):
    """The facts both readers must agree on."""
    app = (tree.find("application") or [Node("application")])[0]
    comps = []
    for c in app.kids:
        if c.tag in COMPONENTS:
            comps.append((c.tag, c.attrs.get("name"), exported(c), c.attrs.get("permission"), tuple(sorted(map(sorted, filters(c))))))
    perms = sorted(k.attrs.get("name", "") for k in tree.kids if k.tag in ("uses-permission", "uses-permission-sdk-23", "permission"))
    return {
        "components": sorted(comps, key=str),
        "permissions": perms,
        "allowBackup": app.attrs.get("allowBackup"),
        "debuggable": app.attrs.get("debuggable"),
        "cleartext": app.attrs.get("usesCleartextTraffic"),
        "dataExtractionRules": "present" if "dataExtractionRules" in app.attrs else None,
        "appName": app.attrs.get("name"),
    }


def resolves(value):
    """@xml/<name> must name an existing resource file. An aapt reading carries a compiled id, which resolved at build."""
    if value == "@ref":
        return True
    m = re.match(r"^@xml/([A-Za-z0-9_]+)$", value or "")
    return bool(m) and os.path.isfile(os.path.join(RES_XML, m.group(1) + ".xml"))


def assertions(tree):
    """Every violated assertion for [tree] as a list of strings (empty means accepted)."""
    bad = []
    apps = tree.find("application")
    if len(apps) != 1:
        return ["one application element required"]
    app = apps[0]
    comps = [c for c in app.kids if c.tag in COMPONENTS]
    names = {c.attrs.get("name") for c in comps if exported(c)}
    if names != EXPECTED_EXPORTED:
        bad.append("exported set is %s" % sorted(names, key=str))
    for c in comps:
        if c.tag in ("provider", "receiver") and c.attrs.get("exported") != "false":
            bad.append("%s %s is not exported=false" % (c.tag, c.attrs.get("name")))
        if c.attrs.get("name") == "ai.talkingrock.gnomon.GnomonListenerService":
            if c.attrs.get("permission") != LISTENER_PERMISSION:
                bad.append("listener permission is %r" % c.attrs.get("permission"))
            if filters(c) != [frozenset({"action:" + LISTENER_ACTION})]:
                bad.append("listener filters changed")
        if c.attrs.get("name") == "ai.talkingrock.gnomon.MainActivity":
            if c.attrs.get("taskAffinity") != "":
                bad.append("MainActivity taskAffinity is not empty")
            # Spec S31 (K1): the two entry filters plus exactly one share-sheet filter (ACTION_SEND, CATEGORY_DEFAULT, text/plain).
            if set(filters(c)) != MAIN_FILTERS | {SEND_FILTER} or len(filters(c)) != 3:
                bad.append("MainActivity filters are not exactly MAIN/LAUNCHER, MAIN/HOME/DEFAULT and the K1 share filter")
    perms = [k for k in tree.kids if k.tag in ("uses-permission", "uses-permission-sdk-23", "permission")]
    extra = [p.attrs.get("name") for p in perms if p.attrs.get("name") != "android.permission.PACKAGE_USAGE_STATS"]
    if extra:
        bad.append("permissions present: %s" % extra)
    # No deep link: the only data element allowed is the K1 share filter's mimeType text/plain, on MainActivity's SEND filter.
    share_data = [d for c in comps if c.attrs.get("name") == "ai.talkingrock.gnomon.MainActivity"
                  for f in c.find("intent-filter") if {a.attrs.get("name") for a in f.find("action")} == {SEND_ACTION}
                  for d in f.find("data")]
    if any(n.tag == "data" and not any(n is d for d in share_data) for n in tree.walk()):
        bad.append("a data element exists (deep link)")
    if len(share_data) > 1 or any(d.attrs != {"mimeType": "text/plain"} for d in share_data):
        bad.append("the share filter's data is not exactly mimeType text/plain")
    if app.attrs.get("allowBackup") != "false":
        bad.append("allowBackup is not false")
    if not resolves(app.attrs.get("dataExtractionRules")):
        bad.append("dataExtractionRules missing or unresolved")
    if app.attrs.get("debuggable") not in (None, "false"):
        bad.append("debuggable present")
    if app.attrs.get("usesCleartextTraffic") == "true":
        bad.append("usesCleartextTraffic true")
    name = app.attrs.get("name") or ""
    if name not in (APP_CLASS, ".GnomonApp"):
        bad.append("application class is %r" % name)
    if exported(app) and "exported" in app.attrs or app.find("intent-filter"):
        bad.append("application declared exported or given an intent filter")
    return bad


def mutants(tree):
    """Twelve mutated copies of [tree], each with a short label."""
    out = []

    def make(label, fn):
        t = copy.deepcopy(tree)
        fn(t, t.find("application")[0])
        out.append((label, t))

    def comp(t, app, name):
        return [c for c in app.kids if c.attrs.get("name") == name][0]

    make("exported provider", lambda t, a: [c.attrs.__setitem__("exported", "true") for c in a.find("provider")])
    make("exported receiver", lambda t, a: a.kids.append(Node("receiver", {"name": "x.R", "exported": "true"})))
    make("INTERNET", lambda t, a: t.kids.append(Node("uses-permission", {"name": "android.permission.INTERNET"})))

    def deep(t, a):
        f = Node("intent-filter")
        f.kids.append(Node("data", {"scheme": "https"}))
        comp(t, a, "ai.talkingrock.gnomon.MainActivity").kids.append(f)
    make("deep link", deep)
    make("allowBackup true", lambda t, a: a.attrs.__setitem__("allowBackup", "true"))
    make("debuggable", lambda t, a: a.attrs.__setitem__("debuggable", "true"))
    make("no dataExtractionRules", lambda t, a: a.attrs.pop("dataExtractionRules", None))
    make("taskAffinity removed", lambda t, a: comp(t, a, "ai.talkingrock.gnomon.MainActivity").attrs.pop("taskAffinity", None))
    make("third exported activity", lambda t, a: a.kids.append(Node("activity", {"name": "x.A", "exported": "true"})))
    make("listener permission removed", lambda t, a: comp(t, a, "ai.talkingrock.gnomon.GnomonListenerService").attrs.pop("permission", None))
    make("dataExtractionRules missing resource", lambda t, a: a.attrs.__setitem__("dataExtractionRules", "@xml/zt_missing_rules"))
    make("application exported", lambda t, a: a.attrs.__setitem__("exported", "true"))
    return out


MAIN_ACTIVITY = "ai.talkingrock.gnomon.MainActivity"


def with_k1_filter(tree):
    """A copy of [tree] whose MainActivity carries exactly the one K1 share-sheet filter (spec S31): ACTION_SEND, CATEGORY_DEFAULT,
    mimeType text/plain. Any ACTION_SEND filter already there is replaced, so the same call works before and after K1's manifest edit."""
    t = copy.deepcopy(tree)
    for comp in t.find("application")[0].kids:
        if comp.attrs.get("name") != MAIN_ACTIVITY:
            continue
        comp.kids = [k for k in comp.kids
                     if not (k.tag == "intent-filter" and any(a.attrs.get("name") == SEND_ACTION for a in k.find("action")))]
        f = Node("intent-filter")
        f.kids.append(Node("action", {"name": SEND_ACTION}))
        f.kids.append(Node("category", {"name": "android.intent.category.DEFAULT"}))
        f.kids.append(Node("data", {"mimeType": "text/plain"}))
        comp.kids.append(f)
    return t


def read_xml(path):
    with open(path, encoding="utf-8") as f:
        return from_xml(f.read())


def read_apk(path):
    out = subprocess.run([AAPT2, "dump", "xmltree", "--file", "AndroidManifest.xml", path], capture_output=True, text=True, check=True)
    return from_aapt(out.stdout)


def run(argv):
    xml_path = argv[argv.index("--xml") + 1] if "--xml" in argv else XML_DEFAULT
    apk_path = argv[argv.index("--apk") + 1] if "--apk" in argv else APK_DEFAULT
    if not (os.path.isfile(xml_path) and os.path.isfile(apk_path)):
        print("NEED_BUILD: run make build-release first", file=sys.stderr)
        return 2
    xml_tree, apk_tree = read_xml(xml_path), read_apk(apk_path)
    problems = ["xml: " + b for b in assertions(xml_tree)] + ["apk: " + b for b in assertions(apk_tree)]
    fx, fa = facts(xml_tree), facts(apk_tree)
    # The two readers spell a few values differently (a reference, a bare class); compare what they must share.
    agree = int(fx["components"] == fa["components"] and fx["permissions"] == fa["permissions"]
                and fx["allowBackup"] == fa["allowBackup"] and fx["debuggable"] == fa["debuggable"])
    if not agree:
        problems.append("readers disagree: %s vs %s" % (fx, fa))
    muts = mutants(xml_tree)
    caught = sum(1 for label, t in muts if assertions(t))
    for label, t in muts:
        if not assertions(t):
            print("NOT_CAUGHT", label, file=sys.stderr)
    # Negative control for the comparison itself: a tree that differs must be seen as different.
    other = copy.deepcopy(apk_tree)
    other.find("application")[0].kids.append(Node("receiver", {"name": "x.R", "exported": "false"}))
    control_disagree = int(facts(other)["components"] != fa["components"])
    # Spec S31 (K1), DoD-9: this gate must keep passing when the manifest gains the one share-sheet filter on MainActivity.
    k1_problems = assertions(with_k1_filter(xml_tree))
    for p in k1_problems:
        print("PROBLEM", "with the K1 share filter: " + p, file=sys.stderr)
    k1_accepted = int(not k1_problems)
    for p in problems:
        print("PROBLEM", p, file=sys.stderr)
    n_exported = len({c[1] for c in fx["components"] if c[2]})
    print("ZT_MANIFEST exported=%d permissions=%d readers_agree=%d accepted_current=%d mutants=%d caught=%d disagree_control=%d k1_filter_accepted=%d"
          % (n_exported, len(fx["permissions"]), agree, int(not problems), len(muts), caught, control_disagree, k1_accepted))
    return 0 if (not problems and caught == len(muts) == 12 and control_disagree == 1 and k1_accepted == 1) else 1


def xml_only(path):
    """Assertions over one merged-manifest XML (used by the mutation check, which has no APK)."""
    bad = assertions(read_xml(path))
    for p in bad:
        print("PROBLEM", p, file=sys.stderr)
    return 1 if bad else 0


if __name__ == "__main__":
    if sys.argv[1:2] == ["xml"] and len(sys.argv) > 2:
        sys.exit(xml_only(sys.argv[2]))
    sys.exit(run(sys.argv[2:]) if sys.argv[1:2] == ["run"] else 2)
