"""Smart Downloader build helper: downloads Termux packages (Android builds of open-source programs and libraries).

Termux keeps only the newest build of each package, so a fixed file name would stop working when Termux updates it.
This reads Termux's package list for one phone kind, takes the file named there, and checks it against the SHA-256 the
list gives (the download must be exactly that file). It prints each package's version, so the build log shows them.
Usage: python3 termux_get.py ARCH OUTDIR PACKAGE...      (ARCH: aarch64, arm, x86_64, i686)
       It writes OUTDIR/<package>.deb and OUTDIR/<package>.version for each package.
"""
import hashlib
import os
import sys
import urllib.request

BASE = "https://packages.termux.dev/apt/termux-main"


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "SmartDownloader-build (Blind World Hub)"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def index(arch):
    text = fetch("%s/dists/stable/main/binary-%s/Packages" % (BASE, arch)).decode("utf-8")
    out = {}
    for block in text.split("\n\n"):
        fields = {}
        for line in block.splitlines():
            if ":" in line and not line.startswith(" "):
                k, v = line.split(":", 1)
                fields[k.strip()] = v.strip()
        if "Package" in fields:
            out[fields["Package"]] = fields
    return out


def main():
    arch, outdir, names = sys.argv[1], sys.argv[2], sys.argv[3:]
    os.makedirs(outdir, exist_ok=True)
    idx = index(arch)
    for n in names:
        f = idx.get(n)
        if not f or "Filename" not in f or "SHA256" not in f:
            sys.exit("Termux has no package %r for %s" % (n, arch))
        data = fetch("%s/%s" % (BASE, f["Filename"]))
        got = hashlib.sha256(data).hexdigest()
        if got != f["SHA256"].lower():
            sys.exit("%s: the download is not the file Termux lists (sha256 %s, listed %s)" % (n, got, f["SHA256"]))
        with open(os.path.join(outdir, n + ".deb"), "wb") as fh:
            fh.write(data)
        with open(os.path.join(outdir, n + ".version"), "w") as fh:
            fh.write(f.get("Version", "?"))
        print("%s %s for %s: %s, %d bytes, sha256 %s (as listed)" % (n, f.get("Version", "?"), arch, f["Filename"], len(data), got))


if __name__ == "__main__":
    main()
