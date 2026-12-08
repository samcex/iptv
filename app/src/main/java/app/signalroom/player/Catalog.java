package app.signalroom.player;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Catalog {
    private static final Pattern ATTRIBUTE = Pattern.compile("([\\w-]+)=(?:\"([^\"]*)\"|'([^']*)'|([^\\s,]+))");
    private static final Pattern VOD_PATH = Pattern.compile("^/(?:[^/]+/)*(movie|series)/[^/]+/[^/]+/[^/]+$", Pattern.CASE_INSENSITIVE);

    private static final Pattern ACCOUT_TYPO = Pattern.compile("\\bAccout\\b");

    enum Kind {
        LIVE("Live TV"), MOVIE("Movies"), SERIES("Series"), EPISODE("Episodes");

        final String label;
        Kind(String label) { this.label = label; }
    }

    enum Sort { PLAYLIST, ASCENDING, DESCENDING }

    record Entry(String id, String title, String group, Kind kind, String url, int number,
                 String userAgent, String referer, String seriesId, boolean hls, String artwork, int season) {
        Entry(String id, String title, String group, Kind kind, String url, int number,
              String userAgent, String referer, String seriesId, boolean hls) {
            this(id, title, group, kind, url, number, userAgent, referer, seriesId, hls, "", 0);
        }
    }

    interface EntrySink {
        void add(Entry entry) throws IOException;
    }

    // A direct HLS link represents the manifest itself, even if it has already listed segments.
    static Entry parseM3u(Reader reader, URI base, EntrySink entries) throws IOException {
        BufferedReader lines = new BufferedReader(reader, 64 * 1024);
        Matcher attributes = ATTRIBUTE.matcher("");
        Matcher vodPath = VOD_PATH.matcher("");
        MessageDigest entryDigest;
        try {
            entryDigest = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
        String title = "", taggedName = "", taggedGroup = "", extendedGroup = "", agent = "", referer = "", artwork = "";
        int liveNumber = 0;
        long count = 0;
        for (String line; (line = lines.readLine()) != null;) {
            line = line.trim();
            if (line.startsWith("\uFEFF")) line = line.substring(1).trim();
            if (line.regionMatches(true, 0, "#EXT-X-", 0, 7)) {
                if (base == null) throw new IOException("Enter the link to this HLS stream.");
                return new Entry(id(base.toString()), "Live stream", "Uncategorized", Kind.LIVE,
                        base.toString(), 1, "", "", "", true);
            }
            if (line.regionMatches(true, 0, "#EXTINF:", 0, 8)) {
                taggedName = taggedGroup = extendedGroup = "";
                agent = artwork = "";
                referer = "";
                int delimiter = titleDelimiter(line);
                title = delimiter < 0 ? "" : line.substring(delimiter + 1).trim();
                attributes.reset(line).region(8, delimiter < 0 ? line.length() : delimiter);
                while (attributes.find()) {
                    String key = attributes.group(1);
                    boolean isGroup = "group-title".equalsIgnoreCase(key);
                    boolean isLogo = "tvg-logo".equalsIgnoreCase(key);
                    if (!isGroup && !isLogo && !"tvg-name".equalsIgnoreCase(key)) continue;
                    for (int slot = 2; slot <= 4; slot++) {
                        String value = attributes.group(slot);
                        if (value == null) continue;
                        if (isGroup) taggedGroup = value.trim();
                        else if (isLogo) artwork = value.trim();
                        else taggedName = value.trim();
                        break;
                    }
                }
            } else if (line.regionMatches(true, 0, "#EXTGRP:", 0, 8)) {
                extendedGroup = line.substring(8).trim();
            } else if (line.regionMatches(true, 0, "#EXTVLCOPT:http-user-agent=", 0, 27)) {
                agent = line.substring(27).trim();
            } else if (line.regionMatches(true, 0, "#EXTVLCOPT:http-referrer=", 0, 25)
                    || line.regionMatches(true, 0, "#EXTVLCOPT:http-referer=", 0, 24)) {
                referer = line.substring(line.indexOf('=') + 1).trim();
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                URI stream = resolve(base, line);
                if (stream != null) {
                    Kind kind = kindFor(stream, vodPath);
                    String group = !taggedGroup.isEmpty() ? taggedGroup
                            : extendedGroup.isEmpty() ? "Uncategorized" : extendedGroup;
                    count++;
                    String name = !title.isEmpty() ? title : taggedName.isEmpty() ? "Channel " + count : taggedName;
                    int number = kind == Kind.LIVE ? ++liveNumber : 0;
                    String url = stream.toString();
                    String entryKey = kind + "\n" + url + "\n" + name + "\n" + group;
                    entries.add(new Entry(entryId(entryDigest, entryKey), name,
                            group, kind, url, number, agent, referer, "", false, imageUrl(base, artwork), 0));
                }
                title = taggedGroup = taggedName = extendedGroup = agent = referer = artwork = "";
            }
        }
        if (count == 0) throw new IOException("This playlist has no playable HTTP or HTTPS entries.");
        return null;
    }

    static String imageUrl(URI base, String address) {
        if (address.isEmpty()) return "";
        URI image = resolve(base, address);
        return image == null || image.getRawUserInfo() != null ? "" : image.toString();
    }

    static URI resolve(URI base, String address) {
        try {
            URI uri = new URI(address.indexOf(' ') < 0 ? address : address.replace(" ", "%20"));
            if (base != null && !uri.isAbsolute()) uri = base.resolve(uri);
            if (uri.getHost() != null && ("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))) {
                return uri;
            }
        } catch (URISyntaxException | IllegalArgumentException ignored) {
        }
        return null;
    }

    static String id(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String entryId(MessageDigest digest, String value) {
        byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
        // Keep the version-3 UUID format used by existing favorites.
        bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x30);
        bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80);
        long high = 0, low = 0;
        for (int i = 0; i < 8; i++) {
            high = (high << 8) | (bytes[i] & 0xffL);
            low = (low << 8) | (bytes[i + 8] & 0xffL);
        }
        return new UUID(high, low).toString();
    }

    static String displayLabel(String label) {
        return label.contains("Accout") ? ACCOUT_TYPO.matcher(label).replaceAll("Account") : label;
    }

    static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private static Kind kindFor(URI uri, Matcher vod) {
        String path = uri.getPath().toLowerCase(Locale.ROOT);
        if (path.indexOf('/', 1) >= 0 && vod.reset(path).matches()) {
            return "series".equals(vod.group(1)) ? Kind.SERIES : Kind.MOVIE;
        }
        if (path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm")) {
            return Kind.MOVIE;
        }
        return Kind.LIVE;
    }

    private static int titleDelimiter(String line) {
        char quote = 0;
        for (int i = 8; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"' || ch == '\'') {
                if (quote == ch) quote = 0;
                else if (quote == 0) quote = ch;
            }
            if (ch == ',' && quote == 0) return i;
        }
        return -1;
    }
}
