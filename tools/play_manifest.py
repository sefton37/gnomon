"""The K1 manifest promise, machine-proved on the MERGED release manifest (spec S31 / K1, DoD-8).

    play_manifest.py run [--xml PATH]     check the merged release manifest; prints PLAY_MANIFEST ...
    play_manifest.py selftest             feed a good tree and thirteen bad ones; every bad one must be rejected

What K1 may change in the manifest, and nothing else: ZERO uses-permission (no INTERNET, READ_CONTACTS, READ_CALENDAR,
PACKAGE_USAGE_STATS or anything else), exactly the components that were exported before K1 (MainActivity and the notification
listener), and exactly ONE new intent filter, on MainActivity: ACTION_SEND with CATEGORY_DEFAULT and mimeType text/plain (the
share sheet, which needs no permission). The older gate (make zt-manifest) reads the same file two ways and keeps its own twelve
mutants; this one is about what K1 added.
"""
import copy
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import zt_manifest as zm  # noqa: E402

SEND = "android.intent.action.SEND"
DEFAULT = "android.intent.category.DEFAULT"
PRE_K1_EXPORTED = {zm.MAIN_ACTIVITY, "ai.talkingrock.gnomon.GnomonListenerService"}
PERMISSION_TAGS = ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")


def filter_parts(f):
    return ({a.attrs.get("name") for a in f.find("action")}, {c.attrs.get("name") for c in f.find("category")},
            [d.attrs for d in f.find("data")])


def check(tree):
    """Every violated assertion for [tree] as a list of strings (empty means accepted)."""
    bad = []
    apps = tree.find("application")
    if len(apps) != 1:
        return ["one application element required"]
    comps = [c for c in apps[0].kids if c.tag in zm.COMPONENTS]
    perms = [k.attrs.get("name") for k in tree.kids if k.tag in PERMISSION_TAGS]
    if perms:
        bad.append("uses-permission present: %s" % perms)
    names = {c.attrs.get("name") for c in comps if zm.exported(c)}
    if names != PRE_K1_EXPORTED:
        bad.append("exported set is %s, not the pre-K1 pair" % sorted(n for n in names if n))
    send_on = []
    for c in comps:
        for f in c.find("intent-filter"):
            if SEND in filter_parts(f)[0] or "android.intent.action.SEND_MULTIPLE" in filter_parts(f)[0]:
                send_on.append((c.attrs.get("name"), f))
    if [n for n, _ in send_on] != [zm.MAIN_ACTIVITY]:
        bad.append("ACTION_SEND filters are on %s, expected exactly one, on MainActivity" % [n for n, _ in send_on])
    for _, f in send_on[:1]:
        actions, cats, data = filter_parts(f)
        if actions != {SEND}:
            bad.append("the share filter's actions are %s" % sorted(actions))
        if cats != {DEFAULT}:
            bad.append("the share filter's categories are %s, expected only CATEGORY_DEFAULT" % sorted(c for c in cats if c))
        if len(data) != 1 or data[0] != {"mimeType": "text/plain"}:
            bad.append("the share filter's data is %s, expected exactly mimeType text/plain" % data)
    main = [c for c in comps if c.attrs.get("name") == zm.MAIN_ACTIVITY]
    if len(main) != 1:
        bad.append("MainActivity missing")
    elif len(main[0].find("intent-filter")) != 3:
        bad.append("MainActivity has %d intent filters, expected the two it had plus the share filter" % len(main[0].find("intent-filter")))
    # Every data element in the manifest is that one: no deep link anywhere else.
    if sum(1 for n in tree.walk() if n.tag == "data") > 1:
        bad.append("more than one data element in the manifest")
    return bad


def mutants(good):
    out = []

    def make(label, fn):
        t = copy.deepcopy(good)
        app = t.find("application")[0]
        fn(t, app, [c for c in app.kids if c.attrs.get("name") == zm.MAIN_ACTIVITY][0])
        out.append((label, t))

    def share(main):
        return [f for f in main.find("intent-filter") if SEND in filter_parts(f)[0]][0]

    def perm(name):
        return lambda t, a, m: t.kids.append(zm.Node("uses-permission", {"name": "android.permission." + name}))

    make("INTERNET", perm("INTERNET"))
    make("READ_CONTACTS", perm("READ_CONTACTS"))
    make("READ_CALENDAR", perm("READ_CALENDAR"))
    make("PACKAGE_USAGE_STATS", perm("PACKAGE_USAGE_STATS"))
    make("extra exported receiver", lambda t, a, m: a.kids.append(zm.Node("receiver", {"name": "x.R", "exported": "true"})))
    make("mime */*", lambda t, a, m: share(m).find("data")[0].attrs.__setitem__("mimeType", "*/*"))
    make("mime text/*", lambda t, a, m: share(m).find("data")[0].attrs.__setitem__("mimeType", "text/*"))
    make("no CATEGORY_DEFAULT", lambda t, a, m: share(m).kids.__delitem__(slice(1, 2)))
    make("second share filter", lambda t, a, m: m.kids.append(copy.deepcopy(share(m))))

    def move(t, a, m):
        f = share(m)
        m.kids.remove(f)
        [c for c in a.kids if c.attrs.get("name", "").endswith("GnomonListenerService")][0].kids.append(f)
    make("share filter moved to the listener", move)
    make("SEND_MULTIPLE", lambda t, a, m: share(m).find("action")[0].attrs.__setitem__("name", "android.intent.action.SEND_MULTIPLE"))
    make("scheme on the share filter", lambda t, a, m: share(m).find("data")[0].attrs.__setitem__("scheme", "https"))
    make("share filter removed", lambda t, a, m: m.kids.remove(share(m)))
    return out


def run(argv):
    path = argv[argv.index("--xml") + 1] if "--xml" in argv else zm.XML_DEFAULT
    if not os.path.isfile(path):
        print("NEED_BUILD: run make build-release first (no merged release manifest at %s)" % path, file=sys.stderr)
        return 2
    tree = zm.read_xml(path)
    problems = check(tree)
    for p in problems:
        print("PROBLEM", p, file=sys.stderr)
    ok, caught, total = selftest(tree)
    sends = sum(1 for n in tree.walk() if n.tag == "action" and n.attrs.get("name") == SEND)
    perms = sum(1 for k in tree.kids if k.tag in PERMISSION_TAGS)
    print("PLAY_MANIFEST permissions=%d send_filters=%d accepted=%d selftest_good_accepted=%d mutants=%d caught=%d"
          % (perms, sends, int(not problems), int(ok), total, caught))
    return 0 if (not problems and ok and caught == total) else 1


def selftest(tree):
    """The checker on a good tree (the real one with the canonical share filter) and its mutants: (good accepted, caught, total)."""
    good = zm.with_k1_filter(tree)
    muts = mutants(good)
    caught = 0
    for label, t in muts:
        if check(t):
            caught += 1
        else:
            print("NOT_CAUGHT", label, file=sys.stderr)
    return (not check(good), caught, len(muts))


if __name__ == "__main__":
    cmd = sys.argv[1:2]
    if cmd == ["run"]:
        sys.exit(run(sys.argv[2:]))
    if cmd == ["selftest"]:
        base = zm.read_xml(sys.argv[sys.argv.index("--xml") + 1] if "--xml" in sys.argv else zm.XML_DEFAULT)
        ok, caught, total = selftest(base)
        print("PLAY_MANIFEST_SELFTEST good_accepted=%d mutants=%d caught=%d" % (int(ok), total, caught))
        sys.exit(0 if ok and caught == total else 1)
    sys.exit(2)
