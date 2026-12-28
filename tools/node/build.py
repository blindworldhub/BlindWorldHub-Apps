"""Smart Downloader: Node.js for yt-dlp's YouTube puzzle (the "JS challenge"), in place of the slow QuickJS when it works.

yt-dlp must run YouTube's own JavaScript to unlock the video links. youtubedl-android brings QuickJS for that, which
is slow on phones. yt-dlp prefers Node.js when it is there (and falls back to QuickJS if Node fails), so the app gives
it Termux's Node.js (an Android build) as nativeLibraryDir/libnode.so.

Android unpacks only files named lib*.so from an app, and Termux's libraries have names like libicuuc.so.79, so each
library gets a new short name (libn....so). The names are changed inside the files themselves, in place (a new name is
never longer than the old one), and their search path becomes $ORIGIN (the folder they are in). With their own names,
the libraries of the first engine (Termux's older libc++_shared.so, libz.so.1 and others, found first through
LD_LIBRARY_PATH) can never be taken by mistake.

libnode.so is a tiny starter (launcher.c): it sets OPENSSL_CONF to /dev/null and starts the real Node.js
(libnodejs.so). Termux's OpenSSL looks for its settings file inside Termux's own folder; on a phone that has Termux,
another app cannot read that folder, and Node.js then stops with an OpenSSL error. Whether this starter is needed is
measured on the emulator (tools/node/jsbench.py), with and without it.

Usage: python3 build.py ARCH ABI OUT LAUNCHER_BINARY   (ARCH: aarch64 or x86_64; ABI: arm64-v8a or x86_64)
Needs readelf and ar; downloads with tools/termux_get.py.
"""
import os
import re
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PACKAGES = ["nodejs-lts", "libicu", "c-ares", "openssl", "libc++", "libsqlite", "zlib"]
SYSTEM = {"libc.so", "libm.so", "libdl.so", "liblog.so"}
TERMUX_LIB = "/data/data/com.termux/files/usr/lib"
NODE_MIN = (22, 0, 0)                  # yt-dlp's lowest Node.js
KEEP_OUT = {"libnode.so", "libnodejs.so"}

DT_NULL, DT_NEEDED, DT_STRTAB, DT_SYMTAB, DT_STRSZ, DT_SONAME, DT_RPATH, DT_RUNPATH = 0, 1, 5, 6, 10, 14, 15, 29
DT_VERNEED, DT_VERNEEDNUM, DT_VERDEF, DT_VERDEFNUM = 0x6ffffffe, 0x6fffffff, 0x6ffffffc, 0x6ffffffd
PT_LOAD, PT_DYNAMIC = 1, 2
SHT_DYNSYM = 11


def elf_hash(name):
    h = 0
    for ch in name.encode():
        h = ((h << 4) + ch) & 0xffffffff
        g = h & 0xf0000000
        if g:
            h ^= g >> 24
        h &= ~g & 0xffffffff
    return h


class Elf:
    """Just enough of a 64-bit little-endian ELF file to read and change its dynamic strings in place."""

    def __init__(self, path):
        self.path = path
        with open(path, "rb") as f:
            self.b = bytearray(f.read())
        b = self.b
        if b[:4] != b"\x7fELF" or b[4] != 2 or b[5] != 1:
            raise ValueError("%s: not a 64-bit little-endian ELF file" % path)
        self.phoff, = struct.unpack_from("<Q", b, 0x20)
        self.shoff, = struct.unpack_from("<Q", b, 0x28)
        self.phentsize, self.phnum, self.shentsize, self.shnum = struct.unpack_from("<HHHH", b, 0x36)
        self.ph = [struct.unpack_from("<IIQQQQQQ", b, self.phoff + i * self.phentsize) for i in range(self.phnum)]
        dyn = [p for p in self.ph if p[0] == PT_DYNAMIC]
        if not dyn:
            raise ValueError("%s: no dynamic section" % path)
        self.dyn_off = dyn[0][2]
        self.dyn = []                  # (file offset of the entry, tag, value)
        off = self.dyn_off
        while True:
            tag, val = struct.unpack_from("<qQ", b, off)
            self.dyn.append((off, tag, val))
            if tag == DT_NULL:
                break
            off += 16
        self.strtab = self.v2o(self.one(DT_STRTAB))
        self.strsz = self.one(DT_STRSZ)

    def one(self, tag):
        v = [val for _, t, val in self.dyn if t == tag]
        return v[0] if v else None

    def v2o(self, vaddr):
        for p in self.ph:
            if p[0] == PT_LOAD and p[3] <= vaddr < p[3] + p[5]:
                return vaddr - p[3] + p[2]
        raise ValueError("%s: address %x is in no loaded part" % (self.path, vaddr))

    def s(self, off):
        start = self.strtab + off
        end = self.b.index(0, start)
        return self.b[start:end].decode()

    def entries(self, tag):
        return [(o, val) for o, t, val in self.dyn if t == tag]

    def referenced(self):
        """Every place that points into the string table: (offset in the table, what it is, where its hash is)."""
        refs = []
        for o, t, val in self.dyn:
            if t in (DT_NEEDED, DT_SONAME, DT_RPATH, DT_RUNPATH):
                refs.append((val, "dynamic", None))
        b = self.b
        # dynamic symbols: from the section table
        for i in range(self.shnum):
            sh = struct.unpack_from("<IIQQQQIIQQ", b, self.shoff + i * self.shentsize)
            if sh[1] == SHT_DYNSYM and sh[9]:
                for k in range(sh[5] // sh[9]):
                    refs.append((struct.unpack_from("<I", b, sh[4] + k * sh[9])[0], "symbol", None))
        if self.shnum == 0 and self.one(DT_SYMTAB) is not None:
            raise ValueError("%s: no section table, the symbol names cannot be checked" % self.path)
        # libraries and versions it needs
        vn, n = self.one(DT_VERNEED), self.one(DT_VERNEEDNUM) or 0
        if vn is not None:
            off = self.v2o(vn)
            for _ in range(n):
                _ver, cnt, vn_file, vn_aux, vn_next = struct.unpack_from("<HHIII", b, off)
                refs.append((vn_file, "verneed file", None))
                a = off + vn_aux
                for _ in range(cnt):
                    _h, _fl, _oth, vna_name, vna_next = struct.unpack_from("<IHHII", b, a)
                    refs.append((vna_name, "verneed name", a))          # its hash is at offset a
                    if not vna_next:
                        break
                    a += vna_next
                if not vn_next:
                    break
                off += vn_next
        # versions it gives
        vd, n = self.one(DT_VERDEF), self.one(DT_VERDEFNUM) or 0
        if vd is not None:
            off = self.v2o(vd)
            for _ in range(n):
                _ver, _fl, _ndx, cnt, _hash, vd_aux, vd_next = struct.unpack_from("<HHHHIII", b, off)
                a = off + vd_aux
                for k in range(cnt):
                    vda_name, vda_next = struct.unpack_from("<II", b, a)
                    refs.append((vda_name, "verdef name", off + 8 if k == 0 else None))   # vd_hash is at off + 8
                    if not vda_next:
                        break
                    a += vda_next
                if not vd_next:
                    break
                off += vd_next
        return refs

    def replace(self, off, new):
        """Writes a new string over the one at this table offset (never longer), and fixes hashes that name it."""
        old = self.s(off)
        if len(new) > len(old):
            raise ValueError("%s: %r is longer than %r" % (self.path, new, old))
        start, end = self.strtab + off, self.strtab + off + len(old)
        for r, what, _ in self.referenced():
            if off < r <= off + len(old) - 1:
                raise ValueError("%s: %s points inside %r, it cannot be changed in place" % (self.path, what, old))
        self.b[start:end] = new.encode() + b"\0" * (len(old) - len(new))
        for r, what, hash_at in self.referenced():
            if r == off and hash_at is not None:
                struct.pack_into("<I", self.b, hash_at, elf_hash(new))

    def verneed_files(self):
        """Table offsets of the library names in the "versions needed" list (Android checks them against DT_NEEDED)."""
        out = []
        vn, n = self.one(DT_VERNEED), self.one(DT_VERNEEDNUM) or 0
        if vn is not None:
            off = self.v2o(vn)
            for _ in range(n):
                _ver, _cnt, vn_file, _aux, vn_next = struct.unpack_from("<HHIII", self.b, off)
                out.append(vn_file)
                if not vn_next:
                    break
                off += vn_next
        return out

    def needed(self):
        return [self.s(v) for _, v in self.entries(DT_NEEDED)]

    def soname(self):
        v = self.entries(DT_SONAME)
        return self.s(v[0][1]) if v else None

    def runpath(self):
        v = self.entries(DT_RUNPATH) or self.entries(DT_RPATH)
        return self.s(v[0][1]) if v else None

    def save(self, path):
        with open(path, "wb") as f:
            f.write(self.b)


def aligns(path):
    out = subprocess.run(["readelf", "-lW", path], capture_output=True, text=True, check=True).stdout
    return {int(l.split()[-1], 16) for l in out.splitlines() if l.strip().startswith("LOAD")}


def safe(member, path):
    """Python's safe unpacking; a file it refuses (a link out of the folder, say) is left out and named in the log."""
    try:
        return tarfile.data_filter(member, path)
    except tarfile.FilterError as ex:
        print("   left out of the unpacking: %s (%s)" % (member.name, ex))
        return None


def new_name(old, taken):
    stem = re.sub(r"[^a-z0-9]", "", old[3:old.index(".so")].lower())
    for cut in range(len(stem), 0, -1):
        n = "libn" + stem[:cut] + ".so"
        if len(n) <= len(old) and n not in taken:
            return n
    raise ValueError("no short new name for " + old)


def main():
    arch, abi, out, launcher = sys.argv[1:5]
    dest = os.path.join(out, abi)
    os.makedirs(dest, exist_ok=True)
    work = tempfile.mkdtemp()
    try:
        debs = os.path.join(work, "debs")
        subprocess.run([sys.executable, "-I", os.path.join(HERE, "..", "termux_get.py"), arch, debs] + PACKAGES, check=True)
        node_version = open(os.path.join(debs, "nodejs-lts.version")).read().strip()
        vt = tuple(int(x) for x in re.findall(r"\d+", node_version)[:3])
        if vt < NODE_MIN:
            sys.exit("Node.js %s is older than yt-dlp needs" % node_version)
        root = os.path.join(work, "root")
        for p in PACKAGES:
            d = os.path.join(work, "x-" + p)
            os.makedirs(d)
            subprocess.run(["ar", "x", os.path.join(debs, p + ".deb")], cwd=d, check=True)
            data = [f for f in os.listdir(d) if f.startswith("data.tar")][0]
            with tarfile.open(os.path.join(d, data)) as t:
                t.extractall(root, filter=safe)
        usr = os.path.join(root, TERMUX_LIB.lstrip("/"))
        node_bin = os.path.join(root, "data/data/com.termux/files/usr/bin/node")

        # the libraries Node.js needs, and theirs, until only Android's own are left
        files, todo = {}, [("node", node_bin)]
        while todo:
            name, path = todo.pop()
            if name in files:
                continue
            real = os.path.realpath(path)
            files[name] = real
            for n in Elf(real).needed():
                if n in SYSTEM or n in files:
                    continue
                p = os.path.join(usr, n)
                if not os.path.exists(p):
                    sys.exit("%s needs %s, which is in none of the Termux packages %s" % (name, n, PACKAGES))
                todo.append((n, p))
        libs = sorted(k for k in files if k != "node")
        taken = set(KEEP_OUT)
        rename = {}
        for n in libs:
            rename[n] = new_name(n, taken)
            taken.add(rename[n])
        print("Node.js %s needs: %s" % (node_version, ", ".join("%s -> %s" % (k, rename[k]) for k in libs)))

        for name, real in files.items():
            e = Elf(real)
            # the names of the libraries it needs, also in its "versions needed" list (often the same string)
            for val in [v for _, v in e.entries(DT_NEEDED)] + e.verneed_files():
                n = e.s(val)
                if n in rename:
                    e.replace(val, rename[n])
            if name != "node":
                so = e.entries(DT_SONAME)
                if so:
                    e.replace(so[0][1], rename[name])
                else:
                    print("   (%s has no SONAME; its file name is enough)" % name)
            needs_own = any(n not in SYSTEM for n in e.needed())
            left = [e.s(v) for v in e.verneed_files() if e.s(v) not in SYSTEM and e.s(v) not in rename.values()]
            if left:
                sys.exit("%s: versions needed from %s, which was not renamed" % (name, left))
            rp = e.entries(DT_RUNPATH) or e.entries(DT_RPATH)
            if rp:
                e.replace(rp[0][1], "$ORIGIN")
                for o, t, v in e.dyn:
                    if t == DT_RPATH:      # Android reads only DT_RUNPATH
                        struct.pack_into("<q", e.b, o, DT_RUNPATH)
            elif needs_own:
                sys.exit("%s needs other Termux libraries but has no search path to change" % name)
            target = os.path.join(dest, "libnodejs.so" if name == "node" else rename[name])
            e.save(target)
            os.chmod(target, 0o755)

        shutil.copyfile(launcher, os.path.join(dest, "libnode.so"))
        os.chmod(os.path.join(dest, "libnode.so"), 0o755)

        # checks: names, search paths and 16 KB pages, as the phone will see them
        bad = False
        have = set(os.listdir(dest))
        for f in sorted(have):
            p = os.path.join(dest, f)
            e = Elf(p)
            al = aligns(p)
            needs = e.needed()
            missing = [n for n in needs if n not in SYSTEM and n not in have]
            print("   %-16s %9d bytes  pages %-8s needs %s  soname %s  runpath %s" % (
                f, os.path.getsize(p), "/".join(hex(a) for a in sorted(al)), " ".join(needs), e.soname(), e.runpath()))
            if missing:
                print("      MISSING: %s" % missing)
                bad = True
            if not al or min(al) < 0x4000:
                print("      not made for 16 KB pages")
                bad = True
            if f != "libnode.so" and e.runpath() not in (None, "$ORIGIN"):
                print("      the search path still points into Termux")
                bad = True
            if any(TERMUX_LIB in n for n in needs):
                bad = True
        if bad:
            sys.exit("the Node.js files are not right")
        print("Node.js %s for %s: %d files, %d bytes" % (node_version, abi, len(have),
                                                        sum(os.path.getsize(os.path.join(dest, f)) for f in have)))
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
