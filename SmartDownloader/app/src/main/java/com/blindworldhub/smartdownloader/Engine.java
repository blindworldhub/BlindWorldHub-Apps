package com.blindworldhub.smartdownloader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/**
 * The download engine: yt-dlp with Python, QuickJS (YouTube needs it now) and FFmpeg (joining video and sound,
 * making MP3), all inside the app. It is made ready once, in the background, when the app starts. YouTube changes
 * often, so yt-dlp itself is brought up to date from its official GitHub page: the first time, and then at most once
 * a day when nothing is downloading.
 */
final class Engine {
    private Engine() { }

    static final int NOT_STARTED = 0, PREPARING = 1, READY = 2, FAILED = 3;

    interface Listener { void onEngine(int state, String text); }

    private static volatile int state = NOT_STARTED;
    private static volatile String text = "";
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Updating yt-dlp replaces its file, so nothing may run while it is being replaced. */
    private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock();
    private static final long DAY = 24L * 3600 * 1000;

    static int state() { return state; }
    static String text() { return text; }

    static void listen(Listener l) { synchronized (LISTENERS) { if (!LISTENERS.contains(l)) LISTENERS.add(l); } }
    static void unlisten(Listener l) { synchronized (LISTENERS) { LISTENERS.remove(l); } }

    private static void set(int s, String t) {
        state = s;
        text = t;
        final int fs = s;
        final String ft = t;
        MAIN.post(new Runnable() {
            @Override public void run() {
                List<Listener> copy;
                synchronized (LISTENERS) { copy = new ArrayList<Listener>(LISTENERS); }
                for (Listener l : copy) l.onEngine(fs, ft);
            }
        });
    }

    /** Starts getting ready (once). */
    static synchronized void start(final Context ctx) {
        if (state == PREPARING || state == READY) return;
        final Context c = ctx.getApplicationContext();
        set(PREPARING, "Getting the downloader ready. The first time this takes up to a minute.");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    YoutubeDL.getInstance().init(c);
                    FFmpeg.getInstance().init(c);
                    AppLog.info(c, "Engine", "ready, yt-dlp " + version(c));
                } catch (Throwable t) {
                    AppLog.error(c, "Engine", "could not get ready", t);
                    set(FAILED, "The downloader could not get ready on this phone. Please send a problem report from the menu.");
                    return;
                }
                if (Prefs.engineUpdated(c) == 0) {
                    set(PREPARING, "Getting the newest download engine. This needs internet, the first time only.");
                    update(c);
                }
                set(READY, "");
                maybeUpdateLater(c);
                // the second engine (TikTok, Instagram) gets ready by itself afterwards, so the first is not kept waiting
                if (Engine2.present(c)) {
                    new Thread(new Runnable() {
                        @Override public void run() { if (Engine2.prepare(c)) Engine2.maybeUpdate(c); }
                    }, "engine2-start").start();
                }
            }
        }, "engine-start").start();
    }

    /** Once a day, quietly, when nothing is downloading. */
    static void maybeUpdateLater(final Context c) {
        if (System.currentTimeMillis() - Prefs.engineUpdated(c) < DAY) return;
        new Thread(new Runnable() {
            @Override public void run() {
                if (DownloadService.busy()) return;
                update(c);
            }
        }, "engine-update").start();
    }

    /** yt-dlp's file as the library keeps it, and the copy kept before an update (to go back if the new one does not run). */
    private static File ytdlpFile(Context c) { return new File(new File(new File(c.getNoBackupFilesDir(), "youtubedl-android"), "yt-dlp"), "yt-dlp"); }
    private static File backupFile(Context c) { return new File(new File(c.getNoBackupFilesDir(), "engine-backup"), "yt-dlp"); }

    /** Brings yt-dlp up to date. Returns a sentence for the person. Runs on a background thread. */
    static String update(Context c) {
        LOCK.writeLock().lock();
        try {
            // keep the working yt-dlp first: if the new one does not run on this phone, the app goes back to it
            String oldTag = libraryPrefs(c).getString("dlpVersion", null);
            String oldName = libraryPrefs(c).getString("dlpVersionName", null);
            boolean kept = copy(ytdlpFile(c), backupFile(c));
            YoutubeDL.UpdateStatus s = YoutubeDL.getInstance().updateYoutubeDL(c, YoutubeDL.UpdateChannel.STABLE.INSTANCE);
            Prefs.setEngineUpdated(c, System.currentTimeMillis());
            if (s == YoutubeDL.UpdateStatus.DONE && !selfTest(c)) {
                if (kept && copy(backupFile(c), ytdlpFile(c))) {
                    libraryPrefs(c).edit().putString("dlpVersion", oldTag).putString("dlpVersionName", oldName).apply();
                    AppLog.info(c, "Engine", "the new yt-dlp did not run here; went back to " + version(c));
                    return "A new download engine came out, but it did not work on this phone, so the app kept version " + version(c) + ".";
                }
                AppLog.info(c, "Engine", "the new yt-dlp did not run here, and the old one could not be put back");
                return "A new download engine came out, but it does not work on this phone, and the one before could not be "
                        + "put back. Press Menu, then Send a problem report.";
            }
            AppLog.info(c, "Engine", "update: " + s + ", now " + version(c));
            return s == YoutubeDL.UpdateStatus.DONE ? "The download engine was updated to version " + version(c) + "."
                    : "The download engine is already the newest, version " + version(c) + ".";
        } catch (Throwable t) {
            AppLog.error(c, "Engine", "update failed", t);
            return "The download engine could not be updated. Check the internet and try again.";
        } finally {
            LOCK.writeLock().unlock();
        }
    }

    /**
     * Where youtubedl-android itself keeps which yt-dlp it has (its SharedPrefsHelper: the file "youtubedl-android",
     * keys dlpVersion and dlpVersionName; the helper is not visible to the app). After going back to the yt-dlp kept
     * before, the library's record is put back too.
     */
    private static android.content.SharedPreferences libraryPrefs(Context c) {
        return c.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE);
    }

    /** The new yt-dlp starts on this phone and says its version. */
    private static boolean selfTest(Context c) {
        try {
            YoutubeDLRequest r = new YoutubeDLRequest(java.util.Collections.<String>emptyList());
            r.addOption("--version");
            String out = YoutubeDL.getInstance().execute(r, null, false, null).getOut();
            boolean ok = out != null && out.trim().matches("\\d{4}\\.\\d{2}\\.\\d{2}.*");
            AppLog.info(c, "Engine", "self-test of the new yt-dlp: " + (ok ? "ok, " + out.trim() : "failed: " + firstLine(out)));
            return ok;
        } catch (Throwable t) {
            AppLog.error(c, "Engine", "self-test of the new yt-dlp failed", t);
            return false;
        }
    }

    private static boolean copy(File from, File to) {
        if (!from.isFile()) return false;
        try {
            //noinspection ResultOfMethodCallIgnored
            to.getParentFile().mkdirs();
            File tmp = new File(to.getParentFile(), to.getName() + ".new");
            java.io.InputStream in = new java.io.FileInputStream(from);
            java.io.OutputStream out = new java.io.FileOutputStream(tmp);
            try {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            } finally { in.close(); out.close(); }
            if (to.exists() && !to.delete()) return false;
            return tmp.renameTo(to);
        } catch (Throwable t) {
            return false;
        }
    }

    static String version(Context c) {
        try {
            String v = YoutubeDL.getInstance().versionName(c);
            if (v == null || v.length() == 0) v = YoutubeDL.getInstance().version(c);
            return v == null || v.length() == 0 ? "2025.11.12 (built in)" : v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** yt-dlp's own store (YouTube's player code and what it worked out), kept between runs; the library turns it off unless it is given. */
    static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "yt-dlp-cache");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /**
     * Node.js (made by tools/node, 64-bit phones): for YouTube's puzzle yt-dlp prefers it to the slow QuickJS, and
     * if Node.js fails, yt-dlp goes on with QuickJS by itself. Phones without it keep QuickJS alone.
     */
    static final String NODE = "libnode.so";

    static void addNode(Context c, YoutubeDLRequest r) {
        File n = new File(c.getApplicationInfo().nativeLibraryDir, NODE);
        if (n.isFile()) r.addOption("--js-runtimes", "node:" + n.getAbsolutePath());
    }

    /** YouTube's quick way first: the "visionos" player needs no JavaScript, so no slow QuickJS (about 4 seconds instead of 15 or more). */
    static final String FAST_YOUTUBE = "youtube:player_client=visionos";

    /** Facts about a link (yt-dlp's JSON). Runs on a background thread. */
    static String info(Context c, String url, boolean playlist) throws Exception {
        Throwable second = null;
        if (Engine2.wants(url) && Engine2.present(c)) {
            // TikTok and Instagram: the second engine (it can look like a web browser)
            try {
                long t0 = System.currentTimeMillis();
                String out = Engine2.info(c, infoRequest(c, url, playlist, null).buildCommand());
                AppLog.info(c, "Engine", "found with the second engine in " + (System.currentTimeMillis() - t0) + " ms");
                return out;
            } catch (Throwable t) {
                second = t;
                // its answer stands when it really ran (the first engine would only say less); else the first one tries
                if (Engine2.isReady()) throw t instanceof Exception ? (Exception) t : new Exception(t.getMessage(), t);
                AppLog.info(c, "Engine", "the second engine is not ready (" + firstLine(t.getMessage()) + "); trying the first");
            }
        }
        try {
            return info1(c, url, playlist);
        } catch (Exception e) {
            if (second == null && Engine2.helps(e.getMessage()) && Engine2.prepare(c)) {
                AppLog.info(c, "Engine", "the site wants a browser look; trying the second engine");
                return Engine2.info(c, infoRequest(c, url, playlist, null).buildCommand());
            }
            throw e;
        }
    }

    private static String info1(Context c, String url, boolean playlist) throws Exception {
        if (!playlist && Formats.isYouTube(url)) {
            long t0 = System.currentTimeMillis();
            try {
                String fast = info(c, url, false, FAST_YOUTUBE);
                if (Formats.usable(fast)) {
                    AppLog.info(c, "Engine", "found the quick way in " + (System.currentTimeMillis() - t0) + " ms");
                    return fast;
                }
                AppLog.info(c, "Engine", "the quick way gave too few qualities; asking the usual way");
            } catch (Throwable t) {
                AppLog.info(c, "Engine", "the quick way did not work (" + firstLine(t.getMessage()) + "); asking the usual way");
            }
        }
        long t1 = System.currentTimeMillis();
        String out;
        try {
            out = info(c, url, playlist, null);
        } catch (Exception e) {
            // one YouTube video that yt-dlp could not get: NewPipe's way is tried as a backup (NewPipeBackup)
            if (!playlist && Formats.isYouTube(url)) {
                String backup = NewPipeBackup.infoOrNull(c, url, e);
                if (backup != null) return backup;
            }
            throw e;
        }
        AppLog.info(c, "Engine", "found in " + (System.currentTimeMillis() - t1) + " ms");
        return out;
    }

    private static String info(Context c, String url, boolean playlist, String extractorArgs) throws Exception {
        YoutubeDLRequest r = infoRequest(c, url, playlist, extractorArgs);
        LOCK.readLock().lock();
        try {
            YoutubeDLResponse res = YoutubeDL.getInstance().execute(r, null, false, null);
            return res.getOut();
        } finally {
            LOCK.readLock().unlock();
        }
    }

    private static YoutubeDLRequest infoRequest(Context c, String url, boolean playlist, String extractorArgs) {
        YoutubeDLRequest r = new YoutubeDLRequest(url);
        Login.addCookies(c, r, url);
        r.addOption("--dump-single-json");
        r.addOption("--no-warnings");
        r.addOption("--socket-timeout", "30");
        r.addOption("--cache-dir", cacheDir(c).getAbsolutePath());
        addNode(c, r);
        if (extractorArgs != null) r.addOption("--extractor-args", extractorArgs);
        if (playlist) {
            r.addOption("--flat-playlist");
            r.addOption("--yes-playlist");
            // a YouTube "Mix" (a list made for you, links with list=RD...) never ends: the first 100 are enough
            if (Formats.isMix(url)) r.addOption("--playlist-end", "100");
        } else {
            r.addOption("--no-playlist");
        }
        return r;
    }

    static String firstLine(String s) {
        if (s == null) return "";
        String t = s.trim();
        int n = t.indexOf('\n');
        t = n > 0 ? t.substring(0, n) : t;
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    /** A YouTube search: the first results (yt-dlp's JSON). Runs on a background thread. */
    static String search(Context c, String words, int count) throws Exception {
        YoutubeDLRequest r = new YoutubeDLRequest("ytsearch" + count + ":" + words);
        r.addOption("--cache-dir", cacheDir(c).getAbsolutePath());
        r.addOption("--flat-playlist");
        r.addOption("--dump-single-json");
        r.addOption("--no-warnings");
        r.addOption("--socket-timeout", "30");
        LOCK.readLock().lock();
        try {
            return YoutubeDL.getInstance().execute(r, null, false, null).getOut();
        } finally {
            LOCK.readLock().unlock();
        }
    }

    interface Progress { void on(float percent, String line); }

    /**
     * A download; throws when it fails or is cancelled. Runs on a background thread. TikTok and Instagram go to the
     * second engine when the phone has it; any link goes to it when the first engine says the site wants a browser look.
     */
    static void download(Context c, String url, YoutubeDLRequest r, String id, final Progress p) throws Exception {
        if (Engine2.wants(url) && Engine2.present(c) && Engine2.prepare(c)) {
            Engine2.download(c, r.buildCommand(), id, p);
            return;
        }
        try {
            download1(r, id, p);
        } catch (YoutubeDL.CanceledException e) {
            throw e;
        } catch (Exception e) {
            if (Engine2.helps(e.getMessage()) && Engine2.prepare(c)) {
                AppLog.info(c, "Engine", "the site wants a browser look; downloading with the second engine");
                Engine2.download(c, r.buildCommand(), id, p);
                return;
            }
            throw e;
        }
    }

    private static void download1(YoutubeDLRequest r, String id, final Progress p) throws Exception {
        LOCK.readLock().lock();
        try {
            YoutubeDL.getInstance().execute(r, id, false, new Function3<Float, Long, String, Unit>() {
                @Override public Unit invoke(Float percent, Long eta, String line) {
                    p.on(percent == null ? -1f : percent, line == null ? "" : line);
                    return Unit.INSTANCE;
                }
            });
        } finally {
            LOCK.readLock().unlock();
        }
    }

    static void cancel(String id) {
        try { YoutubeDL.getInstance().destroyProcessById(id); } catch (Throwable ignored) { }
        Engine2.cancel(id);
    }

    /**
     * yt-dlp's error, said simply, for this link. On a phone without the second engine (32-bit phones), TikTok and
     * Instagram were tried with the first one; when that fails, the person is told why.
     */
    static String plain(Context c, String url, String err) {
        String p = plain(err);
        if (Engine2.wants(url) && !Engine2.present(c) && maybe64(err, p))
            p += " On this phone TikTok and Instagram may not work: their newer download engine needs a 64-bit phone.";
        return p;
    }

    /** The error could come from the missing second engine (not a private, removed or too-big video, say). */
    private static boolean maybe64(String err, String said) {
        String e = err == null ? "" : err.toLowerCase(Locale.US);
        if (e.contains("impersonat") || e.contains("unable to extract")) return true;
        return said.startsWith("The download did not work.") || said.startsWith("This site asked to sign in")
                || said.startsWith("No internet");
    }

    /** yt-dlp's error, said simply. */
    static String plain(String err) {
        String e = err == null ? "" : err;
        String low = e.toLowerCase();
        if (low.contains("sign in to confirm") || low.contains("not a bot"))
            return "YouTube asked to confirm that this is not a robot. Wait a few minutes, or change between Wi-Fi and mobile data, and try again.";
        if (low.contains("login required") || low.contains("log in") || low.contains("logged-in") || low.contains("use --cookies")
                || low.contains("--cookies-from-browser") || low.contains("rate-limit reached") || low.contains("requested content is not available")
                || low.contains("cannot parse data"))
            return "This site asked to sign in to show this video. If it is a public video, wait a little and try again. "
                    + "For Instagram and Facebook you can also sign in: press Menu, then Sign in to Instagram or Sign in to Facebook, and try again.";
        if (low.contains("private video")) return "This video is private, so it cannot be downloaded.";
        // yt-dlp found no sound to turn into audio (a video without sound, like some Instagram reels)
        if (low.contains("unable to obtain file audio codec"))
            return "No sound was found in this video, so an audio file cannot be made from it. Choose Video instead.";
        if (low.contains("members-only") || low.contains("join this channel")) return "This video is only for the channel's members.";
        if (low.contains("age") && low.contains("confirm your age")) return "YouTube allows this video only to signed-in adults, so it cannot be downloaded here.";
        if (low.contains("video unavailable") || low.contains("has been removed") || low.contains("not available"))
            return "This video is not available. It may have been removed, or it is blocked in your country.";
        if (low.contains("unsupported url")) return "This link is not supported. Please check the link.";
        if (low.contains("is not a valid url") || low.contains("no such file")) return "This does not look like a video link. Please check the link.";
        if (low.contains("unable to download webpage") || low.contains("name resolution") || low.contains("network is unreachable")
                || low.contains("timed out") || low.contains("connection") || low.contains("errno 7"))
            return "No internet, or the connection is too slow. Check the internet and try again.";
        if (low.contains("http error 403") || low.contains("forbidden"))
            return "YouTube refused the download. Press Menu, then Update the download engine, and try again.";
        if (low.contains("no space left")) return "The phone's storage is full. Free some space and try again.";
        if (low.contains("requested format is not available")) return "This quality is not available for this video. Please choose another one.";
        return "The download did not work. Press Menu, then Update the download engine, and try again. If it still fails, press Report.";
    }
}
