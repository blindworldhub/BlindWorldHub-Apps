package com.blindworldhub.smartdownloader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Turns yt-dlp's facts about a link into the choices the person sees. Video: the file type (MP4, MKV, WEBM, MOV,
 * AVI, 3GP) and then the quality (each resolution with its size and the sound's kbps; 60 and 30 frames per second
 * apart when the site has both; H.264 is said, it plays on every phone). Audio: the file type (MP3, M4A, AAC, OPUS,
 * OGG, WAV, FLAC) and then the quality: each sound of the site as it comes, and made at 32 to 320 kbps (MP3 70 and 100
 * as an average; OGG one good quality), with the size. Every choice carries the yt-dlp options it needs.
 */
final class Formats {
    private Formats() { }

    static final String[] VIDEO_TYPES = { "MP4", "MKV", "WEBM", "MOV", "AVI", "3GP" };
    static final String[] AUDIO_TYPES = { "MP3", "M4A", "AAC", "OPUS", "OGG", "WAV", "FLAC" };
    static final int[] KBPS = { 320, 256, 192, 160, 128, 112, 100, 96, 80, 70, 64, 48, 32 };
    /** MP3 has only these kbps as a steady rate (CBR); others (70, 100) are made as an average (ABR, LAME --abr). */
    static final int[] MP3_CBR = { 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320 };

    static final class Option {
        final String type, key, label;
        final boolean audio;
        final long bytes;           // about how big the file will be, 0 when not known
        final List<String> args;
        Option(String type, String key, String label, boolean audio, long bytes, String... args) {
            this.type = type;
            this.key = key;
            this.label = label;
            this.audio = audio;
            this.bytes = bytes;
            this.args = Collections.unmodifiableList(Arrays.asList(args));
        }
    }

    static final class Media {
        String title = "", uploader = "", url = "";
        long duration;              // seconds, 0 when not known
        boolean playlist;
        int count;                  // videos in a playlist
        /** file type ("MP4") -> its qualities, best first; only the types this link can give */
        final Map<String, List<Option>> video = new LinkedHashMap<String, List<Option>>();
        final Map<String, List<Option>> audio = new LinkedHashMap<String, List<Option>>();
        /** yt-dlp's facts as they came (one video only): the download uses them again, so the site is not asked twice */
        String json = "";
    }

    private static final String MERGE = "--merge-output-format";

    static Media parse(String json) throws Exception {
        JSONObject o = new JSONObject(json.trim());
        Media m = new Media();
        m.title = clean(o.optString("title", ""));
        m.uploader = clean(o.optString("uploader", o.optString("channel", "")));
        m.url = o.optString("webpage_url", o.optString("original_url", ""));
        String type = o.optString("_type", "video");
        if ("playlist".equals(type) || "multi_video".equals(type)) {
            m.playlist = true;
            JSONArray e = o.optJSONArray("entries");
            m.count = o.optInt("playlist_count", e == null ? 0 : e.length());
            if (e != null && e.length() > 0) m.count = e.length();
            if (m.title.length() == 0) m.title = "Playlist";
            addPlaylistChoices(m);
            return m;
        }
        if (m.title.length() == 0) m.title = "Video";
        m.json = json.trim();
        m.duration = (long) o.optDouble("duration", 0);
        Facts f = facts(o.optJSONArray("formats"), m.duration);
        addVideoChoices(m, f);
        addAudioChoices(m, f, m.duration);
        return m;
    }

    // ------------------------------------------------------------------------------------------------ the facts

    /** What the link offers, per height and for the sound alone. */
    private static final class Facts {
        // height -> what that height has (sizes of the best video alone, its kinds, its frames per second)
        final TreeMap<Integer, Height> heights = new TreeMap<Integer, Height>(Collections.<Integer>reverseOrder());
        long m4a, opus, anyAudio;           // sizes of the best sound alone
        int m4aKbps, opusKbps, anyKbps;
        boolean webmAudio;
        /** every sound alone that the link offers (YouTube: several kbps of M4A and of OPUS) */
        final List<Sound> sounds = new ArrayList<Sound>();
    }

    /** One height: the best sizes (all frames per second, and 30 or less), and which kinds of picture it has. */
    private static final class Height {
        long mp4, webm, any, mp4Low, webmLow, anyLow;       // ...Low: 30 frames per second or less
        boolean fast, slow;                                 // more than 30, or 30 or less, frames per second
        boolean avcFast, avcSlow, av1Fast, av1Slow;         // H.264 or AV1 in MP4, at each of those
        int maxFps, lowFps;                                 // the most frames per second, and the most of 30 or less
        int width;                                          // the widest picture of this height (upright videos are narrow)
    }

    /** One sound alone, as the site gives it. */
    static final class Sound {
        final String id, ext, codec;
        final int kbps, lang;           // lang: yt-dlp's language preference (the original sound is the highest)
        final long bytes;
        Sound(String id, String ext, String codec, int kbps, int lang, long bytes) {
            this.id = id; this.ext = ext; this.codec = codec; this.kbps = kbps; this.lang = lang; this.bytes = bytes;
        }
    }

    private static Facts facts(JSONArray formats, long duration) {
        Facts x = new Facts();
        if (formats == null) return x;
        // the sound of the original language ranks highest (YouTube can also have dubbed sounds)
        int bestLang = Integer.MIN_VALUE;
        for (int i = 0; i < formats.length(); i++) {
            JSONObject f = formats.optJSONObject(i);
            if (f != null && "none".equals(f.optString("vcodec", "none")) && !"none".equals(f.optString("acodec", "none")))
                bestLang = Math.max(bestLang, f.optInt("language_preference", 0));
        }
        for (int i = 0; i < formats.length(); i++) {
            JSONObject f = formats.optJSONObject(i);
            if (f == null || isJunk(f)) continue;
            String v = f.optString("vcodec", "none"), a = f.optString("acodec", "none"), ext = f.optString("ext", "");
            boolean hasV = !"none".equals(v) && !"null".equals(v), hasA = !"none".equals(a) && !"null".equals(a);
            long size = size(f, duration);
            int kbps = (int) Math.round(f.optDouble("abr", 0));
            if (!hasV && hasA) {
                if (kbps <= 0) kbps = (int) Math.round(f.optDouble("tbr", 0));
                if ("webm".equals(ext)) x.webmAudio = true;
                String id = f.optString("format_id", "");
                // a plain sound: not a "DRC" (volume-squashed) copy, and in the original language
                String note = (f.optString("format_note", "") + " " + id).toLowerCase(Locale.US);
                int lang = f.optInt("language_preference", 0);
                boolean plain = !note.contains("drc") && lang == bestLang;
                if (plain) {
                    if ("m4a".equals(ext) && better(size, kbps, x.m4a, x.m4aKbps)) { x.m4a = size; x.m4aKbps = kbps; }
                    if (a.startsWith("opus") && better(size, kbps, x.opus, x.opusKbps)) { x.opus = size; x.opusKbps = kbps; }
                    if (better(size, kbps, x.anyAudio, x.anyKbps)) { x.anyAudio = size; x.anyKbps = kbps; }
                }
                if (id.length() > 0 && kbps > 0 && !note.contains("drc"))
                    x.sounds.add(new Sound(id, ext, a, kbps, lang, size));
                continue;
            }
            int h = f.optInt("height", 0);
            if (!hasV || h < 100) continue;
            Height s = x.heights.get(h);
            if (s == null) { s = new Height(); x.heights.put(h, s); }
            s.width = Math.max(s.width, f.optInt("width", 0));
            double fps = f.optDouble("fps", 0);
            boolean low = fps <= 0 || fps <= 31;
            if (low) s.slow = true; else s.fast = true;
            s.maxFps = Math.max(s.maxFps, (int) Math.round(fps));
            if (low && fps > 0) s.lowFps = Math.max(s.lowFps, (int) Math.round(fps));
            if ("mp4".equals(ext)) {
                s.mp4 = Math.max(s.mp4, size);
                if (low) s.mp4Low = Math.max(s.mp4Low, size);
                if (v.startsWith("avc1")) { if (low) s.avcSlow = true; else s.avcFast = true; }
                if (v.startsWith("av01")) { if (low) s.av1Slow = true; else s.av1Fast = true; }
            }
            if ("webm".equals(ext)) { s.webm = Math.max(s.webm, size); if (low) s.webmLow = Math.max(s.webmLow, size); }
            s.any = Math.max(s.any, size);
            if (low) s.anyLow = Math.max(s.anyLow, size);
            if (hasA && kbps > 0 && x.anyKbps == 0) x.anyKbps = kbps;     // a file with picture and sound together
        }
        if (x.anyAudio == 0 && x.anyKbps == 0) {
            // only volume-squashed or dubbed sounds: the best of them stands for the sound
            for (Sound so : x.sounds) if (better(so.bytes, so.kbps, x.anyAudio, x.anyKbps)) { x.anyAudio = so.bytes; x.anyKbps = so.kbps; }
        }
        return x;
    }

    // ------------------------------------------------------------------------------------------------ one video

    private static void addVideoChoices(Media m, Facts f) {
        long sound = f.m4a > 0 ? f.m4a : f.anyAudio;
        int soundKbps = f.m4a > 0 ? f.m4aKbps : f.anyKbps;
        List<Option> mp4 = new ArrayList<Option>(), mkv = new ArrayList<Option>(), webm = new ArrayList<Option>(), g3 = new ArrayList<Option>();
        List<Option> mov = new ArrayList<Option>(), avi = new ArrayList<Option>();
        for (Map.Entry<Integer, Height> e : f.heights.entrySet()) {
            int h = e.getKey();
            Height s = e.getValue();
            // an upright video (TikTok, Instagram, Shorts: 720 wide, 1280 high) is named by its short side, as
            // phones and sites do (720p); the choice itself still picks by height
            String qn = quality(s.width > 0 && s.width < h ? s.width : h);
            // the main choice of each height: its best (with 60 frames per second when the site has them)
            boolean both = s.fast && s.slow;
            String fpsWord = s.fast ? ", " + s.maxFps + " frames per second" : "";
            long v = s.mp4 > 0 ? s.mp4 : s.any;
            // the kind of picture is said for the frames per second this choice takes (the same choice the selector makes)
            String kind = s.fast ? kind(s.avcFast, s.av1Fast) : kind(s.avcSlow, s.av1Slow);
            String kindLow = kind(s.avcSlow, s.av1Slow);
            String sel = mp4Format(h, s.fast ? "[fps>31]" : "");
            mp4.add(new Option("MP4", "" + h, qn + fpsWord + kind + about(v > 0 ? v + sound : 0) + kbps(soundKbps), false, v > 0 ? v + sound : 0,
                    "-f", sel, MERGE, "mp4"));
            mkv.add(new Option("MKV", "" + h, qn + fpsWord + about(s.any > 0 ? s.any + f.anyAudio : 0) + kbps(f.anyKbps), false,
                    s.any > 0 ? s.any + f.anyAudio : 0,
                    "-f", "bv*[height=" + h + "]+ba/b[height=" + h + "]/bv*[height<=" + h + "]+ba/b",
                    MERGE, "mkv", "--remux-video", "mkv"));
            mov.add(new Option("MOV", "" + h, qn + fpsWord + kind + about(v > 0 ? v + sound : 0) + kbps(soundKbps), false, v > 0 ? v + sound : 0,
                    "-f", sel, MERGE, "mp4", "--remux-video", "mov"));
            if (h <= 1080) avi.add(avi(h, qn, v > 0 ? v + sound : 0));
            if (s.webm > 0 && f.webmAudio) {
                long ws = s.webm + (f.opus > 0 ? f.opus : f.anyAudio);
                webm.add(new Option("WEBM", "" + h, qn + fpsWord + about(ws) + kbps(f.opusKbps > 0 ? f.opusKbps : f.anyKbps), false, ws,
                        "-f", "bv*[height=" + h + "][ext=webm]+ba[ext=webm]", MERGE, "webm"));
            }
            if (both) {
                // the same height at 30 frames per second or less (the number is said: 30, 25 or 24): a smaller
                // file, and easier for old phones
                long lv = s.mp4Low > 0 ? s.mp4Low : s.anyLow;
                String lowWord = ", " + (s.lowFps > 0 ? s.lowFps : 30) + " frames per second";
                mp4.add(new Option("MP4", h + "-30", qn + lowWord + kindLow + about(lv > 0 ? lv + sound : 0) + kbps(soundKbps),
                        false, lv > 0 ? lv + sound : 0, "-f", mp4Format(h, "[fps<=31]"), MERGE, "mp4"));
                mkv.add(new Option("MKV", h + "-30", qn + lowWord + about(s.anyLow > 0 ? s.anyLow + f.anyAudio : 0) + kbps(f.anyKbps),
                        false, s.anyLow > 0 ? s.anyLow + f.anyAudio : 0,
                        "-f", "bv*[height=" + h + "][fps<=31]+ba/bv*[height=" + h + "]+ba/b[height=" + h + "]/bv*[height<=" + h + "]+ba/b",
                        MERGE, "mkv", "--remux-video", "mkv"));
                mov.add(new Option("MOV", h + "-30", qn + lowWord + kindLow + about(lv > 0 ? lv + sound : 0) + kbps(soundKbps),
                        false, lv > 0 ? lv + sound : 0, "-f", mp4Format(h, "[fps<=31]"), MERGE, "mp4", "--remux-video", "mov"));
                if (s.webmLow > 0 && f.webmAudio) {
                    long ws = s.webmLow + (f.opus > 0 ? f.opus : f.anyAudio);
                    webm.add(new Option("WEBM", h + "-30", qn + lowWord + about(ws) + kbps(f.opusKbps > 0 ? f.opusKbps : f.anyKbps),
                            false, ws, "-f", "bv*[height=" + h + "][fps<=31][ext=webm]+ba[ext=webm]/bv*[height=" + h + "][ext=webm]+ba[ext=webm]", MERGE, "webm"));
                }
            }
            if (h <= 360) g3.add(threeGp(h, h + "p", m.duration));
        }
        if (mp4.isEmpty()) {
            // the site does not say its qualities (some Facebook and TikTok links): the best one it has
            mp4.add(new Option("MP4", "best", "Best quality" + kbps(soundKbps), false, 0, "-f", "bv*+ba/b", MERGE, "mp4", "--remux-video", "mp4"));
            mkv.add(new Option("MKV", "best", "Best quality", false, 0, "-f", "bv*+ba/b", MERGE, "mkv", "--remux-video", "mkv"));
            mov.add(new Option("MOV", "best", "Best quality", false, 0, "-f", "bv*+ba/b", MERGE, "mp4", "--remux-video", "mov"));
        }
        if (avi.isEmpty()) avi.add(avi(720, "720p or less", 0));
        if (g3.isEmpty()) g3.add(threeGp(360, "360p or less", m.duration));
        m.video.put("MP4", mp4);
        m.video.put("MKV", mkv);
        if (!webm.isEmpty()) m.video.put("WEBM", webm);
        m.video.put("MOV", mov);
        m.video.put("AVI", avi);
        m.video.put("3GP", g3);
    }

    /** MP4 of one height: H.264 first (it plays on every phone), then any MP4, then anything joined into MP4. */
    private static String kind(boolean avc, boolean av1) {
        return avc ? ", H.264, plays on every phone" : av1 ? ", AV1, may not play on older phones" : "";
    }

    private static String mp4Format(int h, String fps) {
        String hh = "[height=" + h + "]" + fps;
        return "bv*" + hh + "[ext=mp4][vcodec^=avc1]+ba[ext=m4a]/bv*" + hh + "[ext=mp4]+ba[ext=m4a]/bv*" + hh + "+ba/b[height=" + h + "]"
                + "/bv*[height<=" + h + "]+ba/b";
    }

    /** AVI is made on the phone (picture MPEG-4, sound MP3, the classic AVI that old players know). */
    private static Option avi(int h, String what, long bytes) {
        // the size known is the download's; the AVI made from it may come out bigger (its picture kind is older)
        return new Option("AVI", "" + h, what + ", sound 192 kbps, made on the phone (slower)"
                + (bytes > 0 ? ", the download is about " + size(bytes) + ", the AVI file may be bigger" : ""), false, bytes,
                "-f", "bv*[height<=" + h + "][ext=mp4]+ba[ext=m4a]/bv*[height<=" + h + "]+ba/b[height<=" + h + "]/b",
                "--recode-video", "avi",
                "--postprocessor-args", "VideoConvertor:-c:v mpeg4 -q:v 4 -c:a libmp3lame -b:a 192k -ac 2");
    }

    /** 3GP is made on the phone from a small video (picture MPEG-4, sound AAC), for old phones and small files. */
    private static Option threeGp(int h, String what, long duration) {
        long bytes = duration > 0 ? duration * (h <= 144 ? 160 : h <= 240 ? 300 : 500) * 125L : 0;
        return new Option("3GP", "" + h, what + about(bytes) + ", sound 64 kbps (made on the phone, slower)", false, bytes,
                "-f", "bv*[height<=" + h + "]+ba/b[height<=" + h + "]/wv*+ba/w",
                // yt-dlp cannot make 3GP by name: it makes a MOV file whose inside is 3GP (-f 3gp), and the app
                // gives it the .3gp name when it saves it (DownloadService)
                "--recode-video", "mov",
                "--postprocessor-args", "VideoConvertor:-c:v mpeg4 -q:v 5 -c:a aac -b:a 64k -ac 2 -ar 44100 -f 3gp");
    }

    private static void addAudioChoices(Media m, Facts f, long duration) {
        for (String t : AUDIO_TYPES) m.audio.put(t, audioType(t, f, duration));
    }

    /** The qualities of one audio file type. f is null for a playlist (sizes are not known then). */
    private static List<Option> audioType(String t, Facts f, long duration) {
        List<Option> list = new ArrayList<Option>();
        String fmt = t.toLowerCase(Locale.US);
        if ("OGG".equals(t)) fmt = "vorbis";
        if ("WAV".equals(t) || "FLAC".equals(t)) {
            long bytes = duration * ("WAV".equals(t) ? 1411 : 850) * 125L;
            list.add(new Option(t, "lossless", "Lossless, the best (a big file)" + about(bytes), true, bytes,
                    "-f", "ba/b", "-x", "--audio-format", fmt, "--embed-metadata"));
            return list;
        }
        if ("OGG".equals(t)) {
            // FFmpeg's own OGG (Vorbis) maker does not follow a kbps; it makes a good quality, about 100 kbps
            long bytes = duration * 100 * 125L;
            list.add(new Option(t, "good", "Good quality" + about(bytes), true, bytes,
                    "-f", "ba/b", "-x", "--audio-format", fmt, "--embed-metadata",
                    "--postprocessor-args", "ExtractAudio:-c:a vorbis -strict -2 -ac 2 -q:a 6"));
            return list;
        }
        if ("M4A".equals(t) && (f == null || f.m4a > 0)) {
            list.add(new Option(t, "original", "Original quality, as it comes" + (f != null && f.m4aKbps > 0 ? ", " + f.m4aKbps + " kbps" : "")
                    + about(f == null ? 0 : f.m4a) + " (fastest)", true, f == null ? 0 : f.m4a,
                    "-f", "ba[ext=m4a]/ba/b", "-x", "--audio-format", "m4a", "--embed-metadata"));
        }
        if ("OPUS".equals(t) && (f == null || f.opus > 0)) {
            list.add(new Option(t, "original", "Original quality, as it comes" + (f != null && f.opusKbps > 0 ? ", " + f.opusKbps + " kbps" : "")
                    + about(f == null ? 0 : f.opus) + " (fastest)", true, f == null ? 0 : f.opus,
                    "-f", "ba[acodec^=opus]/ba/b", "-x", "--audio-format", "opus", "--embed-metadata"));
        }
        // the other sounds the site has, each as it comes (YouTube: M4A about 48 and 129 kbps, OPUS about 50, 70 and 160)
        if (f != null && ("M4A".equals(t) || "AAC".equals(t) || "OPUS".equals(t))) addSounds(list, t, f);
        // made at the chosen kbps: from a sound of another kind, so that it is really made again at that quality
        String from = "M4A".equals(t) || "AAC".equals(t) ? "ba[acodec^=opus]/ba/b" : "OPUS".equals(t) ? "ba[ext=m4a]/ba/b" : "ba/b";
        for (int k : KBPS) {
            String q = k >= 320 ? " (best)" : k == 128 ? " (good, smaller file)" : k <= 32 ? " (smallest file, for speech)"
                    : k <= 48 ? " (small file, for speech)" : "";
            long bytes = duration * k * 125L;
            List<String> a = new ArrayList<String>(Arrays.asList("-f", from, "-x", "--audio-format", fmt, "--audio-quality", k + "K", "--embed-metadata"));
            // FFmpeg in the app has its own OPUS and OGG (Vorbis) makers, not the outside ones yt-dlp asks for by name
            if ("OPUS".equals(t)) a.addAll(Arrays.asList("--postprocessor-args", "ExtractAudio:-c:a opus -strict -2 -ar 48000 -b:a " + k + "k"));
            boolean average = "MP3".equals(t) && Arrays.binarySearch(MP3_CBR, k) < 0;
            // LAME's average bitrate (ABR): any kbps from 8 to 320, the file comes out at about that kbps
            if (average) a.addAll(Arrays.asList("--postprocessor-args", "ExtractAudio:-abr 1"));
            list.add(new Option(t, "" + k, k + " kbps" + (average ? " on average" : "") + q + about(bytes), true, bytes, a.toArray(new String[0])));
        }
        return list;
    }

    /**
     * Each sound alone of the site (of this kind), as it comes: nothing is made again, so it is the fastest and loses
     * nothing. The best one is already the "Original quality" choice; the others follow, best first. Only the sounds of
     * the original language (YouTube can also have dubbed ones).
     */
    private static void addSounds(List<Option> list, String t, Facts f) {
        int best = Integer.MIN_VALUE;
        for (Sound s : f.sounds) best = Math.max(best, s.lang);
        boolean opus = "OPUS".equals(t);
        List<Sound> mine = new ArrayList<Sound>();
        for (Sound s : f.sounds) {
            if (s.lang != best) continue;
            boolean isOpus = s.codec.startsWith("opus"), isAac = s.codec.startsWith("mp4a") || "m4a".equals(s.ext);
            if (opus ? isOpus : isAac) mine.add(s);
        }
        Collections.sort(mine, new java.util.Comparator<Sound>() {
            @Override public int compare(Sound a, Sound b) { return b.kbps - a.kbps; }
        });
        int top = opus ? f.opusKbps : f.m4aKbps;
        java.util.Set<Integer> seen = new java.util.HashSet<Integer>();
        boolean haveOriginal = !list.isEmpty();                 // M4A and OPUS start with "Original quality"
        for (Sound s : mine) {
            if (!seen.add(s.kbps)) continue;
            if (haveOriginal && s.kbps == top) continue;        // that one is "Original quality" already
            String fmt = "AAC".equals(t) ? "aac" : opus ? "opus" : "m4a";
            list.add(new Option(t, "src-" + s.kbps, "As it comes, " + s.kbps + " kbps" + about(s.bytes) + " (fast)", true, s.bytes,
                    "-f", s.id + "/ba" + (opus ? "[acodec^=opus]" : "[ext=m4a]") + "/ba/b", "-x", "--audio-format", fmt, "--embed-metadata"));
        }
    }

    // ------------------------------------------------------------------------------------------------ a playlist

    private static void addPlaylistChoices(Media m) {
        List<Option> mp4 = new ArrayList<Option>(), mkv = new ArrayList<Option>(), g3 = new ArrayList<Option>();
        for (int h : new int[] { 1080, 720, 480, 360 }) {
            String what = h == 1080 ? "Best, up to 1080p" : quality(h);
            mp4.add(new Option("MP4", "" + h, what, false, 0,
                    "-f", "bv*[height<=" + h + "][ext=mp4]+ba[ext=m4a]/bv*[height<=" + h + "]+ba/b[height<=" + h + "]/b",
                    MERGE, "mp4"));
            mkv.add(new Option("MKV", "" + h, what, false, 0,
                    "-f", "bv*[height<=" + h + "]+ba/b[height<=" + h + "]/b", MERGE, "mkv", "--remux-video", "mkv"));
        }
        List<Option> mov = new ArrayList<Option>(), avi = new ArrayList<Option>();
        for (int h : new int[] { 1080, 720, 480, 360 }) {
            String what = h == 1080 ? "Best, up to 1080p" : quality(h);
            mov.add(new Option("MOV", "" + h, what, false, 0,
                    "-f", "bv*[height<=" + h + "][ext=mp4][vcodec^=avc1]+ba[ext=m4a]/bv*[height<=" + h + "][ext=mp4]+ba[ext=m4a]/bv*[height<=" + h + "]+ba/b[height<=" + h + "]/b",
                    MERGE, "mp4", "--remux-video", "mov"));
        }
        avi.add(avi(720, "720p or less", 0));
        avi.add(avi(480, "480p or less", 0));
        g3.add(threeGp(360, "360p or less", 0));
        g3.add(threeGp(240, "240p or less", 0));
        m.video.put("MP4", mp4);
        m.video.put("MKV", mkv);
        m.video.put("MOV", mov);
        m.video.put("AVI", avi);
        m.video.put("3GP", g3);
        for (String t : AUDIO_TYPES) m.audio.put(t, audioType(t, null, 0));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** A bigger sound is better; with the same size (often 0, not known), the higher kbps. */
    private static boolean better(long size, int kbps, long bestSize, int bestKbps) {
        return size > bestSize || size == bestSize && kbps >= bestKbps;
    }

    private static boolean isJunk(JSONObject f) {
        String note = f.optString("format_note", "").toLowerCase(Locale.US);
        String ext = f.optString("ext", "");
        return note.contains("storyboard") || "mhtml".equals(ext) || f.optString("format_id", "").startsWith("sb");
    }

    private static long size(JSONObject f, long duration) {
        long s = f.optLong("filesize", 0);
        if (s <= 0) s = f.optLong("filesize_approx", 0);
        if (s <= 0 && duration > 0) {
            double tbr = f.optDouble("tbr", 0);
            if (tbr > 0) s = (long) (tbr * 125.0 * duration);
        }
        return Math.max(0, s);
    }

    static String quality(int h) {
        if (h >= 2160) return h + "p (4K)";
        if (h >= 1440) return h + "p (2K)";
        if (h >= 1080) return h + "p (Full HD)";
        if (h >= 720) return h + "p (HD)";
        return h + "p";
    }

    private static String about(long bytes) {
        return bytes > 0 ? ", about " + size(bytes) : "";
    }

    private static String kbps(int k) {
        return k > 0 ? ", sound " + k + " kbps" : "";
    }

    static String size(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024) return String.format(Locale.US, "%.1f GB", mb / 1024.0);
        if (mb >= 10) return Math.round(mb) + " MB";
        return String.format(Locale.US, "%.1f MB", Math.max(0.1, mb));
    }

    static String duration(long s) {
        if (s <= 0) return "";
        long h = s / 3600, mi = (s % 3600) / 60, se = s % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h).append(h == 1 ? " hour " : " hours ");
        if (mi > 0) b.append(mi).append(mi == 1 ? " minute " : " minutes ");
        if (se > 0 && h == 0) b.append(se).append(se == 1 ? " second" : " seconds");
        return b.toString().trim();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    /** The first web link in shared text (YouTube's Share gives "title https://youtu.be/..." in some apps). */
    static String findLink(String text) {
        if (text == null) return "";
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("https?://[^\\s<>\"']+").matcher(text);
        return mm.find() ? mm.group() : text.trim();
    }

    /** Only a web link, or "" (for the copied-link offer). */
    static String onlyLink(String text) {
        if (text == null) return "";
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("https?://[^\\s<>\"']+").matcher(text);
        return mm.find() ? mm.group() : "";
    }

    /** A link of a site Smart Downloader knows well (the copied-link offer is made only for these). */
    static boolean knownSite(String url) {
        String u = url.toLowerCase(Locale.US);
        return u.matches("https?://([a-z0-9-]+\\.)*(youtube\\.com|youtu\\.be|tiktok\\.com|instagram\\.com|facebook\\.com|fb\\.watch|fb\\.com)(/.*)?");
    }

    /** A YouTube link (also YouTube Music and Shorts). */
    static boolean isYouTube(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.US);
        return u.matches("https?://([a-z0-9-]+\\.)*(youtube\\.com|youtu\\.be|youtube-nocookie\\.com)(/.*)?");
    }

    /** A YouTube "Mix" (list=RD...), a list made for the person that never ends. */
    static boolean isMix(String url) {
        return isYouTube(url) && url.matches(".*[?&]list=RD[^&]*.*");
    }

    /**
     * Facts good enough to show the choices and to download from: some sound alone, and some picture of 360p or more.
     * (YouTube's quick way can come back with fewer qualities; then the usual way is asked.)
     */
    static boolean usable(String json) {
        try {
            JSONObject o = new JSONObject(json.trim());
            JSONArray f = o.optJSONArray("formats");
            if (f == null) return false;
            boolean sound = false, picture = false;
            for (int i = 0; i < f.length(); i++) {
                JSONObject x = f.optJSONObject(i);
                if (x == null || isJunk(x)) continue;
                boolean v = !"none".equals(x.optString("vcodec", "none")), a = !"none".equals(x.optString("acodec", "none"));
                if (!v && a) sound = true;
                if (v && x.optInt("height", 0) >= 360) picture = true;
            }
            return sound && picture;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The site that may need signing in (Instagram or Facebook), or null. */
    static String loginSite(String url) {
        String u = url.toLowerCase(Locale.US);
        if (u.matches("https?://([a-z0-9-]+\\.)*instagram\\.com(/.*)?")) return "instagram";
        if (u.matches("https?://([a-z0-9-]+\\.)*(facebook\\.com|fb\\.watch|fb\\.com)(/.*)?")) return "facebook";
        return null;
    }

    /** A YouTube video link that also names a playlist (…watch?v=X&list=Y). */
    static boolean videoInPlaylist(String url) {
        String u = url.toLowerCase(Locale.US);
        return u.contains("list=") && (u.contains("v=") || u.contains("youtu.be/"));
    }

    /** A link to a playlist only. */
    static boolean playlistOnly(String url) {
        String u = url.toLowerCase(Locale.US);
        return u.contains("list=") && !videoInPlaylist(url);
    }

    // ------------------------------------------------------------------------------------------------ search

    static final class Found {
        final String title, by, url;
        final long duration;
        Found(String title, String by, String url, long duration) { this.title = title; this.by = by; this.url = url; this.duration = duration; }
        String spoken() {
            String d = duration(duration);
            return title + (by.length() > 0 ? ", by " + by : "") + (d.length() > 0 ? ", " + d : "");
        }
    }

    /** yt-dlp's answer to a YouTube search ("ytsearch20:words" with --flat-playlist). */
    static List<Found> searchResults(String json) throws Exception {
        List<Found> out = new ArrayList<Found>();
        JSONArray e = new JSONObject(json.trim()).optJSONArray("entries");
        if (e == null) return out;
        for (int i = 0; i < e.length(); i++) {
            JSONObject o = e.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            String url = o.optString("url", "");
            if (!url.startsWith("http")) url = id.length() > 0 ? "https://www.youtube.com/watch?v=" + id : "";
            if (url.length() == 0 || url.contains("/channel/") || url.contains("/@")) continue;
            String t = clean(o.optString("title", ""));
            if (t.length() == 0) continue;
            out.add(new Found(t, clean(o.optString("channel", o.optString("uploader", ""))), url, (long) o.optDouble("duration", 0)));
        }
        return out;
    }
}
