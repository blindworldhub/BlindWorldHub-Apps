package com.blindworldhub.smartdownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class FormatsTest {

    private static final String VIDEO = "{\"_type\":\"video\",\"title\":\"  Test  video \",\"uploader\":\"Blind World Hub\",\"duration\":125,"
            + "\"webpage_url\":\"https://www.youtube.com/watch?v=abc\",\"formats\":["
            + "{\"format_id\":\"sb0\",\"ext\":\"mhtml\",\"vcodec\":\"none\",\"acodec\":\"none\",\"format_note\":\"storyboard\"},"
            + "{\"format_id\":\"140\",\"ext\":\"m4a\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"abr\":129.5,\"filesize\":2000000},"
            + "{\"format_id\":\"251\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":140,\"filesize\":2100000},"
            + "{\"format_id\":\"18\",\"ext\":\"mp4\",\"vcodec\":\"avc1\",\"acodec\":\"mp4a\",\"height\":360,\"filesize\":5000000},"
            + "{\"format_id\":\"136\",\"ext\":\"mp4\",\"vcodec\":\"avc1\",\"acodec\":\"none\",\"height\":720,\"filesize\":20000000},"
            + "{\"format_id\":\"247\",\"ext\":\"webm\",\"vcodec\":\"vp9\",\"acodec\":\"none\",\"height\":720,\"filesize\":15000000},"
            + "{\"format_id\":\"313\",\"ext\":\"webm\",\"vcodec\":\"vp9\",\"acodec\":\"none\",\"height\":2160,\"tbr\":8000}"
            + "]}";

    private static List<String> labels(List<Formats.Option> l) {
        List<String> out = new ArrayList<String>();
        for (Formats.Option o : l) out.add(o.label);
        return out;
    }

    @Test public void video() throws Exception {
        Formats.Media m = Formats.parse(VIDEO);
        assertEquals("Test video", m.title);
        assertFalse(m.playlist);
        assertEquals(Arrays.asList("MP4", "MKV", "WEBM", "MOV", "AVI", "3GP"), new ArrayList<String>(m.video.keySet()));
        List<Formats.Option> mp4 = m.video.get("MP4");
        assertEquals(3, mp4.size());
        assertTrue(mp4.get(0).label, mp4.get(0).label.startsWith("2160p (4K), about"));
        assertEquals("720p (HD), H.264, plays on every phone, about 21 MB, sound 130 kbps", mp4.get(1).label);
        assertEquals("360p, H.264, plays on every phone, about 6.7 MB, sound 130 kbps", mp4.get(2).label);
        assertTrue(mp4.get(1).args.contains("mp4"));
        assertEquals(20000000L + 2000000L, mp4.get(1).bytes);
        // WEBM only where there is a WEBM picture (2160 and 720), with the opus sound
        assertEquals(2, m.video.get("WEBM").size());
        assertTrue(m.video.get("WEBM").get(1).label, m.video.get("WEBM").get(1).label.startsWith("720p (HD), about 16 MB, sound 140 kbps"));
        assertTrue(m.video.get("MKV").get(0).args.contains("mkv"));
        // 3GP: only 360p or smaller
        assertEquals(1, m.video.get("3GP").size());
        assertTrue(m.video.get("3GP").get(0).args.contains("mov"));
        assertTrue(m.video.get("3GP").get(0).args.get(m.video.get("3GP").get(0).args.size() - 1).endsWith("-f 3gp"));
        assertTrue(m.audio.get("OPUS").get(1).args.contains("ExtractAudio:-c:a opus -strict -2 -ar 48000 -b:a 320k"));
        assertEquals("2 minutes 5 seconds", Formats.duration(m.duration));
    }

    @Test public void audio() throws Exception {
        Formats.Media m = Formats.parse(VIDEO);
        assertEquals(Arrays.asList("MP3", "M4A", "AAC", "OPUS", "OGG", "WAV", "FLAC"), new ArrayList<String>(m.audio.keySet()));
        List<Formats.Option> mp3 = m.audio.get("MP3");
        assertEquals(13, mp3.size());
        assertEquals("320 kbps (best), about 4.8 MB", mp3.get(0).label);
        assertEquals("128 kbps (good, smaller file), about 1.9 MB", mp3.get(4).label);
        assertEquals("48 kbps (small file, for speech), about 0.7 MB", mp3.get(11).label);
        assertEquals("70 kbps on average, about 1.0 MB", mp3.get(9).label);
        assertEquals("32 kbps (smallest file, for speech), about 0.5 MB", mp3.get(12).label);
        assertTrue(mp3.get(9).args.containsAll(Arrays.asList("--audio-quality", "70K", "--postprocessor-args", "ExtractAudio:-abr 1")));
        assertFalse(mp3.get(4).args.contains("ExtractAudio:-abr 1"));
        assertEquals("100 kbps on average, about 1.5 MB", mp3.get(6).label);
        assertTrue(mp3.get(4).args.containsAll(Arrays.asList("--audio-format", "mp3", "--audio-quality", "128K")));
        List<Formats.Option> m4a = m.audio.get("M4A");
        assertEquals(14, m4a.size());
        assertEquals("Original quality, as it comes, 130 kbps, about 1.9 MB (fastest)", m4a.get(0).label);
        assertTrue(m4a.get(1).args.contains("ba[acodec^=opus]/ba/b"));
        assertEquals(14, m.audio.get("OPUS").size());
        // AAC: the M4A sound as it comes (nothing made again), then the made ones
        assertEquals("As it comes, 130 kbps, about 1.9 MB (fast)", m.audio.get("AAC").get(0).label);
        assertEquals(14, m.audio.get("AAC").size());
        assertTrue(m.audio.get("OGG").get(0).args.contains("vorbis"));
        assertEquals(1, m.audio.get("WAV").size());
        assertEquals(1, m.audio.get("FLAC").size());
        assertTrue(m.audio.get("FLAC").get(0).args.contains("flac"));
        for (List<Formats.Option> l : m.audio.values()) for (Formats.Option o : l) assertTrue(o.audio);
        for (List<Formats.Option> l : m.video.values()) for (Formats.Option o : l) assertFalse(o.audio);
    }

    @Test public void playlist() throws Exception {
        Formats.Media m = Formats.parse("{\"_type\":\"playlist\",\"title\":\"Lectures\",\"entries\":[{\"id\":\"a\"},{\"id\":\"b\"}]}");
        assertTrue(m.playlist);
        assertEquals(2, m.count);
        assertEquals(4, m.video.get("MP4").size());
        assertEquals(2, m.video.get("3GP").size());
        assertEquals(14, m.audio.get("M4A").size());
        assertEquals(13, m.audio.get("MP3").size());
        assertEquals(4, m.video.get("MOV").size());
        assertEquals(2, m.video.get("AVI").size());
    }

    @Test public void noFormats() throws Exception {
        Formats.Media m = Formats.parse("{\"title\":\"Clip\",\"url\":\"https://x/y.mp4\"}");
        assertEquals(1, m.video.get("MP4").size());
        assertEquals("Best quality", m.video.get("MP4").get(0).label);
        assertFalse(m.video.containsKey("WEBM"));
        assertEquals(1, m.video.get("3GP").size());
        // no M4A or OPUS sound alone: no "original" choice
        assertEquals(13, m.audio.get("M4A").size());
        assertEquals(labels(m.audio.get("MP3")).size(), 13);
        assertEquals("Best quality", m.video.get("MOV").get(0).label);
        assertEquals(1, m.video.get("AVI").size());
    }

    @Test public void links() {
        assertEquals("https://youtu.be/abc?si=1", Formats.findLink("Watch this https://youtu.be/abc?si=1 now"));
        assertEquals("", Formats.onlyLink("no link here"));
        assertTrue(Formats.videoInPlaylist("https://www.youtube.com/watch?v=a&list=PL1"));
        assertTrue(Formats.playlistOnly("https://www.youtube.com/playlist?list=PL1"));
        assertFalse(Formats.playlistOnly("https://youtu.be/a?list=PL1"));
        assertEquals("1 hour 1 minute", Formats.duration(3661));
        assertTrue(Formats.knownSite("https://vm.tiktok.com/ZMabc/"));
        assertTrue(Formats.knownSite("https://www.instagram.com/reel/xyz/"));
        assertTrue(Formats.knownSite("https://fb.watch/abc/"));
        assertTrue(Formats.knownSite("https://m.youtube.com/watch?v=a"));
        assertFalse(Formats.knownSite("https://example.com/youtube.com"));
        assertEquals("instagram", Formats.loginSite("https://www.instagram.com/p/abc/"));
        assertEquals("facebook", Formats.loginSite("https://www.facebook.com/share/v/abc/"));
        assertNull(Formats.loginSite("https://www.tiktok.com/@a/video/1"));
    }

    @Test public void sameLink() {
        assertEquals(Job.sameLink("https://youtu.be/abcdefgh?si=XYZ"), Job.sameLink("https://www.youtube.com/watch?v=abcdefgh"));
        assertEquals(Job.sameLink("https://m.youtube.com/watch?v=abcdefgh&feature=share"), Job.sameLink("https://www.youtube.com/watch?v=abcdefgh"));
        assertEquals(Job.sameLink("https://www.instagram.com/reel/xyz/?igsh=123"), Job.sameLink("https://instagram.com/reel/xyz"));
        assertFalse(Job.sameLink("https://youtu.be/abcdefgh").equals(Job.sameLink("https://youtu.be/abcdefgX")));
        assertEquals("35 seconds left", Job.left(35));
        assertEquals("2 minutes left", Job.left(100));
        assertEquals("1 hour 5 minutes left", Job.left(3900));
    }

    @Test public void search() throws Exception {
        List<Formats.Found> f = Formats.searchResults("{\"_type\":\"playlist\",\"entries\":["
                + "{\"id\":\"abc12345678\",\"title\":\"Naat\",\"channel\":\"Ch\",\"duration\":245,\"url\":\"https://www.youtube.com/watch?v=abc12345678\"},"
                + "{\"id\":\"UCxyz\",\"title\":\"A channel\",\"url\":\"https://www.youtube.com/channel/UCxyz\"},"
                + "{\"id\":\"def\",\"title\":\"Talk\"}]}");
        assertEquals(2, f.size());
        assertEquals("Naat, by Ch, 4 minutes 5 seconds", f.get(0).spoken());
        assertEquals("https://www.youtube.com/watch?v=def", f.get(1).url);
    }

    /** YouTube-like: several sounds (two M4A, three OPUS, a dubbed one), and 1080p at 60 and at 30 frames per second. */
    @Test
    public void sixtyOnlyAsVp9() throws Exception {
        String j = "{\"_type\":\"video\",\"title\":\"V\",\"duration\":10,\"formats\":["
                + "{\"format_id\":\"140\",\"ext\":\"m4a\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"abr\":129},"
                + "{\"format_id\":\"137\",\"ext\":\"mp4\",\"vcodec\":\"avc1.640028\",\"acodec\":\"none\",\"height\":1080,\"fps\":30,\"filesize\":5000000},"
                + "{\"format_id\":\"303\",\"ext\":\"webm\",\"vcodec\":\"vp9\",\"acodec\":\"none\",\"height\":1080,\"fps\":60,\"filesize\":6000000}]}";
        Formats.Media m = Formats.parse(j);
        List<String> mp4 = labels(m.video.get("MP4"));
        assertTrue(mp4.get(0), mp4.get(0).startsWith("1080p (Full HD), 60 frames per second, about"));
        assertTrue(mp4.get(1), mp4.get(1).startsWith("1080p (Full HD), 30 frames per second, H.264, plays on every phone"));
    }

    @Test public void uprightVideo() throws Exception {
        // TikTok and Instagram: 720 wide and 1280 high is "720p", as phones and sites name it; it is still chosen by height
        String j = "{\"_type\":\"video\",\"title\":\"U\",\"duration\":10,\"formats\":["
                + "{\"format_id\":\"a\",\"ext\":\"mp4\",\"vcodec\":\"avc1.64001F\",\"acodec\":\"mp4a.40.2\",\"width\":720,\"height\":1280,\"tbr\":1000},"
                + "{\"format_id\":\"b\",\"ext\":\"mp4\",\"vcodec\":\"avc1.64001F\",\"acodec\":\"mp4a.40.2\",\"width\":360,\"height\":640,\"tbr\":400}]}";
        Formats.Media m = Formats.parse(j);
        List<String> mp4 = labels(m.video.get("MP4"));
        assertTrue(mp4.get(0), mp4.get(0).startsWith("720p (HD), H.264, plays on every phone"));
        assertTrue(mp4.get(1), mp4.get(1).startsWith("360p, H.264, plays on every phone"));
        assertTrue(m.video.get("MP4").get(0).args.get(1).startsWith("bv*[height=1280]"));
    }

    @Test public void soundsWithoutSizes() throws Exception {
        // a site that gives only the kbps of its sounds (no size, no total bit rate): each still comes "as it comes"
        String j = "{\"_type\":\"video\",\"title\":\"S\",\"duration\":10,\"formats\":["
                + "{\"format_id\":\"a1\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":160},"
                + "{\"format_id\":\"a2\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":64}]}";
        List<String> opus = labels(Formats.parse(j).audio.get("OPUS"));
        assertTrue(opus.get(0), opus.get(0).startsWith("As it comes, 160 kbps"));
        assertTrue(opus.get(1), opus.get(1).startsWith("As it comes, 64 kbps"));
        assertTrue(opus.get(2), opus.get(2).startsWith("320 kbps"));
    }

    private static final String RICH = "{\"_type\":\"video\",\"title\":\"Rich\",\"duration\":100,\"formats\":["
            + "{\"format_id\":\"139\",\"ext\":\"m4a\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.5\",\"abr\":48.8,\"tbr\":48.8,\"language_preference\":10},"
            + "{\"format_id\":\"140\",\"ext\":\"m4a\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"abr\":129.4,\"tbr\":129.4,\"language_preference\":10},"
            + "{\"format_id\":\"140-drc\",\"ext\":\"m4a\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"abr\":129.4,\"tbr\":129.4,\"format_note\":\"medium, DRC\",\"language_preference\":10},"
            + "{\"format_id\":\"249\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":50.1,\"tbr\":50.1,\"language_preference\":10},"
            + "{\"format_id\":\"250\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":70.2,\"tbr\":70.2,\"language_preference\":10},"
            + "{\"format_id\":\"251\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":163.0,\"tbr\":163.0,\"language_preference\":10},"
            + "{\"format_id\":\"251-1\",\"ext\":\"webm\",\"vcodec\":\"none\",\"acodec\":\"opus\",\"abr\":100.0,\"tbr\":100.0,\"language_preference\":-1},"
            + "{\"format_id\":\"299\",\"ext\":\"mp4\",\"vcodec\":\"avc1.64002a\",\"acodec\":\"none\",\"height\":1080,\"fps\":60,\"filesize\":30000000},"
            + "{\"format_id\":\"137\",\"ext\":\"mp4\",\"vcodec\":\"avc1.640028\",\"acodec\":\"none\",\"height\":1080,\"fps\":30,\"filesize\":20000000},"
            + "{\"format_id\":\"401\",\"ext\":\"mp4\",\"vcodec\":\"av01.0.12M.08\",\"acodec\":\"none\",\"height\":2160,\"fps\":30,\"filesize\":90000000}"
            + "]}";

    @Test public void richSoundsAndFrames() throws Exception {
        Formats.Media m = Formats.parse(RICH);
        // OPUS: the best as "Original", then the other real ones (70, 50), not the dubbed 100; then the made ones
        List<String> opus = labels(m.audio.get("OPUS"));
        assertTrue(opus.get(0), opus.get(0).startsWith("Original quality, as it comes, 163 kbps"));
        assertTrue(opus.get(1), opus.get(1).startsWith("As it comes, 70 kbps"));
        assertTrue(opus.get(2), opus.get(2).startsWith("As it comes, 50 kbps"));
        assertTrue(opus.get(3), opus.get(3).startsWith("320 kbps"));
        assertTrue(m.audio.get("OPUS").get(1).args.contains("250/ba[acodec^=opus]/ba/b"));
        // M4A: 129 as "Original" (once, not the DRC copy too), then 49
        List<String> m4a = labels(m.audio.get("M4A"));
        assertTrue(m4a.get(0), m4a.get(0).startsWith("Original quality, as it comes, 129 kbps"));
        assertTrue(m4a.get(1), m4a.get(1).startsWith("As it comes, 49 kbps"));
        assertTrue(m4a.get(2), m4a.get(2).startsWith("320 kbps"));
        // 1080p: the best (60 per second) and the 30 one apart; 2160p AV1 is said
        List<String> mp4 = labels(m.video.get("MP4"));
        assertTrue(mp4.get(0), mp4.get(0).startsWith("2160p (4K), AV1, may not play on older phones"));
        assertTrue(mp4.get(1), mp4.get(1).startsWith("1080p (Full HD), 60 frames per second, H.264, plays on every phone"));
        assertTrue(mp4.get(2), mp4.get(2).startsWith("1080p (Full HD), 30 frames per second, H.264, plays on every phone"));
        assertTrue(m.video.get("MP4").get(2).args.get(1).startsWith("bv*[height=1080][fps<=31][ext=mp4][vcodec^=avc1]+ba[ext=m4a]"));
        assertEquals("1080-30", m.video.get("MP4").get(2).key);
        assertTrue(m.video.get("MP4").get(1).args.get(1).startsWith("bv*[height=1080][fps>31][ext=mp4][vcodec^=avc1]+ba[ext=m4a]"));
        assertTrue(m.video.get("MOV").get(1).args.containsAll(Arrays.asList("--remux-video", "mov")));
        assertTrue(m.video.get("AVI").get(0).args.contains("avi"));
    }
}
