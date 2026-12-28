package com.blindworldhub.smartdownloader;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.services.youtube.ItagItem;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * A backup for YouTube, used only when yt-dlp could not get a single video: NewPipeExtractor (the library of the
 * NewPipe app, another way to read YouTube) finds the video, and its links are given to yt-dlp as yt-dlp's own facts
 * (the same JSON as Find), so the choices, the download, FFmpeg and everything after it stay the same.
 * It is in its own file and keeps nothing of its own. YouTube refuses cloud computers, so this could not be tested
 * there: the owner tests it on his phone.
 */
final class NewPipeBackup {
    private NewPipeBackup() { }

    /** NewPipe's own browser name for YouTube's web pages (its DownloaderImpl). */
    private static final String WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0";
    private static boolean started;

    private static synchronized void start() {
        if (started) return;
        NewPipe.init(new Net());
        started = true;
    }

    /**
     * yt-dlp's facts (JSON) for one YouTube video, made from what NewPipe found; null when NewPipe could not either.
     * Runs on a background thread. The reason yt-dlp failed is only logged.
     */
    static String infoOrNull(Context c, String url, Throwable why) {
        long t0 = System.currentTimeMillis();
        try {
            start();
            String json = info(url);
            AppLog.info(c, "NewPipe", "the backup found it in " + (System.currentTimeMillis() - t0) + " ms (yt-dlp could not: "
                    + Engine.firstLine(why == null ? "" : why.getMessage()) + ")");
            return json;
        } catch (Throwable t) {
            AppLog.info(c, "NewPipe", "the backup could not find it either: " + Engine.firstLine(String.valueOf(t)));
            return null;
        }
    }

    static String info(String url) throws Exception {
        StreamInfo s = StreamInfo.getInfo(ServiceList.YouTube, url);
        JSONObject o = new JSONObject();
        o.put("_type", "video");
        o.put("id", s.getId());
        o.put("title", s.getName());
        o.put("uploader", s.getUploaderName() == null ? "" : s.getUploaderName());
        o.put("duration", s.getDuration());
        o.put("webpage_url", url);
        o.put("original_url", url);
        o.put("extractor", "newpipe");
        o.put("extractor_key", "NewPipe");
        String thumb = bestThumbnail(s.getThumbnails());
        if (thumb != null) o.put("thumbnail", thumb);
        JSONArray formats = new JSONArray();
        for (VideoStream v : s.getVideoOnlyStreams()) {
            JSONObject f = common(v, "v");
            if (f == null) continue;
            f.put("vcodec", nonEmpty(v.getCodec(), "unknown"));
            f.put("acodec", "none");
            putPicture(f, v);
            formats.put(f);
        }
        for (VideoStream v : s.getVideoStreams()) {
            JSONObject f = common(v, "p");
            if (f == null) continue;
            String[] codecs = nonEmpty(v.getCodec(), "").split(",");
            f.put("vcodec", codecs[0].trim().length() > 0 ? codecs[0].trim() : "unknown");
            f.put("acodec", codecs.length > 1 ? codecs[1].trim() : "unknown");      // picture and sound together
            putPicture(f, v);
            formats.put(f);
        }
        for (AudioStream a : s.getAudioStreams()) {
            JSONObject f = common(a, "a");
            if (f == null) continue;
            f.put("vcodec", "none");
            f.put("acodec", nonEmpty(a.getCodec(), a.getFormat() == MediaFormat.M4A ? "mp4a.40.2" : "opus"));
            if (a.getAverageBitrate() > 0) f.put("abr", a.getAverageBitrate());
            else if (a.getBitrate() > 0) f.put("abr", a.getBitrate() / 1000.0);
            if (a.getBitrate() > 0) f.put("tbr", a.getBitrate() / 1000.0);
            // the original sound first; dubbed and described ones after it (as yt-dlp says it)
            AudioTrackType type = a.getAudioTrackType();
            f.put("language_preference", type == null || type == AudioTrackType.ORIGINAL ? 10 : -1);
            if (a.getAudioTrackName() != null) f.put("format_note", a.getAudioTrackName());
            formats.put(f);
        }
        if (formats.length() == 0) throw new Exception("NewPipe found the video, but no link that can be downloaded");
        o.put("formats", formats);
        return o.toString();
    }

    /** What every kind has: its id, link, file kind, size, and how to ask for it. Null for links that are not plain files. */
    private static JSONObject common(Stream st, String kind) throws Exception {
        if (!st.isUrl() || st.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) return null;
        String link = st.getContent();
        if (link == null || !link.startsWith("https://")) return null;
        JSONObject f = new JSONObject();
        ItagItem item = st.getItagItem();
        int itag = item != null ? item.id : st.getFormatId();
        f.put("format_id", "np" + kind + itag);
        f.put("url", link);
        MediaFormat mf = st.getFormat();
        f.put("ext", mf == null ? "mp4" : mf.getSuffix());
        f.put("protocol", "https");
        if (item != null && item.getContentLength() > 0) f.put("filesize", item.getContentLength());
        JSONObject h = new JSONObject();
        // YouTube's links answer the program that asked for them: the visionOS app's name for visionOS links
        h.put("User-Agent", YoutubeParsingHelper.isVisionOsStreamingUrl(link) ? YoutubeParsingHelper.getVisionOsUserAgent(null) : WEB_UA);
        f.put("http_headers", h);
        // as yt-dlp does for YouTube: in parts of 10 MB, so YouTube does not slow the download
        f.put("downloader_options", new JSONObject().put("http_chunk_size", 10485760));
        return f;
    }

    private static void putPicture(JSONObject f, VideoStream v) throws Exception {
        if (v.getWidth() > 0) f.put("width", v.getWidth());
        if (v.getHeight() > 0) f.put("height", v.getHeight());
        if (v.getFps() > 0) f.put("fps", v.getFps());
        if (v.getBitrate() > 0) f.put("tbr", v.getBitrate() / 1000.0);
    }

    private static String bestThumbnail(List<Image> images) {
        String best = null;
        int h = -1;
        if (images != null) for (Image i : images) {
            if (i.getUrl() != null && i.getHeight() >= h) { best = i.getUrl(); h = i.getHeight(); }
        }
        return best;
    }

    private static String nonEmpty(String s, String other) { return s == null || s.trim().length() == 0 ? other : s; }

    /** NewPipe asks the web through this (plain HttpURLConnection, nothing kept). */
    private static final class Net extends Downloader {
        @Override public Response execute(Request r) throws IOException, ReCaptchaException {
            HttpURLConnection h = (HttpURLConnection) new URL(r.url()).openConnection();
            h.setConnectTimeout(20000);
            h.setReadTimeout(30000);
            h.setRequestMethod(r.httpMethod());
            boolean ua = false;
            for (Map.Entry<String, List<String>> e : r.headers().entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if ("user-agent".equalsIgnoreCase(e.getKey())) ua = true;
                boolean first = true;
                for (String v : e.getValue()) {
                    if (first) h.setRequestProperty(e.getKey(), v); else h.addRequestProperty(e.getKey(), v);
                    first = false;
                }
            }
            if (!ua) h.setRequestProperty("User-Agent", WEB_UA);
            byte[] data = r.dataToSend();
            if (data != null) {
                h.setDoOutput(true);
                OutputStream out = h.getOutputStream();
                try { out.write(data); } finally { out.close(); }
            }
            try {
                int code = h.getResponseCode();
                if (code == 429) throw new ReCaptchaException("YouTube asks to confirm that this is not a robot", r.url());
                InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
                String body = "";
                if (in != null && !"HEAD".equals(r.httpMethod())) {
                    if ("gzip".equalsIgnoreCase(h.getContentEncoding())) in = new GZIPInputStream(in);
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    try { byte[] buf = new byte[16384]; int n; while ((n = in.read(buf)) > 0) b.write(buf, 0, n); } finally { in.close(); }
                    body = new String(b.toByteArray(), StandardCharsets.UTF_8);
                }
                Map<String, List<String>> headers = new HashMap<String, List<String>>();
                for (Map.Entry<String, List<String>> e : h.getHeaderFields().entrySet()) if (e.getKey() != null) headers.put(e.getKey(), e.getValue());
                return new Response(code, h.getResponseMessage(), headers, body, h.getURL().toString());
            } finally {
                h.disconnect();
            }
        }
    }
}
