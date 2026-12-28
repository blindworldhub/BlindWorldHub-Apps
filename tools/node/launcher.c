/* Smart Downloader: the starter of Node.js (nativeLibraryDir/libnode.so). yt-dlp runs it as "node"; it starts the real
 * Node.js (libnodejs.so, in the same folder) with the same arguments, after two settings. OPENSSL_CONF=/dev/null: an
 * empty OpenSSL settings file. Without it, Termux's OpenSSL looks for its settings inside Termux's own folder, which
 * another app cannot read on a phone that has Termux; and the inherited library path is left out (see below). */
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int main(int argc, char **argv) {
    char self[PATH_MAX], real[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", self, sizeof self - 1);
    if (n <= 0) { fprintf(stderr, "node starter: cannot find its folder: %s\n", strerror(errno)); return 127; }
    self[n] = 0;
    char *slash = strrchr(self, '/');
    if (!slash) { fprintf(stderr, "node starter: bad path %s\n", self); return 127; }
    *slash = 0;
    if (snprintf(real, sizeof real, "%s/libnodejs.so", self) >= (int) sizeof real) {
        fprintf(stderr, "node starter: the path is too long\n"); return 127;
    }
    setenv("OPENSSL_CONF", "/dev/null", 1);
    /* Node finds its own libraries next to it ($ORIGIN); the library path yt-dlp passes on (other folders of the
     * app) is not needed and is searched first, so it is left out */
    unsetenv("LD_LIBRARY_PATH");
    (void) argc;
    argv[0] = real;
    execv(real, argv);
    fprintf(stderr, "node starter: cannot start %s: %s\n", real, strerror(errno));
    return 127;
}
