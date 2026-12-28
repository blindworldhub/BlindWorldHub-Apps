#!/usr/bin/env bash
# Smart Downloader, second engine (TikTok and Instagram): makes its files for one phone kind (ABI) into OUT/ABI/.
#   libpy314.so        the starter program (starter.c), made with the Android NDK, 16 KB pages
#   libpython3.14.so, libssl_python.so, libcrypto_python.so, libsqlite3_python.so   python.org's Python for Android
#   libc++_shared.so   the NDK's C++ library (curl_cffi needs it)
#   libpy314.zip.so    Python's library (without tests and tools), curl_cffi, cffi, certifi, mutagen and yt-dlp
# The versions are fixed here (yt-dlp's own "pin" list where it has one); every download must have the SHA-256 kept in
# SHA256SUMS (next to this file), yt-dlp also the one in its release's own list, and every program and library is
# checked for 16 KB pages. Any difference stops the build.
# Usage: build.sh arm64-v8a|x86_64 OUT     (needs the Android NDK, curl, pip, zip, readelf and python3.14)
set -euo pipefail
ABI=$1; OUT=$2
PYV=3.14.11
YTDLP=2026.12.12
case "$ABI" in
  arm64-v8a) TRIPLE=aarch64-linux-android; PLAT=android_24_arm64_v8a ;;
  x86_64)    TRIPLE=x86_64-linux-android;  PLAT=android_24_x86_64 ;;
  *) echo "unknown ABI $ABI"; exit 1 ;;
esac
NDK=${ANDROID_NDK_LATEST_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/$ABI"
OUT=$(cd "$OUT" && pwd)
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
echo "NDK: $NDK"
# the SHA-256 of a download must be the one kept for its name
pinned() {
  local want got; want=$(awk -v n="$2" '$2==n{print $1}' "$HERE/SHA256SUMS"); got=$(sha256sum "$1" | cut -d' ' -f1)
  [ -n "$want" ] || { echo "no SHA-256 kept for $2"; exit 1; }
  [ "$want" = "$got" ] || { echo "$2: SHA-256 $got is not the kept $want"; exit 1; }
  echo "   $2: SHA-256 as kept"
}

echo "== Python $PYV for $TRIPLE (python.org)"
curl -sfL "https://www.python.org/ftp/python/$PYV/python-$PYV-$TRIPLE.tar.gz" -o "$W/py.tgz"
pinned "$W/py.tgz" "python-$PYV-$TRIPLE.tar.gz"
mkdir -p "$W/x" && tar -xzf "$W/py.tgz" -C "$W/x"
P="$W/x/prefix"; L="$P/lib/python3.14"; SP="$L/site-packages"
[ -f "$P/lib/libpython3.14.so" ] && [ -f "$P/include/python3.14/Python.h" ] || { echo "the Python package is not as expected"; exit 1; }

echo "== the starter program"
"$TC/bin/${TRIPLE}24-clang" -O2 -s -fPIE -pie -I"$P/include/python3.14" "$HERE/starter.c" -L"$P/lib" -lpython3.14 \
  -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$OUT/$ABI/libpy314.so"

echo "== the libraries go next to the starter (the native library folder)"
for so in libpython3.14.so libssl_python.so libcrypto_python.so libsqlite3_python.so; do cp -L "$P/lib/$so" "$OUT/$ABI/"; done
cp -L "$TC/sysroot/usr/lib/$TRIPLE/libc++_shared.so" "$OUT/$ABI/"
"$TC/bin/llvm-strip" --strip-unneeded "$OUT/$ABI/libc++_shared.so"      # the NDK's copy carries debug notes

echo "== the packages (Android wheels from Flet's index; plain Python ones from PyPI)"
pip download -q --no-deps --only-binary=:all: --platform "$PLAT" --python-version 3.14 --implementation cp \
  --index-url https://pypi.flet.dev -d "$W/wheels" curl_cffi==0.16.3 cffi==2.1.1
pip download -q --no-deps --only-binary=:all: --platform "$PLAT" --python-version 3.14 --implementation cp \
  --index-url https://pypi.flet.dev -d "$W/wheels" brotli==1.2.1 pycryptodomex==3.24.2
pip download -q --no-deps --only-binary=:all: -d "$W/wheels" certifi==2026.11.20 mutagen==1.48.1
[ "$(ls "$W"/wheels/*.whl | wc -l)" = 6 ] || { echo "not the 6 wheels: $(ls "$W"/wheels)"; exit 1; }
for w in "$W"/wheels/*.whl; do pinned "$w" "$(basename "$w")"; done
for w in "$W"/wheels/*.whl; do python3 -m zipfile -e "$w" "$SP"; done
rm -f "$SP"/*.dist-info/RECORD

echo "== yt-dlp $YTDLP (the one-file build from yt-dlp's GitHub page; yt-dlp-ejs is inside)"
curl -sfL "https://github.com/yt-dlp/yt-dlp/releases/download/$YTDLP/yt-dlp" -o "$P/yt-dlp"
pinned "$P/yt-dlp" "yt-dlp-$YTDLP"
curl -sfL "https://github.com/yt-dlp/yt-dlp/releases/download/$YTDLP/SHA2-256SUMS" -o "$W/ytsums"
[ "$(awk '$2=="yt-dlp"{print $1}' "$W/ytsums")" = "$(sha256sum "$P/yt-dlp" | cut -d' ' -f1)" ] \
  || { echo "yt-dlp is not the file in its release's SHA2-256SUMS"; exit 1; }
echo "   yt-dlp: also as in its release's SHA2-256SUMS"
[ "$(stat -c%s "$P/yt-dlp")" -gt 1000000 ] || { echo "yt-dlp is too small"; exit 1; }

echo "== smaller: no tests, no tools, no desktop parts, no C headers"
rm -rf "$L"/{test,idlelib,tkinter,turtledemo,ensurepip,__phello__,pydoc_data,venv} "$L"/config-3.14-* "$P/include" "$P/lib/pkgconfig" "$P/share"
rm -f "$L/turtle.py"
find "$P/lib" -maxdepth 1 \( -name '*.so' -o -name '*.so.*' \) -delete
rm -rf "$P/lib/engines-3" "$P/lib/ossl-modules"
find "$SP" -type d \( -name tests -o -name test \) -prune -exec rm -rf {} +
find "$L" -name '__pycache__' -prune -exec rm -rf {} +

echo "== made into bytecode ahead (unchecked-hash: Python does not need to check the times)"
python3.14 -m compileall -q -j0 -b --invalidation-mode unchecked-hash "$L" > "$W/compile.log" 2>&1 || true
echo "   lines from compileall: $(grep -c . "$W/compile.log" || true)"; head -5 "$W/compile.log"
# a source goes only when its bytecode is there (a file that could not be compiled stays as it is)
find "$L" -name '*.py' | while read -r f; do [ -f "${f}c" ] && rm -f "$f"; done
find "$L" -name '__pycache__' -prune -exec rm -rf {} +

echo "== one package"
(cd "$P" && zip -qr -X -9 "$OUT/$ABI/libpy314.zip.so" lib yt-dlp)

echo "== checks: every program and library must have 16 KB pages"
bad=0
check() {
  local a; a=$(readelf -lW "$1" 2>/dev/null | awk '$1=="LOAD"{print $NF}' | sort -u | tr '\n' ' ')
  case " $a" in *" 0x1000 "*|*" 0x2000 "*) echo "   4 KB pages: $2 $a"; bad=1 ;; esac
}
for f in "$OUT/$ABI"/*.so; do readelf -h "$f" > /dev/null 2>&1 && check "$f" "$(basename "$f")"; done
mkdir -p "$W/chk" && (cd "$W/chk" && unzip -q "$OUT/$ABI/libpy314.zip.so")
n=0
while read -r f; do n=$((n+1)); check "$f" "${f#$W/chk/}"; done < <(find "$W/chk" -name '*.so')
echo "   $n libraries inside the package looked at"
[ "$bad" = 0 ] || { echo "some parts have 4 KB pages"; exit 1; }
readelf -dW "$OUT/$ABI/libpy314.so" | grep -E "NEEDED|RUNPATH" || true
ls -la "$OUT/$ABI"
