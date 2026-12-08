"""Facts about what the release APK can reach, read from the APK itself.

    purity_facts.py [APK]

Prints two lines:
  NATIVE_FACTS network_symbols=<n> undefined_symbols_read=<n> arm64_so=<0|1>
  DEX_FACTS google_packages=<n> packages_read=<n>

The native line reads the undefined (imported) symbols of the arm64 chat library and counts every one that belongs to a
network API: sockets, name lookup, TLS or an HTTP client. The count of symbols read is printed so an empty reading cannot
pass for a clean one. The dex line lists the packages defined by the APK's own classes and counts those under a Google,
Play, ML Kit or Firebase name. Nothing is run; both readings are static.
"""
import os
import re
import subprocess
import sys
import tempfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SDK = os.environ.get("SDK", os.path.expanduser("~/Android/Sdk"))
NDK = os.path.join(SDK, "ndk", "27.2.12479018", "toolchains", "llvm", "prebuilt", "linux-x86_64", "bin")
APKANALYZER = os.path.join(SDK, "cmdline-tools", "latest", "bin", "apkanalyzer")
DEFAULT_APK = os.path.join(ROOT, "app", "build", "outputs", "apk", "release", "app-release-unsigned.apk")
LIB = "lib/arm64-v8a/libgnomon_jni.so"

NETWORK_NAMES = {
    "socket", "socketpair", "connect", "bind", "listen", "accept", "accept4", "send", "sendto", "sendmsg", "sendmmsg",
    "recv", "recvfrom", "recvmsg", "recvmmsg", "getaddrinfo", "freeaddrinfo", "getnameinfo", "gethostbyname",
    "gethostbyname2", "gethostbyaddr", "getpeername", "getsockname", "getsockopt", "setsockopt", "res_init", "res_query",
    "inet_pton", "inet_ntop", "inet_addr",
}
NETWORK_PREFIXES = ("SSL_", "TLS_", "BIO_", "curl_", "gnutls_", "mbedtls_", "nghttp", "evhttp_")
# Play, Google Mobile Services, ML Kit, Firebase and billing. Not all of com.google: androidx's futures library carries the one
# com.google.common.util.concurrent.ListenableFuture interface, a plain Java type with no Google service behind it.
GOOGLE_PREFIXES = (
    "com.google.android.play", "com.google.android.gms", "com.google.mlkit", "com.google.firebase", "com.google.android.datatransport",
    "com.android.vending", "com.android.billingclient",
)


def undefined_symbols(apk):
    with tempfile.TemporaryDirectory(prefix="gnomon-purity.") as tmp:
        with zipfile.ZipFile(apk) as z:
            if LIB not in z.namelist():
                return None
            so = z.extract(LIB, tmp)
        out = subprocess.run([os.path.join(NDK, "llvm-nm"), "-D", "--undefined-only", so], capture_output=True, text=True, check=True).stdout
    names = []
    for line in out.splitlines():
        parts = line.split()
        if parts:
            names.append(parts[-1].split("@")[0])
    return names


def is_network(name):
    return name in NETWORK_NAMES or name.startswith(NETWORK_PREFIXES)


def dex_packages(apk):
    out = subprocess.run([APKANALYZER, "dex", "packages", "--defined-only", apk], capture_output=True, text=True, check=True).stdout
    names = []
    for line in out.splitlines():
        m = re.match(r"^P\s+\S+\s+\d+\s+\d+\s+\d+\s+(\S+)$", line.strip())
        if m and m.group(1) != "<TOTAL>":
            names.append(m.group(1))
    return names


def main(argv):
    apk = argv[0] if argv else DEFAULT_APK
    syms = undefined_symbols(apk)
    if syms is None:
        print("NATIVE_FACTS network_symbols=0 undefined_symbols_read=0 arm64_so=0")
    else:
        bad = [s for s in syms if is_network(s)]
        for s in bad:
            print("NETWORK_SYMBOL", s, file=sys.stderr)
        print("NATIVE_FACTS network_symbols=%d undefined_symbols_read=%d arm64_so=1" % (len(bad), len(syms)))
    pkgs = dex_packages(apk)
    google = [p for p in pkgs if p.startswith(GOOGLE_PREFIXES)]
    for p in google:
        print("GOOGLE_PACKAGE", p, file=sys.stderr)
    print("DEX_FACTS google_packages=%d packages_read=%d" % (len(google), len(pkgs)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
