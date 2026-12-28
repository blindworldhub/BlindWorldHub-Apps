#!/usr/bin/env python3
"""Uses Smart Downloader on an Android emulator like a person would: waits until the engine is ready, shares a
video link to the app, downloads it as video (MP4) and as MP3 audio, and checks the files in Download/Smart
Downloader; then every other file type (M4A, AAC, OPUS, OGG, WAV, FLAC, MKV, MOV, AVI, 3GP). The sound of the MP3s is
measured on the cloud computer (ffprobe): 192 kbps exactly, and the "70 kbps on average" one near 70 kbps. Every control
on the screens must have a name a screen reader can say. On the 64-bit test phones, a TikTok and an Instagram link
go to the second engine (the app's log must say so; the sites themselves may refuse cloud computers, which is only
reported). Then tries a YouTube link (only reported: YouTube often blocks cloud computers).

Usage: sdsmoke.py APK OUTDIR API [TARGET]"""
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APK, OUT, API = sys.argv[1], sys.argv[2], int(float(sys.argv[3]))      # "37.0" for Android 17
TIKTOK = "https://www.tiktok.com/@patroxofficial/video/6742501081818877190"
INSTAGRAM = "https://www.instagram.com/reel/Chunk8-jurw/"
FOLDER = "/sdcard/Download/Smart Downloader/"
PKG = "com.blindworldhub.smartdownloader"
CLIP = "http://10.0.2.2:8000/clip.mp4"
os.makedirs(OUT, exist_ok=True)
fails = []
step_no = [0]


def adb(*a, check=False, timeout=120):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError("adb %s: %s" % (" ".join(a), r.stderr))
    return r.stdout


def shot(name):
    step_no[0] += 1
    p = os.path.join(OUT, "%02d-%s.png" % (step_no[0], name))
    with open(p, "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)


def dump():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=60)
        x = adb("shell", "cat", "/sdcard/ui.xml")
        if "<hierarchy" in x:
            try:
                return ET.fromstring(x[x.index("<?xml") if "<?xml" in x else x.index("<hierarchy"):])
            except ET.ParseError:
                pass
        time.sleep(1)
    return ET.fromstring("<hierarchy/>")


def texts(root):
    return [n.get("text", "") for n in root.iter("node")] + [n.get("content-desc", "") for n in root.iter("node")]


def node(root, pred):
    for n in root.iter("node"):
        if pred(n):
            return n
    return None


def center(n):
    b = re.findall(r"\d+", n.get("bounds"))
    x1, y1, x2, y2 = map(int, b)
    return (x1 + x2) // 2, (y1 + y2) // 2


def screen():
    m = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size"))
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 1920)


def swipe(up=True):
    w, h = screen()
    if up:
        adb("shell", "input", "swipe", str(w // 2), str(h * 3 // 4), str(w // 2), str(h // 4), "300")
    else:
        adb("shell", "input", "swipe", str(w // 2), str(h // 4), str(w // 2), str(h * 3 // 4), "300")
    time.sleep(0.8)


def tap(pred, what, tries=10):
    for i in range(tries):
        r = dump()
        n = node(r, pred)
        if n is not None:
            x, y = center(n)
            adb("shell", "input", "tap", str(x), str(y))
            time.sleep(1)
            return True
        swipe(up=(i < tries // 2))
    fails.append("could not find " + what)
    print("FAIL: could not find", what)
    return False


def wait_text(pred, what, seconds, scroll=False):
    """Waits for a text on the screen; with scroll, also looks further down (the Downloads list)."""
    end = time.time() + seconds
    last = []
    while time.time() < end:
        r = dump()
        last = [t for t in texts(r) if t]
        for t in last:
            if pred(t):
                return t
        if scroll:
            swipe(up=True)
            swipe(up=True)
            r = dump()
            last = [t for t in texts(r) if t]
            for t in last:
                if pred(t):
                    return t
            for _ in range(4):
                swipe(up=False)
        time.sleep(3)
    print("TIMEOUT waiting for %s; screen had: %s" % (what, last[:40]))
    return None


def files():
    return adb("shell", "ls -l '/sdcard/Download/Smart Downloader/'")


def names():
    return set(n.strip() for n in adb("shell", "ls -1 '/sdcard/Download/Smart Downloader/'").split("\n") if n.strip())


def probe(name):
    """ffprobe on the cloud computer: the file's kind, bit rate and codecs."""
    local = os.path.join(OUT, "file-" + re.sub(r"[^A-Za-z0-9.]", "_", name))
    subprocess.run(["adb", "pull", FOLDER + name, local], capture_output=True, timeout=120)
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=format_name,bit_rate:format_tags=major_brand:stream=codec_type,codec_name,bit_rate",
                        "-of", "json", local], capture_output=True, text=True, timeout=60)
    try:
        return json.loads(r.stdout)
    except ValueError:
        return {"error": r.stderr}


def bitrate(info):
    """The sound's bit rate as the MP3 itself says it (its header), else the whole file's."""
    for st in info.get("streams", []):
        if st.get("codec_type") == "audio" and st.get("bit_rate"):
            return int(st["bit_rate"])
    return int(info.get("format", {}).get("bit_rate", 0) or 0)


def unlabeled(where):
    """Controls a screen reader could not name: clickable or checkable, with no text, no description, and no
    named child. They are failures."""
    bad = []
    for n in dump().iter("node"):
        if n.get("package") != PKG or n.get("enabled") != "true":
            continue
        if n.get("clickable") != "true" and n.get("checkable") != "true" and n.get("long-clickable") != "true":
            continue
        named = n.get("text", "").strip() or n.get("content-desc", "").strip() or n.get("hint", "").strip() or any(
            (c.get("text", "").strip() or c.get("content-desc", "").strip()) for c in n.iter("node"))
        if not named and n.get("class", "").endswith("EditText"):
            # an empty text box is named by its hint, which older test tools do not show: only reported
            print("labels on %s: a text box shows no hint to the test tool (%s); check by hand" % (where, n.get("bounds")))
            continue
        if not named:
            bad.append("%s %s %s" % (n.get("class"), n.get("resource-id"), n.get("bounds")))
    print("labels on %s: %s" % (where, "every control has a name" if not bad else "NO NAME: %s" % bad))
    if bad:
        fails.append("controls without a spoken name on %s: %s" % (where, bad))


def new_file(before, exts, seconds):
    end = time.time() + seconds
    while time.time() < end:
        for n in names() - before:
            if any(n.lower().endswith("." + e) for e in exts):
                return n
        time.sleep(4)
    return None


def app_log():
    return adb("shell", "cat", "/data/data/%s/files/log.txt" % PKG)


def share(url):
    adb("shell", "am", "start", "-a", "android.intent.action.SEND", "-t", "text/plain",
        "--es", "android.intent.extra.TEXT", "'Watch this " + url + "'", "-n", PKG + "/.MainActivity")


def become_root():
    """Root on the test phone, to read the app's own log (the app itself is not changed). Restarting adb takes a
    while on some emulators: it waits until adb answers as root and the phone says it has started."""
    adb("root")
    for _ in range(60):
        time.sleep(2)
        try:
            if "uid=0" in adb("shell", "id", timeout=20) and adb("shell", "getprop", "sys.boot_completed", timeout=20).strip() == "1":
                return True
        except subprocess.TimeoutExpired:
            pass
    print("adb did not come back as root; the app's log may be missing")
    return False


def open_app():
    """Starts the app and waits until it is on the screen (tries again if the phone was not ready)."""
    for i in range(6):
        adb("shell", "am", "start", "-n", PKG + "/.MainActivity")
        for _ in range(5):
            time.sleep(2)
            if any(n.get("package") == PKG for n in dump().iter("node")):
                return True
        print("the app is not on the screen yet (try %d)" % (i + 1))
    return False


def crash_report():
    """What Android said about the app: crashes, refused libraries, the end of the app's log."""
    lc = adb("logcat", "-d", "-t", "6000", timeout=60)
    keep = [l for l in lc.splitlines() if PKG in l or "FATAL" in l or "AndroidRuntime" in l or "linker" in l.lower()]
    print("---- logcat (the app, crashes, the linker): last %d lines" % min(80, len(keep)))
    print("\n".join(keep[-80:]))
    print("---- the app's log, last lines")
    print("\n".join(app_log().splitlines()[-60:]))


def main():
    become_root()
    print("this phone's page size: %s bytes" % adb("shell", "getconf", "PAGE_SIZE").strip())
    adb("install", "-r", "-g", APK, check=True, timeout=300)
    if API >= 33:
        adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
    if API < 29:
        adb("shell", "pm", "grant", PKG, "android.permission.WRITE_EXTERNAL_STORAGE")
    adb("logcat", "-c")
    if not open_app():
        fails.append("the app did not come on the screen")
    shot("opened")
    t = wait_text(lambda s: s.startswith("Ready. Paste a link"), "the engine to be ready", 420)
    shot("ready")
    if not t:
        fails.append("the engine did not get ready")
        return
    unlabeled("the main screen")

    # 1. video
    share(CLIP)
    t = wait_text(lambda s: s.startswith("Found.") or s == "Video file type" or s == "Audio file type" or "did not work" in s
                  or "not supported" in s, "the clip to be found", 180)
    shot("found")
    if not t or not (t.startswith("Found.") or t.endswith("file type")):
        fails.append("the clip was not found: %s" % t)
        return
    unlabeled("the choices after Find")
    tap(lambda n: n.get("text") == "Video" and n.get("class", "").endswith("RadioButton"), "the Video choice")
    tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button")
    # the first download asks once to keep downloads going when the screen is off (a standard dialog)
    t = wait_text(lambda s: s == "Keep downloads going", "the battery question", 20)
    if t:
        shot("battery-question")
        r = dump()
        have = [n.get("text", "").lower() for n in r.iter("node") if n.get("class", "").endswith("Button")]
        print("battery question buttons: %s" % have)      # older Android shows button words in capitals
        if "allow" not in have or "no" not in have:
            fails.append("the battery question does not have Allow and No: %s" % have)
        unlabeled("the battery question")
        tap(lambda n: n.get("text", "").lower() == "no" and n.get("class", "").endswith("Button"), "No (battery question)")
    elif API >= 23:
        print("the battery question did not come (the emulator may already let the app run in the background)")
    t = wait_text(lambda s: s.startswith("Saved: clip") or s.startswith("Failed."), "the video to be saved", 300, scroll=True)
    shot("video-saved")
    ls = files()
    print("Download/Smart Downloader:\n" + ls)
    if "clip.mp4" not in ls:
        fails.append("the video was not saved: %s" % t)
    elif not t or not t.startswith("Saved:"):
        print("the 'Saved' sentence was not seen on the screen (%s); the file is in the folder" % t)

    # 2. MP3
    for _ in range(4):
        swipe(up=False)
    tap(lambda n: n.get("text") == "Audio" and n.get("class", "").endswith("RadioButton"), "the Audio choice")
    tap(lambda n: n.get("text", "").startswith("MP3") and n.get("class", "").endswith("RadioButton"), "the MP3 file type")
    tap(lambda n: n.get("text", "").startswith("192 kbps"), "MP3 192 kbps")
    tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (audio)")
    t = wait_text(lambda s: s.startswith("Saved: clip.mp3") or (s.startswith("Failed.")), "the MP3 to be saved", 300, scroll=True)
    shot("mp3-saved")
    ls = files()
    print("Download/Smart Downloader:\n" + ls)
    if not t:
        # the sentence may be out of sight on the small screen; the file itself is what counts
        print("the 'Saved' sentence was not seen on the screen; the folder is checked instead")
    if "clip.mp3" not in ls:
        fails.append("the MP3 was not saved: %s" % t)
    else:
        info = probe("clip.mp3")
        br = bitrate(info)
        print("MP3 192 kbps: measured %d bit/s, %s" % (br, info.get("streams")))
        if not 189000 <= br <= 195000:
            fails.append("the 192 kbps MP3 measured %d bit/s" % br)

    # 2b. MP3 70 kbps on average: LAME's average bit rate, since 70 is not one of MP3's fixed rates
    before = names()
    for _ in range(4):
        swipe(up=False)
    tap(lambda n: n.get("text") == "Audio" and n.get("class", "").endswith("RadioButton"), "the Audio choice")
    tap(lambda n: n.get("text", "").startswith("MP3") and n.get("class", "").endswith("RadioButton"), "the MP3 file type")
    tap(lambda n: n.get("text", "").startswith("70 kbps on average"), "MP3 70 kbps on average")
    tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (MP3 70)")
    got = new_file(before, ["mp3"], 240)
    shot("mp3-70")
    if not got:
        fails.append("the 70 kbps MP3 was not saved")
    else:
        info = probe(got)
        br = bitrate(info)
        print("MP3 70 kbps on average: %s measured %d bit/s" % (got, br))
        if not 55000 <= br <= 90000:
            fails.append("the 70 kbps MP3 measured %d bit/s" % br)

    # 3. every other file type, one after the other: each must give its file
    for kind, typ, exts in [("Audio", "M4A", ["m4a"]), ("Audio", "AAC", ["aac", "m4a"]), ("Audio", "OPUS", ["opus"]),
                            ("Audio", "OGG", ["ogg"]), ("Audio", "WAV", ["wav"]), ("Audio", "FLAC", ["flac"]),
                            ("Video", "MKV", ["mkv"]), ("Video", "MOV", ["mov"]), ("Video", "AVI", ["avi"]),
                            ("Video", "3GP", ["3gp"])]:
        before = set(files().split("\n"))
        for _ in range(4):
            swipe(up=False)
        tap(lambda n: n.get("text") == kind and n.get("class", "").endswith("RadioButton"), "the %s choice" % kind)
        tap(lambda n: (n.get("text", "") == typ or n.get("text", "").startswith(typ + " ")) and n.get("class", "").endswith("RadioButton"),
            "the %s file type" % typ)
        tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (%s)" % typ)
        got = None
        end = time.time() + 240
        while time.time() < end and not got:
            for line in files().split("\n"):
                if line not in before and any(line.strip().endswith("." + e) for e in exts):
                    got = line.strip()
            time.sleep(4)
        shot("type-" + typ.lower())
        print("%s %s: %s" % (kind, typ, got or "NOT SAVED"))
        if not got:
            fails.append("%s %s was not saved" % (kind, typ))
        elif typ in ("MOV", "AVI"):
            name = got.split(None, 7)[-1] if got.count(" ") >= 7 else got
            name = next((n for n in names() if got.endswith(n)), name)
            info = probe(name)
            codecs = sorted(st.get("codec_name", "") for st in info.get("streams", []))
            fmt = info.get("format", {}).get("format_name", "")
            print("   %s: %s %s" % (typ, fmt, codecs))
            brand = info.get("format", {}).get("tags", {}).get("major_brand", "")
            print("   %s brand: %r" % (typ, brand))
            want = {"MOV": ("mov", {"h264", "aac"}), "AVI": ("avi", {"mpeg4", "mp3"})}[typ]
            if want[0] not in fmt or not want[1] <= set(codecs) or (typ == "MOV" and brand.strip() != "qt"):
                fails.append("%s is not right: %s %s brand %r" % (typ, fmt, codecs, brand))

    # 3a. a playlist: a podcast-style feed of three (two clips and one missing file). It must go on after the missing
    #     one and keep the two; after the list is cleared, the same choice again skips the two downloaded before.
    feed = "http://10.0.2.2:8000/feed.xml?list=test"
    for rnd in (1, 2):
        for _ in range(4):
            swipe(up=False)
        share(feed)
        t = wait_text(lambda s: s.startswith("Playlist with") or "did not work" in s or "not supported" in s,
                      "the playlist to be found (%d)" % rnd, 180)
        shot("playlist-found-%d" % rnd)
        if not t or not t.startswith("Playlist with 3"):
            fails.append("the playlist was not found (round %d): %s" % (rnd, t))
            break
        tap(lambda n: n.get("text") == "Video" and n.get("class", "").endswith("RadioButton"), "the Video choice (playlist)")
        tap(lambda n: n.get("text") == "Download the playlist" and n.get("class", "").endswith("Button"), "Download the playlist")
        if rnd == 1:
            t = wait_text(lambda s: "files saved" in s or s.startswith("Failed."), "the playlist to be saved", 300, scroll=True)
            shot("playlist-saved")
            inside = adb("shell", "ls -1 '%sTest list/'" % FOLDER)
            print("playlist, first time: %s | folder: %s" % (t, inside.split()))
            if not t or not t.startswith("2 files saved") or "could not be downloaded" not in t:
                fails.append("the playlist did not keep the two and go on after the missing one: %s" % t)
            tap(lambda n: n.get("content-desc", "").startswith("Remove the finished downloads"), "Remove finished")
        else:
            r = dump()
            if node(r, lambda n: n.get("text") == "Download again") is not None:
                fails.append("the cleared list still knew the playlist")
                tap(lambda n: n.get("text") == "Cancel", "Cancel")
                break
            t = wait_text(lambda s: s.startswith("Finished.") or "files saved" in s or s.startswith("Failed."),
                          "the playlist the second time", 300, scroll=True)
            shot("playlist-again")
            print("playlist, second time: %s" % t)
            if not t or "2 videos were already downloaded before" not in t:
                fails.append("the second time, the two downloaded before were not skipped: %s" % t)

    # 3b. TikTok and Instagram: the second engine (only in the 64-bit test phones)
    if "x86_64" in adb("shell", "getprop", "ro.product.cpu.abi"):
        for site, link in (("TikTok", TIKTOK), ("Instagram", INSTAGRAM)):
            for _ in range(4):
                swipe(up=False)
            seen_before = app_log().count("found with the second engine")
            share(link)
            t = wait_text(lambda s: s.startswith("Found.") or s.endswith("file type") or "did not work" in s or "not available" in s
                          or "sign in" in s or "not supported" in s or "No internet" in s, site, 240)
            shot(site.lower())
            log = app_log()
            ready = re.findall(r"Engine2.*(ready[^\n]*|could not get ready[^\n]*)", log)
            used = log.count("found with the second engine") > seen_before
            print("%s: %s | second engine: %s | used: %s" % (site, t, ready[-1] if ready else "no word in the log", used))
            if not ready or "could not get ready" in (ready[-1] if ready else ""):
                fails.append("the second engine did not get ready: %s" % (ready[-1] if ready else "no word in the log"))
                break
            if t and (t.startswith("Found.") or t.endswith("file type")):
                if not used:
                    fails.append("%s was found, but not with the second engine" % site)
                before = names()
                tap(lambda n: n.get("text") == "Video" and n.get("class", "").endswith("RadioButton"), "the Video choice (%s)" % site)
                tap(lambda n: n.get("text", "").startswith("MP4") and n.get("class", "").endswith("RadioButton"), "the MP4 file type (%s)" % site)
                tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (%s)" % site)
                got = new_file(before, ["mp4"], 300)
                shot(site.lower() + "-saved")
                print("%s download: %s" % (site, got or "NOT SAVED"))
                if not got:
                    said = wait_text(lambda s: s.startswith("Failed.") or s.startswith("Saved:") or "percent" in s or s.startswith("Paused"),
                                     "what the download list says (%s)" % site, 30, scroll=True)
                    print("%s: the download list says: %s" % (site, said))
                    log = app_log().splitlines()
                    print("%s: the app's log, last lines:\n    %s" % (site, "\n    ".join(log[-25:])))
                    fails.append("%s was found but not saved: %s" % (site, said))
                # MP3 needs FFmpeg (the first engine's) started by the second engine's yt-dlp: its libraries must load
                before = names()
                for _ in range(4):
                    swipe(up=False)
                tap(lambda n: n.get("text") == "Audio" and n.get("class", "").endswith("RadioButton"), "the Audio choice (%s)" % site)
                tap(lambda n: n.get("text", "").startswith("MP3") and n.get("class", "").endswith("RadioButton"), "the MP3 file type (%s)" % site)
                tap(lambda n: n.get("text", "").startswith("192 kbps"), "MP3 192 kbps (%s)" % site)
                tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (%s MP3)" % site)
                got = new_file(before, ["mp3"], 300)
                shot(site.lower() + "-mp3")
                print("%s MP3 (FFmpeg through the second engine): %s" % (site, got or "NOT SAVED"))
                if not got:
                    # the Instagram reel of the test has no sound at all (yt-dlp itself lists only pictures for it):
                    # then the app must say so, in plain words
                    nosound = wait_text(lambda s: "No sound was found in this video" in s, "the no-sound message (%s)" % site, 45, scroll=True)
                    if not nosound:
                        # the list may be long on a small screen: the app's notification says the same
                        note = adb("shell", "dumpsys", "notification", "--noredact")
                        m = re.search(r"No sound was found in this video[^\n]*", note)
                        nosound = ("(notification) " + m.group(0)) if m else None
                    print("%s: %s" % (site, nosound or "no message about the sound"))
                    if not nosound:
                        fails.append("%s MP3 was not made, and the app did not say it has no sound" % site)
            else:
                print("SITE RESULT (not a failure: sites may refuse cloud computers): %s %s" % (site, t))
    else:
        for _ in range(4):
            swipe(up=False)
        share(TIKTOK)
        t = wait_text(lambda s: s.startswith("Found.") or s.endswith("file type") or "64-bit" in s or "did not work" in s,
                      "TikTok on a 32-bit phone", 240)
        shot("tiktok-32bit")
        print("TikTok on a 32-bit phone (first engine only): %s" % t)
        if t and not (t.startswith("Found.") or t.endswith("file type")) and "64-bit" not in t:
            fails.append("TikTok failed on a 32-bit phone without the 64-bit sentence: %s" % t)

    # 4. YouTube (reported only)
    for _ in range(4):
        swipe(up=False)
    share("https://www.youtube.com/watch?v=jNQXAC9IVRw")
    t = wait_text(lambda s: s.startswith("Found.") or s.endswith("file type") or "robot" in s or "did not work" in s or "refused" in s or "not available" in s,
                  "YouTube", 180)
    shot("youtube")
    print("YOUTUBE RESULT (not a failure if blocked):", t)
    log = app_log()
    for l in log.splitlines():
        if "NewPipe" in l or "quick way" in l:
            print("   YouTube in the app's log: " + l.strip()[:300])
    if t and (t.startswith("Found.") or t.endswith("file type")):
        # found (by yt-dlp or by the NewPipe backup): try the download too, only reported
        before = names()
        tap(lambda n: n.get("text") == "Video" and n.get("class", "").endswith("RadioButton"), "the Video choice (YouTube)")
        tap(lambda n: n.get("text", "").startswith("MP4") and n.get("class", "").endswith("RadioButton"), "the MP4 file type (YouTube)")
        tap(lambda n: n.get("text") == "Download" and n.get("class", "").endswith("Button"), "the Download button (YouTube)")
        got = new_file(before, ["mp4"], 300)
        print("YOUTUBE DOWNLOAD (only reported): %s" % (got or "not saved"))


try:
    main()
finally:
    try:
        crashes = adb("logcat", "-d", "-b", "crash", timeout=60)
        mine = [l for l in crashes.splitlines() if PKG in l or "FATAL EXCEPTION" in l]
        if any(PKG in l for l in mine):
            fails.append("the app crashed: %s" % " | ".join(mine[:6]))
        print("crashes of the app in Android's crash log: %s" % ("none" if not any(PKG in l for l in mine) else len(mine)))
        print("---- the app's log at the end (last 40 lines)")
        print("\n".join(app_log().splitlines()[-40:]))
    except Exception as e:
        print("could not read the crash log: %r" % e)
    if fails:
        try:
            crash_report()
        except Exception as e:
            print("could not read the logs: %r" % e)
    with open(os.path.join(OUT, "logcat.txt"), "w") as f:
        f.write(adb("logcat", "-d", "-t", "4000", timeout=60))
    with open(os.path.join(OUT, "app-log.txt"), "w") as f:
        f.write(app_log())
    shot("end")
print("FAILURES:", fails if fails else "none")
sys.exit(1 if fails else 0)
