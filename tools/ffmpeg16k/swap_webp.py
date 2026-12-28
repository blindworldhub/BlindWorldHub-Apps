"""Smart Downloader: FFmpeg's WebP libraries made for 16 KB pages.

youtubedl-android 0.18.1 packs FFmpeg with five WebP libraries (libwebp, libwebpdecoder, libwebpdemux, libwebpmux,
libsharpyuv) that were made for 4 KB pages only, and libavcodec needs them: on a phone with 16 KB pages FFmpeg could not
start (no MP3, no joining of video and sound). This swaps them, inside lib/<abi>/libffmpeg.zip.so of the built APK,
for Termux's libwebp 1.6.0 (the same names, made for 16 KB pages). Every other file and its attributes stay as they are.
Usage: python3 swap_webp.py APK ABI DEB    (DEB: Termux's libwebp .deb for that ABI, already downloaded)
"""
import io, os, subprocess, sys, tarfile, tempfile, zipfile

NAMES = ["libwebp.so", "libwebpdecoder.so", "libwebpdemux.so", "libwebpmux.so", "libsharpyuv.so"]


def deb_files(deb):
    """The five libraries from the .deb (an ar archive with data.tar.xz inside)."""
    with tempfile.TemporaryDirectory() as d:
        subprocess.run(["ar", "x", os.path.abspath(deb)], cwd=d, check=True)
        data = [f for f in os.listdir(d) if f.startswith("data.tar")][0]
        out = {}
        with tarfile.open(os.path.join(d, data)) as t:
            for m in t.getmembers():
                n = os.path.basename(m.name)
                if n in NAMES and m.isfile():
                    out[n] = t.extractfile(m).read()
        missing = [n for n in NAMES if n not in out]
        if missing:
            sys.exit("not in the deb: %s" % missing)
        return out


def page_ok(blob):
    with tempfile.NamedTemporaryFile() as f:
        f.write(blob); f.flush()
        r = subprocess.run(["readelf", "-lW", f.name], capture_output=True, text=True, check=True).stdout
        aligns = {l.split()[-1] for l in r.splitlines() if l.strip().startswith("LOAD")}
        return aligns and all(int(a, 16) >= 0x4000 for a in aligns), aligns


def main():
    apk, abi, deb = sys.argv[1:4]
    new = deb_files(deb)
    for n, b in new.items():
        ok, aligns = page_ok(b)
        if not ok:
            sys.exit("%s is not made for 16 KB pages: %s" % (n, aligns))
    inner_name = "lib/%s/libffmpeg.zip.so" % abi
    with zipfile.ZipFile(apk) as z:
        inner = z.read(inner_name)
    src = zipfile.ZipFile(io.BytesIO(inner))
    buf = io.BytesIO()
    swapped = 0
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as dst:
        for info in src.infolist():
            data = src.read(info)
            base = os.path.basename(info.filename)
            if info.filename.startswith("usr/lib/") and base in NAMES and not info.is_dir():
                if (info.external_attr >> 28) == 0xA:      # a symbolic link stays a link
                    dst.writestr(info, data)
                    continue
                data = new[base]
                swapped += 1
            dst.writestr(info, data)
    if swapped != len(NAMES):
        sys.exit("swapped %d of %d" % (swapped, len(NAMES)))
    # the APK gets the new inner file (same name); the workflow aligns and signs it afterwards
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, inner_name)
        os.makedirs(os.path.dirname(p))
        with open(p, "wb") as f:
            f.write(buf.getvalue())
        subprocess.run(["zip", "-q", os.path.abspath(apk), inner_name], cwd=d, check=True)
    print("%s: swapped %d WebP libraries (16 KB pages), %d -> %d bytes" % (abi, swapped, len(inner), len(buf.getvalue())))


if __name__ == "__main__":
    main()
