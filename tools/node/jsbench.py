#!/usr/bin/env python3
"""Smart Downloader test: times QuickJS and Node.js on the emulator with the same YouTube puzzle (made by
make_challenge.py), the way yt-dlp starts them, as the app itself (its user and its SELinux domain), and checks the
answers. It also tries Node.js on a phone that has Termux installed (Termux's folder there cannot be read by other
apps), with and without the starter (libnode.so) that gives OpenSSL an empty settings file.

The emulator is not a phone: the times are for comparing the two programs, not phone times.
Usage: jsbench.py CHALLENGE_DIR OUTDIR      (the app must be installed and opened once)
It never fails the test run: it writes what it found to OUTDIR/jsbench.txt and prints it.
"""
import json
import os
import re
import subprocess
import sys
import time

PKG = "com.blindworldhub.smartdownloader"
DIR = "/data/local/tmp/jsb"
FAKE_TERMUX = "/data/data/com.termux"
lines = []


def say(s):
    print(s)
    lines.append(s)


def adb(*a, timeout=300):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=timeout)
    return r.stdout + r.stderr


def sh(cmd, timeout=300):
    return adb("shell", cmd, timeout=timeout)


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    if not os.path.exists(os.path.join(src, "solve-first.js")):
        say("NO MEASUREMENT: there is no puzzle (YouTube did not give the player file to the cloud computer).")
        return
    expected = json.load(open(os.path.join(src, "expected.json")))
    adb("root")
    time.sleep(3)
    adb("wait-for-device")
    if "uid=0" not in sh("id"):
        say("NO MEASUREMENT: no root on this emulator.")
        return
    m = re.search(r"legacyNativeLibraryDir=(\S+)", sh("dumpsys package " + PKG))
    abi = sh("getprop ro.product.cpu.abi").strip()
    libdir = None
    if m:
        for a in (abi, "x86_64", "x86", "arm64", "arm"):
            a = {"x86_64": "x86_64", "arm64-v8a": "arm64", "armeabi-v7a": "arm", "x86": "x86"}.get(a, a)
            if "libqjs.so" in sh("ls %s/%s" % (m.group(1), a)):
                libdir = "%s/%s" % (m.group(1), a)
                break
    if not libdir:
        say("NO MEASUREMENT: the app's program folder was not found.")
        return
    uid = sh("stat -c %u /data/data/" + PKG).strip()
    ctx = ""
    ps = sh("ps -A -Z -o LABEL,NAME")
    for l in ps.splitlines():
        if l.strip().endswith(PKG):
            ctx = l.split()[0]
    say("app folder %s, user %s, SELinux domain %s" % (libdir, uid, ctx or "(the app was not running)"))
    say("Node.js in the app: %s" % ("yes" if "libnodejs.so" in sh("ls " + libdir) else "no"))
    sh("rm -rf %s; mkdir -p %s" % (DIR, DIR))
    for f in ("solve-first.js", "solve-again.js"):
        adb("push", os.path.join(src, f), DIR + "/" + f)
    sh("chmod 755 %s; chmod 644 %s/*" % (DIR, DIR))
    data = "/data/data/%s/no_backup/youtubedl-android/packages" % PKG
    env = "LD_LIBRARY_PATH=%s/python/usr/lib:%s/ffmpeg/usr/lib:%s/aria2c/usr/lib HOME=%s/python/usr" % (data, data, data, data)

    def as_app(cmd):
        """Runs a command as the app: its user, and (when it was seen) its SELinux domain."""
        script = "%s/run.sh" % DIR
        body = "cd %s\nexport %s\n%s\n" % (DIR, env, cmd)
        with open(os.path.join(out, "run.sh"), "w") as fh:
            fh.write(body)
        adb("push", os.path.join(out, "run.sh"), script)
        sh("chmod 755 " + script)
        prefix = ("su %s runcon %s sh %s" % (uid, ctx, script)) if ctx else ("su %s sh %s" % (uid, script))
        t0 = time.time()
        res = sh(prefix, timeout=600)
        return time.time() - t0, res

    if ctx:
        # entering the app's SELinux domain from the test shell may be refused; then only the app's user is used
        test = sh("su %s runcon %s sh -c 'echo inside' ; echo rc=$?" % (uid, ctx))
        if "inside" not in test:
            say("could not enter the app's SELinux domain (%s); measuring as the app's user only" % test.strip()[-200:])
            ctx = ""
    base, _ = as_app("true")
    say("starting a command costs %.2f s here; it is taken off the times below" % base)

    def trial(name, cmd, js):
        times, ok, last = [], True, ""
        for _ in range(3):
            t, res = as_app(cmd.format(js=js))
            last = res
            try:
                got, _ = json.JSONDecoder().raw_decode(res[res.index("{"):])
                answers = [x.get("data") for x in got["responses"]]
            except Exception:
                answers = None
            if answers != expected:
                ok = False
            times.append(max(0.0, t - base))
        best = min(times)
        say("%-46s %-12s %s  (%s)" % (name, js, "right answers" if ok else "WRONG OR FAILED",
                                       ", ".join("%.2f s" % t for t in times)))
        if not ok:
            say("    it said: " + last.strip()[-600:].replace("\n", " | "))
        return best if ok else None

    results = {}
    for js in ("solve-first.js", "solve-again.js"):
        results[("qjs", js)] = trial("QuickJS (as yt-dlp starts it)", "%s/libqjs.so --script {js}" % libdir, js)
    if "libnodejs.so" in sh("ls " + libdir):
        say("Node.js version: " + as_app("%s/libnode.so --version" % libdir)[1].strip())
        for js in ("solve-first.js", "solve-again.js"):
            results[("node", js)] = trial("Node.js with the starter (libnode.so)", "%s/libnode.so --permission - < {js}" % libdir, js)
            results[("nodejs", js)] = trial("Node.js without the starter (libnodejs.so)", "%s/libnodejs.so --permission - < {js}" % libdir, js)
        # a phone with Termux: its folder is there, and the app may not read it
        sh("mkdir -p %s/files/usr/etc/tls && echo '[x' > %s/files/usr/etc/tls/openssl.cnf && chmod -R 700 %s && chown -R 0:0 %s"
           % (FAKE_TERMUX, FAKE_TERMUX, FAKE_TERMUX, FAKE_TERMUX))
        say("-- as on a phone with Termux (its settings folder cannot be read by the app):")
        results[("node-termux", "solve-first.js")] = trial("Node.js with the starter", "%s/libnode.so --permission - < {js}" % libdir, "solve-first.js")
        results[("nodejs-termux", "solve-first.js")] = trial("Node.js without the starter", "%s/libnodejs.so --permission - < {js}" % libdir, "solve-first.js")
        sh("rm -rf " + FAKE_TERMUX)
        for js in ("solve-first.js", "solve-again.js"):
            q, n = results.get(("qjs", js)), results.get(("node", js))
            if q and n:
                say("%s: Node.js %.2f s, QuickJS %.2f s: Node.js is %.1f times %s" % (
                    js, n, q, (q / n) if n < q else (n / q), "faster" if n < q else "SLOWER"))
    sh("rm -rf " + DIR)


try:
    main()
except Exception as e:
    say("the measurement stopped: %r" % e)
finally:
    os.makedirs(sys.argv[2], exist_ok=True)
    with open(os.path.join(sys.argv[2], "jsbench.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
sys.exit(0)
