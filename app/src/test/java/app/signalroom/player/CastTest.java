package app.signalroom.player;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CastTest {
    private static Catalog.Entry entry(Catalog.Kind kind, String url, boolean hls, String referer) {
        return new Catalog.Entry("id", "News HD", "News", kind, url, 7, "", referer, "", hls,
                "https://img.example/logo.png", 0);
    }

    @Test public void choosesTheBestXtreamLiveFormatForEachProtocol() {
        Catalog.Entry live = entry(Catalog.Kind.LIVE, "http://tv.example/live/u/p/42.m3u8", false, "");
        CastMedia dlna = CastMedia.from(live, true, CastTarget.Protocol.DLNA);
        assertEquals("http://tv.example/live/u/p/42.ts", dlna.url());
        assertEquals("video/mp2t", dlna.mimeType());
        assertTrue(dlna.live());

        CastMedia cast = CastMedia.from(live, true, CastTarget.Protocol.GOOGLE_CAST);
        assertEquals("http://tv.example/live/u/p/42.m3u8", cast.url());
        assertEquals(CastMedia.HLS, cast.mimeType());
        assertEquals("Channel 7  ·  News", cast.subtitle());

        Catalog.Entry ts = entry(Catalog.Kind.LIVE, "http://tv.example/live/u/p/42.ts?token=1", false, "");
        assertEquals("http://tv.example/live/u/p/42.m3u8?token=1",
                CastMedia.from(ts, true, CastTarget.Protocol.AIRPLAY).url());
    }

    @Test public void guessesMediaTypesAndRelayNeeds() {
        assertEquals("video/mp4", CastMedia.mimeType("http://x/movie/1.mp4?t=2", false));
        assertEquals("video/x-matroska", CastMedia.mimeType("http://x/movie/1.MKV", false));
        assertEquals(CastMedia.HLS, CastMedia.mimeType("http://x/play.php", true));
        assertEquals("", CastMedia.mimeType("http://x/play.php", false));
        Catalog.Entry movie = entry(Catalog.Kind.MOVIE, "http://x/play.php?id=3", false, "");
        assertEquals("video/mp4", CastMedia.from(movie, false, CastTarget.Protocol.DLNA).mimeType());
        assertFalse(CastMedia.from(movie, false, CastTarget.Protocol.DLNA).needsRelay());
        Catalog.Entry guarded = entry(Catalog.Kind.MOVIE, "http://x/1.mp4", false, "https://site.example/");
        assertTrue(CastMedia.from(guarded, false, CastTarget.Protocol.GOOGLE_CAST).needsRelay());
    }

    @Test public void rewritesEveryPlaylistLinkThroughTheRelay() {
        String playlist = "#EXTM3U\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"keys/k1.bin\",IV=0x1\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"https://cdn.example/audio.m3u8\"\n"
                + "#EXTINF:6.0,\n"
                + "seg 1.ts\n"
                + "\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1\n"
                + "/abs/variant.m3u8\n"
                + "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://fairplay\"";
        String rewritten = StreamProxy.rewritePlaylist(playlist, URI.create("http://tv.example/live/index.m3u8"),
                link -> "R(" + link + ")");
        assertEquals("#EXTM3U\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"R(http://tv.example/live/keys/k1.bin)\",IV=0x1\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"R(https://cdn.example/audio.m3u8)\"\n"
                + "#EXTINF:6.0,\n"
                + "R(http://tv.example/live/seg%201.ts)\n"
                + "\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1\n"
                + "R(http://tv.example/abs/variant.m3u8)\n"
                + "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://fairplay\"", rewritten);
    }

    @Test public void encodesRelayPaths() {
        String url = "http://tv.example/live/ü?x=1&y=2";
        assertEquals(url, StreamProxy.unhex(StreamProxy.hex(url)));
        assertNull(StreamProxy.unhex("zz"));
        assertEquals("42.m3u8", StreamProxy.fileName("http://tv.example/live/42.m3u8?token=1"));
        assertEquals("stream", StreamProxy.fileName("http://tv.example/"));
    }

    @Test public void relaysPlaylistsAndSegmentsWithProviderHeaders() throws Exception {
        ServerSocket upstream = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        Thread server = new Thread(() -> {
            while (!upstream.isClosed()) {
                try (Socket socket = upstream.accept()) {
                    answer(socket);
                } catch (IOException ignored) {
                    // Test server stopped.
                }
            }
        });
        server.setDaemon(true);
        server.start();
        String base = "http://127.0.0.1:" + upstream.getLocalPort();
        try (StreamProxy proxy = new StreamProxy()) {
            CastMedia media = new CastMedia(base + "/live/index.m3u8", "News", "", "", CastMedia.HLS,
                    true, true, "Box/2", "https://site.example/");
            String relayUrl = proxy.url("127.0.0.1", media);
            assertTrue(relayUrl.endsWith("/index.m3u8"));

            HttpURLConnection playlist = (HttpURLConnection) new URL(relayUrl).openConnection();
            assertEquals(200, playlist.getResponseCode());
            assertEquals("*", playlist.getHeaderField("Access-Control-Allow-Origin"));
            String body = read(playlist.getInputStream());
            String segmentLine = body.split("\n")[2];
            assertTrue(segmentLine, segmentLine.startsWith("http://127.0.0.1:" + proxy.port() + "/"));
            assertTrue(segmentLine.endsWith("/chunk.ts"));

            HttpURLConnection segment = (HttpURLConnection) new URL(segmentLine).openConnection();
            assertEquals(200, segment.getResponseCode());
            assertEquals("video/mp2t", segment.getContentType());
            assertEquals("SEGMENT", read(segment.getInputStream()));

            CastMedia moved = new CastMedia(base + "/moved", "Moved", "", "", "video/mp2t",
                    false, false, "", "");
            HttpURLConnection redirect = (HttpURLConnection) new URL(proxy.url("127.0.0.1", moved)).openConnection();
            assertEquals("SEGMENT", read(redirect.getInputStream()));

            HttpURLConnection forged = (HttpURLConnection) new URL("http://127.0.0.1:" + proxy.port()
                    + "/wrongtoken/0/" + StreamProxy.hex(base + "/live/chunk.ts") + "/x.ts").openConnection();
            assertEquals(404, forged.getResponseCode());
        } finally {
            upstream.close();
        }
    }

    @Test public void parsesRendererDescriptions() throws Exception {
        String xml = "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
                + "<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
                + "<friendlyName>[TV] Living Room</friendlyName><manufacturer>Samsung</manufacturer>"
                + "<modelName>QE55Q80</modelName><UDN>uuid:abc</UDN><serviceList>"
                + "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>"
                + "<controlURL>/upnp/control/RenderingControl1</controlURL></service>"
                + "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                + "<controlURL>upnp/control/AVTransport1</controlURL></service>"
                + "</serviceList></device></root>";
        Dlna.Renderer renderer = Dlna.parseDescription(xml, URI.create("http://192.168.1.20:9197/dmr"));
        assertNotNull(renderer);
        assertEquals("[TV] Living Room", renderer.name());
        assertEquals("Samsung QE55Q80", renderer.model());
        assertEquals("uuid:abc", renderer.id());
        assertEquals("http://192.168.1.20:9197/upnp/control/AVTransport1", renderer.avTransport().toString());
        assertEquals("http://192.168.1.20:9197/upnp/control/RenderingControl1", renderer.rendering().toString());
        assertNull(Dlna.parseDescription("<root><device><friendlyName>Hub</friendlyName></device></root>",
                URI.create("http://192.168.1.2/")));
    }

    @Test public void buildsSoapRequestsAndReadsReplies() {
        CastMedia media = new CastMedia("http://tv.example/a.ts?x=1&y=2", "Tom & Jerry", "", "",
                "video/mp2t", true, false, "", "");
        String didl = Dlna.didl(media, media.url());
        assertTrue(didl.contains("<dc:title>Tom &amp; Jerry</dc:title>"));
        assertTrue(didl.contains("http-get:*:video/mp2t:DLNA.ORG_OP=00"));
        assertTrue(didl.contains(">http://tv.example/a.ts?x=1&amp;y=2</res>"));

        java.util.Map<String, String> arguments = new java.util.LinkedHashMap<>();
        arguments.put("InstanceID", "0");
        arguments.put("CurrentURIMetaData", didl);
        String envelope = Dlna.envelope("urn:schemas-upnp-org:service:AVTransport:1", "SetAVTransportURI", arguments);
        assertTrue(envelope.contains("<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"));
        assertTrue(envelope.contains("<CurrentURIMetaData>&lt;DIDL-Lite"));

        String reply = "<s:Envelope><s:Body><u:GetPositionInfoResponse><Track>1</Track>"
                + "<TrackDuration>01:02:03</TrackDuration><RelTime>0:00:09.500</RelTime>"
                + "</u:GetPositionInfoResponse></s:Body></s:Envelope>";
        assertEquals(3723000, Dlna.parseClock(Dlna.value(reply, "TrackDuration")));
        assertEquals(9500, Dlna.parseClock(Dlna.value(reply, "RelTime")));
        assertEquals(0, Dlna.parseClock("NOT_IMPLEMENTED"));
        assertEquals("01:02:03", Dlna.clock(3723000));
        assertEquals("http://192.168.1.20:9197/dmr",
                Dlna.parseSsdp("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20:9197/dmr\r\n\r\n").get("location"));
    }

    @Test public void readsAirPlayCapabilitiesAndStatus() {
        assertTrue(AirPlay.supportsVideo("0x5A7FFFF7,0x1E"));
        assertFalse(AirPlay.supportsVideo("0x4A7FCA00,0xBC354BD0"));
        assertTrue(AirPlay.supportsVideo(""));
        String plist = "<plist><dict><key>duration</key><real>5400.5</real>"
                + "<key>position</key><real>12.25</real><key>rate</key><real>1</real>"
                + "<key>readyToPlay</key><true/></dict></plist>";
        assertEquals(5400.5, AirPlay.plistNumber(plist, "duration"), 0.001);
        assertEquals(12.25, AirPlay.plistNumber(plist, "position"), 0.001);
        assertEquals(-1, AirPlay.plistNumber(plist, "missing"), 0.001);
        assertTrue(AirPlay.plistTrue(plist, "readyToPlay"));
        assertEquals("Content-Location: http://x/a.m3u8\nStart-Position: 0.000000\n",
                AirPlay.playRequest("http://x/a.m3u8"));
    }

    /** A minimal provider: a playlist that needs headers, a segment and a redirect. */
    private static void answer(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        String[] request = line(in).split(" ");
        Map<String, String> headers = new HashMap<>();
        for (String header; !(header = line(in)).isEmpty(); ) {
            int colon = header.indexOf(':');
            headers.put(header.substring(0, colon).trim().toLowerCase(), header.substring(colon + 1).trim());
        }
        OutputStream out = socket.getOutputStream();
        String path = request[1];
        String status, type = "text/plain", extra = "";
        byte[] body = new byte[0];
        if (path.equals("/live/index.m3u8")) {
            boolean allowed = "https://site.example/".equals(headers.get("referer"))
                    && "Box/2".equals(headers.get("user-agent"));
            status = allowed ? "200 OK" : "403 Forbidden";
            type = "application/vnd.apple.mpegurl";
            if (allowed) body = "#EXTM3U\n#EXTINF:4,\nchunk.ts\n".getBytes(StandardCharsets.UTF_8);
        } else if (path.equals("/live/chunk.ts")) {
            status = "200 OK";
            type = "video/mp2t";
            body = "SEGMENT".getBytes(StandardCharsets.US_ASCII);
        } else if (path.equals("/moved")) {
            status = "302 Found";
            extra = "Location: /live/chunk.ts\r\n";
        } else {
            status = "404 Not Found";
        }
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\n" + extra + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int value; (value = in.read()) != -1 && value != '\n'; ) if (value != '\r') line.append((char) value);
        return line.toString();
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read; (read = stream.read(buffer)) != -1; ) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }
}
