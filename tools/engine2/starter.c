/* Smart Downloader, second engine: the starter program. It is Python 3.14's own "python" command, nothing more:
 * Android lets an app run programs only from its native library folder, so this tiny program goes there as
 * libpy314.so and runs yt-dlp with libpython3.14.so (python.org's build for Android). */
#include <Python.h>

int main(int argc, char **argv) {
    return Py_BytesMain(argc, argv);
}
