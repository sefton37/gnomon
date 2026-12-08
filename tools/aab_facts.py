"""Facts read from the release app bundle: the install-time model pack, the size limits and the absence of Play libraries.

    aab_facts.py stage     make sure the pack has a model file; a small stand-in is written when the real one is absent
    aab_facts.py facts     read the bundle and print the seven fact lines
    aab_facts.py unstage   remove the stand-in again (the real model is never touched)

The bundle is read as a zip, so no bundle tool is needed. The pack's compiled manifest holds the delivery element as text,
which is how the install-time claim is read. Limits are the ones in docs/MODELS.md: 1.5 GB for one asset pack, 500 MB for the
base module. With a stand-in the pack size is checked against the stand-in; with the real file, against the pinned byte count.
"""
import os
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch_model  # noqa: E402  (the pin in docs/MODELS.md)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSET = fetch_model.DEST
AAB = os.path.join(ROOT, "app", "build", "outputs", "bundle", "release", "app-release.aab")
PACK_LIMIT = 1_500_000_000
BASE_LIMIT = 500_000_000
STAND_IN = b"GGUF stand-in for the bundle check; not a model\n"
MARK = os.path.join(ROOT, "build", "aab-stand-in.mark")


def stage():
    if os.path.isfile(ASSET):
        return 0
    os.makedirs(os.path.dirname(ASSET), exist_ok=True)
    with open(ASSET, "wb") as fh:
        fh.write(STAND_IN)
    os.makedirs(os.path.dirname(MARK), exist_ok=True)
    open(MARK, "w").close()
    return 0


def unstage():
    if os.path.isfile(MARK):
        os.remove(ASSET)
        os.remove(MARK)
    return 0


def facts():
    _, _, size, _ = fetch_model.pin()
    with zipfile.ZipFile(AAB) as z:
        infos = z.infolist()
        names = [i.filename for i in infos]
        pack_manifest = z.read("modelpack/manifest/AndroidManifest.xml") if "modelpack/manifest/AndroidManifest.xml" in names else b""
        pack_name = "modelpack" if pack_manifest else "none"
        delivery = "install-time" if b"install-time" in pack_manifest else "unknown"
        assets = [n for n in names if n.startswith("modelpack/assets/")]
        asset = "assets/models/gnomon-chat.gguf" if "modelpack/assets/models/gnomon-chat.gguf" in names else "none"
        pack_bytes = sum(i.file_size for i in infos if i.filename.startswith("modelpack/"))
        base_bytes = sum(i.file_size for i in infos if i.filename.startswith("base/"))
        real = any(i.filename == "modelpack/assets/models/gnomon-chat.gguf" and i.file_size == size for i in infos)
        abis = sorted({n.split("/")[2] for n in names if n.startswith("base/lib/") and n.count("/") >= 3})
        meta = b"".join(z.read(n) for n in names if n.startswith("BUNDLE-METADATA/") and n.endswith(".pb"))
        meta += pack_manifest + z.read("base/manifest/AndroidManifest.xml") if "base/manifest/AndroidManifest.xml" in names else b""
    play = [s for s in (b"com.google.android.play", b"asset-delivery", b"feature-delivery", b"play-core", b"play-services")
            if s in meta]
    pack_ok = bool(assets) and pack_bytes <= PACK_LIMIT and (pack_bytes >= size if real else pack_bytes < size)
    print("PACK_NAME=%s" % pack_name)
    print("PACK_DELIVERY=%s" % delivery)
    print("PACK_ASSET=%s" % asset)
    print("PACK_SIZE_OK=%s" % ("yes" if pack_ok else "no"))
    print("BASE_SIZE_OK=%s" % ("yes" if 0 < base_bytes <= BASE_LIMIT else "no"))
    print("NATIVE_ABIS=%s" % (",".join(abis) if abis else "none"))
    print("PLAY_LIBS=%s" % ("none" if not play else ",".join(p.decode() for p in play)))
    print("PACK_MODEL=%s" % ("real" if real else "stand-in"), file=sys.stderr)
    return 0


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "facts"
    sys.exit({"stage": stage, "unstage": unstage, "facts": facts}[cmd]())
