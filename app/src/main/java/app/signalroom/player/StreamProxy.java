package app.signalroom.player;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small HTTP relay on the phone. Receivers fetch streams through it when the provider needs
 * custom request headers or does not allow cross-origin requests from Cast receivers. HLS
 * playlists are rewritten so their segments and keys are relayed as well.
 */
final class StreamProxy implements Closeable {
    private static final int MAX_PLAYLIST_BYTES = 8 << 20;
    private static final int MAX_HEADER_LINE = 8192;
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("URI=\"([^\"]*)\"");
    private static final String DLNA_FEATURES =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

    private final ServerSocket server;
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "SamPlay relay");
        thread.setDaemon(true);
        return thread;
    });
    private final String token = randomHex(16);
    private final Map<String, String[]> profiles = new ConcurrentHashMap<>();
    private volatile boolean closed;

    StreamProxy() throws IOException {
        server = new ServerSocket(0, 50);
        Thread accept = new Thread(this::acceptLoop, "SamPlay relay listener");
        accept.setDaemon(true);
        accept.start();
    }

    int port() { return server.getLocalPort(); }

    /** Returns the relay address for a stream, reachable at {@code host} from the receiver. */
    String url(String host, CastMedia media) {
        String profile = Integer.toHexString((media.userAgent() + "\n" + media.referer()).hashCode());
        profiles.put(profile, new String[]{media.userAgent(), media.referer()});
        String authority = (host.contains(":") ? "[" + host + "]" : host) + ":" + port();
        return relayUrl(authority, profile, media.url());
    }

    private String relayUrl(String authority, String profile, String upstream) {
        return "http://" + authority + "/" + token + "/" + profile + "/" + hex(upstream) + "/" + fileName(upstream);
    }

    @Override public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // Already closed.
        }
        workers.shutdownNow();
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                workers.execute(() -> serve(socket));
            } catch (IOException | RuntimeException error) {
                if (closed) return;
            }
        }
    }

    private void serve(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String request = readLine(in);
            if (request == null || request.isEmpty()) return;
            Map<String, String> headers = new HashMap<>();
            for (String line; (line = readLine(in)) != null && !line.isEmpty(); ) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
            }
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
            String[] parts = request.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT);
            if (method.equals("OPTIONS")) {
                head(out, 204, "No Content", null, headers, -1);
                out.flush();
                return;
            }
            boolean headOnly = method.equals("HEAD");
            if (!headOnly && !method.equals("GET")) {
                head(out, 405, "Method Not Allowed", null, headers, 0);
                out.flush();
                return;
            }
            relay(parts[1], headers, headOnly, socket, out);
            out.flush();
        } catch (IOException | RuntimeException ignored) {
            // The receiver closed the connection or the provider failed; the receiver reports it.
        }
    }

    private void relay(String target, Map<String, String> request, boolean headOnly, Socket socket,
                       OutputStream out) throws IOException {
        int query = target.indexOf('?');
        if (query >= 0) target = target.substring(0, query);
        String[] path = target.split("/");
        String[] profile = path.length >= 4 && path[1].equals(token) ? profiles.get(path[2]) : null;
        String upstream = profile == null ? null : unhex(path[3]);
        if (upstream == null || !(upstream.startsWith("http://") || upstream.startsWith("https://"))) {
            head(out, 404, "Not Found", null, request, 0);
            return;
        }
        String range = request.get("range");
        HttpURLConnection connection = null;
        try {
            URL url = new URL(upstream);
            int code;
            for (int redirects = 0; ; redirects++) {
                connection = (HttpURLConnection) url.openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("User-Agent", Catalog.first(profile[0], "Signalroom/0.1"));
                if (!profile[1].isEmpty()) connection.setRequestProperty("Referer", profile[1]);
                if (range != null) connection.setRequestProperty("Range", range);
                connection.setRequestProperty("Accept-Encoding", "identity");
                code = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (code >= 300 && code < 400 && location != null && redirects < 5) {
                    connection.disconnect();
                    url = new URL(url, location);
                    continue;
                }
                break;
            }
            if (code >= 400) {
                head(out, code, "Upstream Error", null, request, 0);
                return;
            }
            String type = connection.getContentType() == null ? "" : connection.getContentType();
            InputStream body = new BufferedInputStream(connection.getInputStream(), 64 * 1024);
            String lowerType = type.toLowerCase(Locale.ROOT);
            String lowerPath = CastMedia.path(url.toString()).toLowerCase(Locale.ROOT);
            boolean playlist = lowerType.contains("mpegurl") || lowerPath.endsWith(".m3u8")
                    || lowerPath.endsWith(".m3u");
            if (!playlist && code == 200 && !lowerType.startsWith("video/") && !lowerType.startsWith("audio/")) {
                playlist = startsWithPlaylistTag(body);
            }
            if (playlist && code == 200 && range == null) {
                byte[] raw = readLimited(body);
                String host = request.containsKey("host") ? request.get("host")
                        : hostFor(socket.getLocalAddress()) + ":" + port();
                String profileId = path[2];
                String rewritten = rewritePlaylist(new String(raw, StandardCharsets.UTF_8), url.toURI(),
                        link -> relayUrl(host, profileId, link));
                byte[] bytes = rewritten.getBytes(StandardCharsets.UTF_8);
                head(out, 200, "OK", "application/vnd.apple.mpegurl", request, bytes.length);
                if (!headOnly) out.write(bytes);
                return;
            }
            Map<String, String> extra = new HashMap<>();
            for (String name : new String[]{"Content-Range", "Accept-Ranges"}) {
                String value = connection.getHeaderField(name);
                if (value != null) extra.put(name, value);
            }
            long length = connection.getContentLengthLong();
            String reason = code == 206 ? "Partial Content" : "OK";
            if (type.isEmpty()) type = CastMedia.mimeType(url.toString(), false);
            head(out, code, reason, type.isEmpty() ? "application/octet-stream" : type, request, length, extra);
            if (headOnly) return;
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = body.read(buffer)) != -1; ) {
                out.write(buffer, 0, read);
                if (body.available() == 0) out.flush();
            }
        } catch (java.net.URISyntaxException error) {
            head(out, 502, "Bad Gateway", null, request, 0);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void head(OutputStream out, int code, String reason, String type, Map<String, String> request,
                      long length) throws IOException {
        head(out, code, reason, type, request, length, null);
    }

    private void head(OutputStream out, int code, String reason, String type, Map<String, String> request,
                      long length, Map<String, String> extra) throws IOException {
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
        if (length >= 0) head.append("Content-Length: ").append(length).append("\r\n");
        if (extra != null) {
            for (Map.Entry<String, String> header : extra.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
        }
        head.append("Access-Control-Allow-Origin: *\r\n")
                .append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
                .append("Access-Control-Allow-Headers: Range, Content-Type, Accept, Origin\r\n")
                .append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
                .append("Cache-Control: no-cache\r\n")
                .append("transferMode.dlna.org: Streaming\r\n");
        if (request.containsKey("getcontentfeatures.dlna.org")) {
            head.append("contentFeatures.dlna.org: ").append(DLNA_FEATURES).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Points every media, key and variant link of an HLS playlist at {@code relay}. */
    static String rewritePlaylist(String body, URI base, Function<String, String> relay) {
        if (body.startsWith("\ufeff")) body = body.substring(1);
        String[] lines = body.split("\r?\n", -1);
        StringBuilder out = new StringBuilder(body.length() * 2);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) {
                Matcher attribute = URI_ATTRIBUTE.matcher(line);
                StringBuffer rewritten = new StringBuffer();
                while (attribute.find()) {
                    attribute.appendReplacement(rewritten,
                            Matcher.quoteReplacement("URI=\"" + relayed(attribute.group(1), base, relay) + "\""));
                }
                attribute.appendTail(rewritten);
                out.append(rewritten);
            } else if (!trimmed.isEmpty()) {
                out.append(relayed(trimmed, base, relay));
            } else {
                out.append(line);
            }
            if (i < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    private static String relayed(String link, URI base, Function<String, String> relay) {
        try {
            URI resolved = base.resolve(link.replace(" ", "%20"));
            String scheme = resolved.getScheme() == null ? "" : resolved.getScheme().toLowerCase(Locale.ROOT);
            return scheme.equals("http") || scheme.equals("https") ? relay.apply(resolved.toString()) : link;
        } catch (IllegalArgumentException error) {
            return link;
        }
    }

    private static boolean startsWithPlaylistTag(InputStream body) throws IOException {
        byte[] tag = "#EXTM3U".getBytes(StandardCharsets.US_ASCII);
        body.mark(16);
        byte[] start = new byte[10];
        int read = 0;
        for (int count; read < start.length && (count = body.read(start, read, start.length - read)) != -1; ) {
            read += count;
        }
        body.reset();
        int offset = read >= 3 && (start[0] & 0xff) == 0xef && (start[1] & 0xff) == 0xbb
                && (start[2] & 0xff) == 0xbf ? 3 : 0;
        if (read - offset < tag.length) return false;
        for (int i = 0; i < tag.length; i++) if (start[offset + i] != tag[i]) return false;
        return true;
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        for (int read; (read = in.read(buffer)) != -1; ) {
            bytes.write(buffer, 0, read);
            if (bytes.size() > MAX_PLAYLIST_BYTES) throw new IOException("Playlist is too large");
        }
        return bytes.toByteArray();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int value; (value = in.read()) != -1; ) {
            if (value == '\n') return line.toString("ISO-8859-1").replaceFirst("\r$", "");
            if (line.size() >= MAX_HEADER_LINE) throw new IOException("Header line is too long");
            line.write(value);
        }
        return line.size() == 0 ? null : line.toString("ISO-8859-1");
    }

    static String hostFor(InetAddress address) {
        String host = address.getHostAddress();
        int zone = host.indexOf('%');
        if (zone >= 0) host = host.substring(0, zone);
        return host.contains(":") ? "[" + host + "]" : host;
    }

    static String fileName(String upstream) {
        String path = CastMedia.path(upstream);
        String name = path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "");
        if (name.isEmpty()) name = "stream";
        return name.length() > 60 ? name.substring(name.length() - 60) : name;
    }

    static String hex(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    static String unhex(String value) {
        if (value.length() % 2 != 0) return null;
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(value.charAt(i * 2), 16);
            int low = Character.digit(value.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) return null;
            bytes[i] = (byte) (high << 4 | low);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String randomHex(int bytes) {
        byte[] random = new byte[bytes];
        new SecureRandom().nextBytes(random);
        StringBuilder out = new StringBuilder();
        for (byte b : random) out.append(String.format(Locale.US, "%02x", b));
        return out.toString();
    }
}
