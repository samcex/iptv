package app.signalroom.player;

import org.junit.Test;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CatalogTest {
    @Test public void correctsAccoutAsAStandaloneWordInDisplayedLabels() {
        assertEquals("Account Information", Catalog.displayLabel("Accout Information"));
        assertEquals("AccoutTV", Catalog.displayLabel("AccoutTV"));
        assertEquals("Account Information", Catalog.displayLabel("Account Information"));
    }

    @Test public void handlesRelativeUrlsQuotedGroupsAndHeaders() throws IOException {
        String playlist = "\ufeff#EXTM3U\r\n"
                + "#EXTINF:-1 group-title=\"News, Local\" tvg-name=\"Fallback\" tvg-logo=\"art/metro.jpg\",Metro, Live\r\n"
                + "#EXTVLCOPT:http-user-agent=Example Player\n"
                + "#EXTVLCOPT:http-referrer=https://example.test/\n"
                + "segments/stream.m3u8\r\n"
                + "#EXTINF:-1,Film\nhttps://example.test/movie/account/pass/42.mp4\n"
                + "#EXTINF:-1,Second\nhttps://example.test/live.ts\n";
        List<Catalog.Entry> entries = new ArrayList<>();
        org.junit.Assert.assertNull(Catalog.parseM3u(new StringReader(playlist),
                URI.create("https://example.test/list/main.m3u"), entries::add));
        assertEquals(3, entries.size());
        assertEquals("News, Local", entries.get(0).group());
        assertEquals("Metro, Live", entries.get(0).title());
        assertEquals("https://example.test/list/segments/stream.m3u8", entries.get(0).url());
        assertEquals(Catalog.id("LIVE\nhttps://example.test/list/segments/stream.m3u8\nMetro, Live\nNews, Local"),
                entries.get(0).id());
        assertEquals("Example Player", entries.get(0).userAgent());
        assertEquals("https://example.test/list/art/metro.jpg", entries.get(0).artwork());
        assertEquals("", entries.get(1).artwork());
        assertEquals("https://example.test/", entries.get(0).referer());
        assertEquals(Catalog.Kind.MOVIE, entries.get(1).kind());
        assertEquals(2, entries.get(2).number());
        assertEquals("", entries.get(2).referer());
    }

    @Test public void keepsHlsManifestAsOneStream() throws IOException {
        URI url = URI.create("https://example.test/video/master.m3u8");
        String manifest = "#EXTM3U\n#EXTINF:5,First segment\nfirst.ts\n#EXT-X-TARGETDURATION:5\n";
        List<Catalog.Entry> entries = new ArrayList<>();
        Catalog.Entry stream = Catalog.parseM3u(new StringReader(manifest), url, entries::add);
        assertEquals(1, entries.size());
        assertEquals(url.toString(), stream.url());
        assertTrue(stream.hls());
    }

    @Test(expected = IOException.class) public void rejectsUnusablePlaylist() throws IOException {
        Catalog.parseM3u(new StringReader("#EXTM3U\nfile:///secret\n"), null, entry -> {});
    }

    @Test public void validatesXtreamAndRetainsPortAndBasePath() throws IOException {
        PlaylistClient.Source source = PlaylistClient.Source.create("", "https://example.test:8443/provider/player_api.php/",
                " username ", "my password", true);
        assertEquals("https://example.test:8443/provider", source.address());
        assertEquals("username", source.username());
        assertEquals("my password", source.password());
        assertEquals("https://example.test/live/u/p/10.ts",
                PlaylistClient.liveTransportStream("https://example.test/live/u/p/10.m3u8"));
    }

    @Test public void streamsM3uPastPreviousSizeAndTitleLimits() throws IOException {
        int channelCount = 300_000;
        String metadata = "#EXTINF:-1 group-title=\"News\" tvg-logo=\"https://example.test/"
                + "a".repeat(70) + ".png\",Channel ";
        Path playlist = Files.createTempFile("signalroom-large", ".m3u");
        try {
            try (BufferedWriter body = Files.newBufferedWriter(playlist, StandardCharsets.UTF_8)) {
                body.write("#EXTM3U\n");
                for (int index = 1; index <= channelCount; index++) {
                    body.write(metadata);
                    body.write(index + "\nstreams/" + index + ".m3u8\n");
                }
            }
            assertTrue(Files.size(playlist) > 32 * 1024 * 1024);
            int[] total = {0};
            Catalog.Entry[] tail = {null};
            PlaylistClient.readM3u(Files.newInputStream(playlist),
                    URI.create("https://example.test/lineup.m3u"), entry -> {
                        total[0]++;
                        tail[0] = entry;
                    });
            assertEquals(channelCount, total[0]);
            Catalog.Entry last = tail[0];
            assertEquals(channelCount, last.number());
            assertEquals("Channel " + channelCount, last.title());
            assertEquals("https://example.test/streams/" + channelCount + ".m3u8", last.url());
        } finally {
            Files.deleteIfExists(playlist);
        }
    }
}
