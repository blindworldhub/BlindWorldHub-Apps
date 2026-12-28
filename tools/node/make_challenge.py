"""Smart Downloader test: makes the exact JavaScript that yt-dlp gives a JavaScript program for one YouTube puzzle, so
QuickJS and Node.js can be timed on the emulator with the same work (tools/node/jsbench.py).

It uses yt-dlp's own code (the same yt-dlp and yt-dlp-ejs versions as the app) and a YouTube player that yt-dlp's
own tests use, with the answers those tests expect, so a wrong answer is caught too. Two scripts are made:
  solve-first.js   the first time a player is seen (the player is read and prepared: the slow case)
  solve-again.js   the same player again (yt-dlp keeps the prepared player in its store, now turned on)
If YouTube does not give the player file to this cloud computer, it says so and makes nothing.
Usage: python3 make_challenge.py OUTDIR      (needs: pip install yt-dlp==VERSION yt-dlp-ejs==VERSION; node for the check)
"""
import json
import os
import subprocess
import sys
import types
import urllib.request

from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
from yt_dlp.extractor.youtube.jsc.provider import (
    JsChallengeRequest, JsChallengeType, NChallengeInput, SigChallengeInput)
import yt_dlp_ejs.yt.solver as solver

# from yt-dlp's test/test_jsc/test_ejs_integration.py (player 3661b2b3, the TV player, which yt-dlp uses by default)
PLAYER_URL = "https://www.youtube.com/s/player/3661b2b3/tv-player-ias.vflset/tv-player-ias.js"
N = {"rYKKd90cGmViBQaX": "tgcTVQWa8TJ"}
SIG_HEX = {
    "000102030405060708090A0B0C0D0E0F101112131415161718191A1B1C1D1E1F202122232425262728292A2B2C2D2E2F303132333435363738393A3B3C3D3E3F404142434445464748494A4B4C4D4E4F505152535455565758595A5B5C5D5E5F606162636465666768696A":
        "696867666564636261605F5E5D5C5B5A595857565554535251504F4E4D4C4B4A494847464544434241403F3E3D023B3A393837363534333231302F2E2D2C2B2A292827262524232221201F1E1D1C1B1A191817161514131211100F0E0D0C0B0A0908070605",
}
SIG = {bytes.fromhex(k).decode(): bytes.fromhex(v).decode() for k, v in SIG_HEX.items()}


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    try:
        req = urllib.request.Request(PLAYER_URL, headers={
            "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"})
        player = urllib.request.urlopen(req, timeout=60).read().decode("utf-8")
    except Exception as e:
        print("NO MEASUREMENT: YouTube did not give its player file to this cloud computer (%s)" % e)
        return 0
    print("player: %d characters" % len(player))
    me = types.SimpleNamespace(_lib_script=types.SimpleNamespace(code=solver.lib()),
                               _core_script=types.SimpleNamespace(code=solver.core()))
    reqs = [JsChallengeRequest(JsChallengeType.N, NChallengeInput(PLAYER_URL, list(N))),
            JsChallengeRequest(JsChallengeType.SIG, SigChallengeInput(PLAYER_URL, list(SIG)))]
    first = EJSBaseJCP._construct_stdin(me, player, False, reqs)
    with open(os.path.join(out, "solve-first.js"), "w", encoding="utf-8") as f:
        f.write(first)
    # the cloud computer's own Node.js: the script must give the right answers, and gives the prepared player
    r = subprocess.run(["node", "--permission", "-"], input=first, capture_output=True, text=True, timeout=300)
    if r.returncode:
        sys.exit("node on the cloud computer could not run the script: " + r.stderr[-2000:])
    res = json.loads(r.stdout)
    answers = [x.get("data") for x in res["responses"]]
    if answers != [N, SIG]:
        sys.exit("wrong answers from the script: %s" % answers)
    again = EJSBaseJCP._construct_stdin(me, res["preprocessed_player"], True, reqs)
    with open(os.path.join(out, "solve-again.js"), "w", encoding="utf-8") as f:
        f.write(again)
    with open(os.path.join(out, "expected.json"), "w") as f:
        json.dump([N, SIG], f)
    print("made solve-first.js (%d) and solve-again.js (%d); answers checked with node %s" % (
        len(first), len(again), subprocess.run(["node", "--version"], capture_output=True, text=True).stdout.strip()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
