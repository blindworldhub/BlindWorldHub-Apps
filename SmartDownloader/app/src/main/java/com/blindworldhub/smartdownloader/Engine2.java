package com.blindworldhub.smartdownloader;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The second download engine, for TikTok and Instagram: they now refuse a plain Python program and want it to look
 * like a web browser ("impersonation"). That needs curl_cffi, which runs only on a newer Python than the one inside
 * youtubedl-android. So this engine is its own Python 3.14 (from python.org, for Android) with curl_cffi, cffi and
 * yt-dlp, all in its own files: nativeLibraryDir/libpy314.so (a tiny starter program), libpython3.14.so and its
 * libraries, and libpy314.zip.so (Python's library, the extra packages and yt-dlp), which is unpacked once into
 * noBackupFilesDir/engine2. FFmpeg and QuickJS are the ones of the first engine. It is in 64-bit ARM phones only
 * (curl_cffi is made only for them); without it, the first engine does everything as before.
 */
final class Engine2 {
    private Engine2() { }

    private static final String STARTER = "libpy314.so", PACKAGE = "libpy314.zip.so";
    private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock();
    private static final Map<String, Process> RUNNING = Collections.synchronizedMap(new HashMap<String, Process>());
    private static final java.util.Set<String> STOPPED = Collections.synchronizedSet(new java.util.HashSet<String>());
    private static final long DAY = 24L * 3600 * 1000;
    private static volatile boolean ready;
    private static volatile String failed;            // why it could not get ready, or null

    // ------------------------------------------------------------------------------------------------ where it is

    private static File libDir(Context c) { return new File(c.getApplicationInfo().nativeLibraryDir); }
    private static File home(Context c) { return new File(c.getNoBackupFilesDir(), "engine2"); }
    private static File prefix(Context c) { return new File(home(c), "py"); }
    /** yt-dlp as one file (the "zipimport" build from yt-dlp's GitHub page): the built-in one, then the newest. */
    private static File ytdlp(Context c) { return new File(new File(home(c), "yt-dlp"), "yt-dlp"); }
    private static File ytdlpBackup(Context c) { return new File(new File(home(c), "yt-dlp"), "yt-dlp.before"); }
    private static File builtInYtdlp(Context c) { return new File(prefix(c), "yt-dlp"); }

    /** This phone has the second engine (64-bit ARM, or the x86_64 test build). */
    static boolean present(Context c) {
        File s = new File(libDir(c), STARTER), p = new File(libDir(c), PACKAGE);
        return s.isFile() && p.isFile();
    }

    /** The links that need the second engine. */
    static boolean wants(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.US);
        return u.matches("https?://([a-z0-9-]+\\.)*(tiktok\\.com|instagram\\.com)(/.*)?");
    }

    /** An error of the first engine that says the site wants a browser look (the second engine can do it). */
    static boolean helps(String error) {
        String e = error == null ? "" : error.toLowerCase(Locale.US);
        return e.contains("impersonat");
    }

    static String why() { return failed; }

    /** It got ready in this run of the app (Python, curl_cffi and yt-dlp all started). */
    static boolean isReady() { return ready; }

    /** Its own store for yt-dlp (not the first engine's: a different yt-dlp and Python). */
    private static File cacheDir(Context c) { return new File(c.getCacheDir(), "engine2-cache"); }

    // ------------------------------------------------------------------------------------------------ getting ready

    /** Unpacks Python and its packages the first time (and after the app is updated). Runs on a background thread. */
    static synchronized boolean prepare(Context ctx) {
        if (ready) return true;
        Context c = ctx.getApplicationContext();
        if (!present(c)) { failed = "not in this phone's app"; return false; }
        try {
            File pkg = new File(libDir(c), PACKAGE);
            File mark = new File(home(c), "unpacked.txt");
            String want = pkg.length() + ":" + pkg.lastModified();
            if (!want.equals(read(mark)) || !builtInYtdlp(c).isFile()) {
                long t0 = System.currentTimeMillis();
                deleteAll(prefix(c));
                unzip(pkg, prefix(c));
                write(mark, want);
                AppLog.info(c, "Engine2", "unpacked in " + (System.currentTimeMillis() - t0) + " ms");
            }
            if (!ytdlp(c).isFile() || ytdlp(c).length() == 0) copy(builtInYtdlp(c), ytdlp(c));
            // checked before with these same files: no Python start now (it would slow the first Find on small phones)
            File checked = new File(home(c), "checked.txt");
            String sig = want + "|" + ytdlp(c).length() + ":" + ytdlp(c).lastModified();
            if (sig.equals(read(checked))) {
                AppLog.info(c, "Engine2", "ready (the same files as checked before)");
                ready = true;
                failed = null;
                return true;
            }
            String v = versionOrNull(c);
            if (v == null && !sameFile(ytdlp(c), builtInYtdlp(c))) {
                // the updated yt-dlp does not start (after an app update, say): back to the one inside the app
                AppLog.info(c, "Engine2", "the updated yt-dlp did not start; using the one inside the app");
                copy(builtInYtdlp(c), ytdlp(c));
                v = versionOrNull(c);
            }
            if (v == null) throw new Exception("yt-dlp did not start");
            // the browser look must really work here: curl_cffi is listed as a source, not as "(unavailable)"
            if (!curlCffiWorks(c)) throw new Exception("curl_cffi does not work here");
            AppLog.info(c, "Engine2", "ready, yt-dlp " + v + ", curl_cffi works");
            write(checked, want + "|" + ytdlp(c).length() + ":" + ytdlp(c).lastModified());
            ready = true;
            failed = null;
            return true;
        } catch (Throwable t) {
            failed = String.valueOf(t.getMessage());
            AppLog.error(c, "Engine2", "could not get ready", t);
            return false;
        }
    }

    /** yt-dlp lists curl_cffi as a working source of the browser look (not as "unavailable"). */
    private static boolean curlCffiWorks(Context c) {
        try {
            String targets = run(c, Collections.singletonList("--list-impersonate-targets"), null, null);
            boolean ok = Pattern.compile("(?m)\\bcurl_cffi\\s*$").matcher(targets).find();
            if (!ok) AppLog.info(c, "Engine2", "curl_cffi is not listed as working: " + Engine.firstLine(targets.replace('\n', ' ')));
            return ok;
        } catch (Throwable t) {
            AppLog.info(c, "Engine2", "the browser-look check did not run: " + Engine.firstLine(t.getMessage()));
            return false;
        }
    }

    private static String versionOrNull(Context c) {
        try {
            String v = run(c, Collections.singletonList("--version"), null, null).trim();
            if (v.matches("\\d{4}\\.\\d{2}\\.\\d{2}.*")) return v;
            AppLog.info(c, "Engine2", "yt-dlp said: " + Engine.firstLine(v));
        } catch (Throwable t) {
            AppLog.info(c, "Engine2", "yt-dlp did not start: " + Engine.firstLine(t.getMessage()));
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ running yt-dlp

    /** Facts about a link (yt-dlp's JSON), like Engine.info. */
    static String info(Context c, List<String> args) throws Exception {
        if (!prepare(c)) throw new Exception("The second download engine is not ready: " + failed);
        LOCK.readLock().lock();
        try {
            return run(c, args, null, null);
        } finally {
            LOCK.readLock().unlock();
        }
    }

    /** A download, like Engine.download. */
    static void download(Context c, List<String> args, String id, Engine.Progress p) throws Exception {
        if (!prepare(c)) throw new Exception("The second download engine is not ready: " + failed);
        LOCK.readLock().lock();
        try {
            run(c, args, id, p);
        } finally {
            LOCK.readLock().unlock();
        }
    }

    static void cancel(String id) {
        Process p = RUNNING.remove(id);
        if (p != null) {
            STOPPED.add(id);
            try { p.destroy(); } catch (Throwable ignored) { }
        }
    }

    /** Thrown when a download was stopped on purpose (Pause, Cancel). */
    static final class Stopped extends Exception {
        Stopped() { super("stopped"); }
    }

    private static final Pattern PERCENT = Pattern.compile("\\[download\\]\\s+([\\d.]+)%");

    /** Runs yt-dlp with these options; returns what it printed. A non-zero end throws with its error text. */
    private static String run(Context c, List<String> args, String id, final Engine.Progress progress) throws Exception {
        File lib = libDir(c), pre = prefix(c);
        List<String> cmd = new ArrayList<String>();
        cmd.add(new File(lib, STARTER).getAbsolutePath());
        cmd.add("-X");
        cmd.add("utf8");
        cmd.add(ytdlp(c).getAbsolutePath());
        cmd.add("--ignore-config");                 // only the options the app gives, never a settings file
        boolean check = args.size() == 1 && args.get(0).startsWith("--") && (args.get(0).equals("--version")
                || args.get(0).equals("--list-impersonate-targets"));
        if (!check) {
            // the same helpers as the first engine: its FFmpeg (joining, MP3) and its QuickJS (YouTube's puzzle)
            cmd.add("--ffmpeg-location");
            cmd.add(new File(lib, "libffmpeg.so").getAbsolutePath());
            cmd.add("--js-runtimes");
            cmd.add("quickjs:" + new File(lib, "libqjs.so").getAbsolutePath());
        }
        for (int i = 0; i < args.size(); i++) {
            cmd.add(args.get(i));
            if ("--cache-dir".equals(args.get(i)) && i + 1 < args.size()) {
                cmd.add(cacheDir(c).getAbsolutePath());     // its own store instead of the first engine's
                i++;
            }
        }
        ProcessBuilder b = new ProcessBuilder(cmd);
        Map<String, String> env = b.environment();
        // the first engine's FFmpeg needs its own libraries and some of its Python's (libcrypto.so.3, libexpat.so.1
        // and others), as the first engine gives them; this engine's libraries come first (other names, and the newest
        // libc++_shared.so)
        File packages = new File(new File(c.getNoBackupFilesDir(), "youtubedl-android"), "packages");
        env.put("PYTHONHOME", pre.getAbsolutePath());
        env.put("PYTHONNOUSERSITE", "1");
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.put("LD_LIBRARY_PATH", lib.getAbsolutePath() + ":" + new File(pre, "lib").getAbsolutePath()
                + ":" + new File(packages, "python/usr/lib").getAbsolutePath() + ":" + new File(packages, "ffmpeg/usr/lib").getAbsolutePath()
                + ":" + new File(packages, "aria2c/usr/lib").getAbsolutePath());
        File certs = new File(pre, "lib/python3.14/site-packages/certifi/cacert.pem");
        if (certs.isFile()) env.put("SSL_CERT_FILE", certs.getAbsolutePath());
        env.put("HOME", home(c).getAbsolutePath());
        env.put("TMPDIR", c.getCacheDir().getAbsolutePath());
        env.put("PATH", System.getenv("PATH") + ":" + lib.getAbsolutePath());
        final Process p = b.start();
        if (id != null) RUNNING.put(id, p);
        final StringBuffer out = new StringBuffer(), err = new StringBuffer();
        // what a download prints is only its progress: the last part is enough (a long download prints a lot)
        Thread o = reader(p.getInputStream(), out, progress, progress != null ? 100000 : Integer.MAX_VALUE),
                e = reader(p.getErrorStream(), err, null, 200000);
        int code;
        try {
            o.join();
            e.join();
            code = p.waitFor();
        } catch (InterruptedException ie) {
            p.destroy();
            throw ie;
        } finally {
            if (id != null && RUNNING.get(id) == p) RUNNING.remove(id);
        }
        boolean stopped = id != null && STOPPED.remove(id);
        if (stopped) throw new Stopped();
        // the error is yt-dlp's last words (its stderr), never what it printed as facts (links, headers)
        if (code != 0) throw new Exception(err.length() > 0 ? tail(err.toString(), 4000) : "yt-dlp stopped (code " + code + ")");
        return out.toString();
    }

    private static Thread reader(final InputStream in, final StringBuffer keep, final Engine.Progress progress, final int most) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Reader r = new InputStreamReader(in, StandardCharsets.UTF_8);
                    StringBuilder line = new StringBuilder();
                    float last = -1;
                    int ch;
                    while ((ch = r.read()) != -1) {
                        keep.append((char) ch);
                        if (keep.length() > most) keep.delete(0, keep.length() - most / 2);
                        if (ch == '\r' || ch == '\n') {
                            if (progress != null && line.length() > 0) {
                                String l = line.toString();
                                Matcher m = PERCENT.matcher(l);
                                if (m.find()) try { last = Float.parseFloat(m.group(1)); } catch (NumberFormatException ignored) { }
                                progress.on(last, l);
                            }
                            line.setLength(0);
                        } else {
                            line.append((char) ch);
                        }
                    }
                } catch (Throwable ignored) { }
            }
        }, "engine2-read");
        t.start();
        return t;
    }

    // ------------------------------------------------------------------------------------------------ updating yt-dlp

    /** At most once a day, quietly, when nothing is downloading: the newest yt-dlp, tested before it is kept. */
    static void maybeUpdate(final Context c) {
        if (!present(c)) return;
        final android.content.SharedPreferences sp = c.getSharedPreferences("engine2", Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - sp.getLong("updated", 0) < DAY) return;
        new Thread(new Runnable() {
            @Override public void run() {
                if (DownloadService.busy() || !prepare(c)) return;
                sp.edit().putLong("updated", System.currentTimeMillis()).apply();
                update(c);
            }
        }, "engine2-update").start();
    }

    /** Downloads the newest yt-dlp; keeps it only if it starts and says its version. Returns a sentence for the log. */
    static String update(Context c) {
        File tmp = new File(c.getCacheDir(), "yt-dlp-engine2.new");
        LOCK.writeLock().lock();
        try {
            // the newest release by its name, then its file and yt-dlp's own list of SHA-256 sums for that release:
            // the file is kept only when its sum is the one in the list (a broken or swapped download is never run)
            String tag = latestTag();
            String base = "https://github.com/yt-dlp/yt-dlp/releases/download/" + tag + "/";
            File sums = new File(c.getCacheDir(), "yt-dlp-engine2.sums");
            try {
                fetch(base + "SHA2-256SUMS", sums, 64 * 1024);
                String want = sumFor(read(sums, 64 * 1024), "yt-dlp");
                if (want == null) throw new Exception("no sum for yt-dlp in the release " + tag);
                fetch(base + "yt-dlp", tmp, 40L * 1024 * 1024);
                String got = sha256(tmp);
                if (!want.equalsIgnoreCase(got)) throw new Exception("the download is not yt-dlp's file for " + tag + " (sha256 " + got + ")");
            } finally {
                //noinspection ResultOfMethodCallIgnored
                sums.delete();
            }
            if (tmp.length() < 500000) throw new Exception("the file is too small: " + tmp.length());
            if (sameFile(tmp, ytdlp(c))) return "already the newest";
            copy(ytdlp(c), ytdlpBackup(c));
            copy(tmp, ytdlp(c));
            String v;
            try { v = run(c, Collections.singletonList("--version"), null, null).trim(); } catch (Throwable t) { v = "failed: " + t.getMessage(); }
            boolean browserLook = v.matches("\\d{4}\\.\\d{2}\\.\\d{2}.*") && curlCffiWorks(c);
            if (!browserLook) {
                copy(ytdlpBackup(c), ytdlp(c));
                AppLog.info(c, "Engine2", "the new yt-dlp did not run here (" + Engine.firstLine(v) + "); kept the one before");
                return "kept the one before";
            }
            AppLog.info(c, "Engine2", "yt-dlp updated to " + v);
            return "updated to " + v;
        } catch (Throwable t) {
            AppLog.error(c, "Engine2", "update failed", t);
            return "update failed";
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            LOCK.writeLock().unlock();
        }
    }

    static String version(Context c) {
        if (!ready) return failed == null ? "not started yet" : "not ready";
        try { return run(c, Collections.singletonList("--version"), null, null).trim(); } catch (Throwable t) { return "?"; }
    }

    // ------------------------------------------------------------------------------------------------ files

    private static String tail(String s, int most) { return s.length() <= most ? s : s.substring(s.length() - most); }

    /** The name of yt-dlp's newest release: GitHub sends ".../releases/latest" on to ".../releases/tag/NAME". */
    private static String latestTag() throws Exception {
        java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("https://github.com/yt-dlp/yt-dlp/releases/latest").openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(false);
        h.setRequestProperty("User-Agent", Server.UA);
        try {
            int code = h.getResponseCode();
            String to = h.getHeaderField("Location");
            Matcher m = Pattern.compile("^https://github\\.com/yt-dlp/yt-dlp/releases/tag/([A-Za-z0-9._-]{1,40})$").matcher(to == null ? "" : to);
            if (code / 100 != 3 || !m.find()) throw new Exception("no newest release name (http " + code + ")");
            return m.group(1);
        } finally {
            h.disconnect();
        }
    }

    /** The SHA-256 a "SHA2-256SUMS" list gives for one file name ("<sum>  <name>" lines), or null. */
    static String sumFor(String list, String name) {
        for (String line : list.split("\n")) {
            String[] p = line.trim().split("\\s+");
            if (p.length == 2 && p[1].equals(name) && p[0].matches("[0-9a-fA-F]{64}")) return p[0];
        }
        return null;
    }

    private static String sha256(File f) throws Exception {
        java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) d.update(b, 0, n); } finally { in.close(); }
        StringBuilder x = new StringBuilder();
        for (byte b : d.digest()) x.append(String.format(Locale.US, "%02x", b));
        return x.toString();
    }

    private static String read(File f, int most) throws Exception {
        byte[] b = new byte[(int) Math.min(f.length(), most)];
        InputStream in = new FileInputStream(f);
        try { int got = 0, n; while (got < b.length && (n = in.read(b, got, b.length - got)) > 0) got += n; } finally { in.close(); }
        return new String(b, StandardCharsets.UTF_8);
    }

    /** Only GitHub's own addresses (the release page and its file servers). */
    private static boolean github(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String host = u.getHost().toLowerCase(Locale.US);
            return "https".equals(u.getProtocol()) && (host.equals("github.com") || host.endsWith(".github.com")
                    || host.endsWith(".githubusercontent.com"));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Downloads a file (GitHub sends it on to its file server; HTTPS all the way). */
    private static void fetch(String url, File to, long most) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            if (!github(url)) throw new Exception("not a GitHub address: " + url);
            java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setInstanceFollowRedirects(false);
            h.setRequestProperty("User-Agent", Server.UA);
            try {
                int code = h.getResponseCode();
                if (code / 100 == 3) {
                    String next = h.getHeaderField("Location");
                    if (next == null || !github(next)) throw new Exception("a redirect away from GitHub");
                    url = next;
                    continue;
                }
                if (code != 200) throw new Exception("http " + code);
                long length = h.getContentLength();
                if (length > most) throw new Exception("the file is too big: " + length);
                InputStream in = h.getInputStream();
                OutputStream out = new FileOutputStream(to);
                long total = 0;
                try {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        total += n;
                        if (total > most) throw new Exception("the file is too big");
                        out.write(b, 0, n);
                    }
                } finally { in.close(); out.close(); }
                if (length >= 0 && total != length) throw new Exception("the download stopped early: " + total + " of " + length);
                return;
            } finally {
                h.disconnect();
            }
        }
        throw new Exception("too many redirects");
    }

    private static void unzip(File zip, File to) throws Exception {
        //noinspection ResultOfMethodCallIgnored
        to.mkdirs();
        String root = to.getCanonicalPath() + File.separator;
        ZipInputStream in = new ZipInputStream(new FileInputStream(zip));
        try {
            byte[] buf = new byte[65536];
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                File f = new File(to, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new Exception("a bad name in the package: " + e.getName());
                if (e.isDirectory()) { //noinspection ResultOfMethodCallIgnored
                    f.mkdirs(); continue; }
                //noinspection ResultOfMethodCallIgnored
                f.getParentFile().mkdirs();
                OutputStream out = new FileOutputStream(f);
                try { int n; while ((n = in.read(buf)) > 0) out.write(buf, 0, n); } finally { out.close(); }
            }
        } finally {
            in.close();
        }
    }

    private static void copy(File from, File to) throws Exception {
        //noinspection ResultOfMethodCallIgnored
        to.getParentFile().mkdirs();
        File tmp = new File(to.getParentFile(), to.getName() + ".part");
        InputStream in = new FileInputStream(from);
        OutputStream out = new FileOutputStream(tmp);
        try { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n); } finally { in.close(); out.close(); }
        if (to.exists() && !to.delete()) throw new Exception("could not replace " + to.getName());
        if (!tmp.renameTo(to)) throw new Exception("could not write " + to.getName());
    }

    private static boolean sameFile(File a, File b) {
        if (!a.isFile() || !b.isFile() || a.length() != b.length()) return false;
        try {
            InputStream x = new FileInputStream(a), y = new FileInputStream(b);
            try {
                byte[] p = new byte[65536], q = new byte[65536];
                int n;
                while ((n = x.read(p)) > 0) {
                    int got = 0;
                    while (got < n) { int k = y.read(q, got, n - got); if (k <= 0) return false; got += k; }
                    for (int i = 0; i < n; i++) if (p[i] != q[i]) return false;
                }
                return true;
            } finally { x.close(); y.close(); }
        } catch (Throwable t) {
            return false;
        }
    }

    private static String read(File f) {
        try {
            byte[] b = new byte[(int) Math.min(f.length(), 4096)];
            InputStream in = new FileInputStream(f);
            try { int n = in.read(b); return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : ""; } finally { in.close(); }
        } catch (Throwable t) {
            return "";
        }
    }

    private static void write(File f, String s) throws Exception {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        OutputStream out = new FileOutputStream(f);
        try { out.write(s.getBytes(StandardCharsets.UTF_8)); } finally { out.close(); }
    }

    private static void deleteAll(File f) {
        if (f == null || !f.exists()) return;
        File[] in = f.listFiles();
        if (in != null) for (File x : in) deleteAll(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
