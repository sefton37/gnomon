"""Backup and device-transfer rules for the zero-trust work (spec 675, DOD-6).

    zt_backup.py run

The data-extraction rules must exclude every domain the platform documents, by name, in both the cloud-backup and the
device-transfer section, with no include element. The manifest must point at the file, no code in main may use external
storage or the media store, and every private store must sit in noBackupFilesDir (never filesDir or an external path).
The selftest feeds rules files that are missing a domain, hold an include element, or are reduced to the four domains of
the earlier spec, and requires each to be rejected.
"""
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RULES = os.path.join(ROOT, "app/src/main/res/xml/data_extraction_rules.xml")
MANIFEST = os.path.join(ROOT, "app/src/main/AndroidManifest.xml")
MAIN = os.path.join(ROOT, "app/src/main/java")
DOMAINS = ["root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref"]
SECTIONS = ["cloud-backup", "device-transfer"]
# Private stores and where each must live: a file that names these must build the path from noBackupFilesDir.
STORE_FILES = {"LearnerStore.kt": "noBackupFilesDir", "memory/MemoryStore.kt": "noBackupFilesDir", "memory/KeyVault.kt": "noBackupFilesDir"}
BANNED_STORAGE = r"getExternalFilesDir|getExternalCacheDir|externalMediaDirs|Environment\.getExternalStorage|Environment\.DIRECTORY_|MediaStore|getExternalStorage"


def rule_problems(text):
    """Every way [text] fails the rules, as a list of strings."""
    bad = []
    try:
        root = ET.fromstring(text)
    except ET.ParseError as e:
        return ["unparseable: %s" % e]
    if root.tag != "data-extraction-rules":
        bad.append("root element is %s" % root.tag)
    if any(el.tag == "include" for el in root.iter()):
        bad.append("include element present")
    for name in SECTIONS:
        sec = root.find(name)
        if sec is None:
            bad.append("section %s missing" % name)
            continue
        have = {e.attrib.get("domain") for e in sec.findall("exclude") if e.attrib.get("path") == "."}
        for d in DOMAINS:
            if d not in have:
                bad.append("%s does not exclude %s" % (name, d))
    return bad


def store_problems(sources):
    """[sources] maps a path under main to its text. Returns the violations of the storage rules."""
    bad = []
    for path, text in sources.items():
        body = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        body = re.sub(r"(?m)^\s*//.*$", "", body)
        if re.search(BANNED_STORAGE, body):
            bad.append("external storage or media store used in " + path)
    for name, anchor in STORE_FILES.items():
        text = sources.get(name)
        if text is None:
            bad.append("store file %s missing" % name)
        elif anchor not in text or re.search(r"[^.\w]filesDir\b|\bgetFilesDir\b", re.sub(r"/\*.*?\*/", "", text, flags=re.S)):
            bad.append("%s does not keep its file in %s" % (name, anchor))
    return bad


def read_sources():
    out = {}
    pkg = os.path.join(MAIN, "ai", "talkingrock", "gnomon")
    for d, _dirs, names in os.walk(MAIN):
        for n in names:
            if n.endswith(".kt"):
                full = os.path.join(d, n)
                with open(full, encoding="utf-8") as f:
                    out[os.path.relpath(full, pkg).replace(os.sep, "/")] = f.read()
    return out


def selftest(good):
    def without(domain):
        return re.sub(r'\s*<exclude domain="%s" path="\." />' % domain, "", good, count=1)
    inputs = {d: without(d) for d in DOMAINS}
    inputs["include element"] = good.replace("</cloud-backup>", '<include domain="file" path="." /></cloud-backup>')
    four = good
    for d in DOMAINS[4:]:
        four = re.sub(r'\s*<exclude domain="%s" path="\." />' % d, "", four)
    inputs["four domains only"] = four
    inputs["one section only"] = re.sub(r"<device-transfer>.*</device-transfer>", "", good, flags=re.S)
    caught = sum(1 for t in inputs.values() if rule_problems(t))
    store_control = int(bool(store_problems({"Planted.kt": "val d = Environment.get" + "ExternalStorageDirectory()"})))
    return len(inputs), caught, store_control


def run():
    with open(RULES, encoding="utf-8") as f:
        good = f.read()
    problems = rule_problems(good)
    with open(MANIFEST, encoding="utf-8") as f:
        if "android:dataExtractionRules=\"@xml/data_extraction_rules\"" not in f.read():
            problems.append("manifest does not point at the rules file")
    # The pre-Android-12 file lint requires beside it: every domain excluded by name, no include element.
    with open(os.path.join(ROOT, "app/src/main/res/xml/backup_rules.xml"), encoding="utf-8") as f:
        legacy = ET.fromstring(f.read())
    if any(el.tag == "include" for el in legacy.iter()):
        problems.append("backup_rules.xml has an include element")
    for d in DOMAINS[:5]:
        if not any(e.attrib.get("domain") == d for e in legacy.findall("exclude")):
            problems.append("backup_rules.xml does not exclude " + d)
    problems += store_problems(read_sources())
    planted, caught, store_control = selftest(good)
    for p in problems:
        print("PROBLEM", p, file=sys.stderr)
    print("ZT_BACKUP domains=%d sections=%d problems=%d planted=%d caught=%d store_control=%d"
          % (len(DOMAINS), len(SECTIONS), len(problems), planted, caught, store_control))
    return 0 if (not problems and planted == caught and store_control == 1) else 1


if __name__ == "__main__":
    sys.exit(run() if sys.argv[1:2] == ["run"] else 2)
