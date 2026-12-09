package app.signalroom.player;

import java.net.URI;
import java.util.Locale;

/** The stream details sent to a receiver, adjusted for what each casting protocol plays best. */
record CastMedia(String url, String title, String subtitle, String artwork, String mimeType,
                 boolean live, boolean hls, String userAgent, String referer) {
    static final String HLS = "application/x-mpegURL";

    static CastMedia from(Catalog.Entry entry, boolean xtream, CastTarget.Protocol protocol) {
        boolean live = entry.kind() == Catalog.Kind.LIVE;
        String url = entry.url();
        boolean hls = entry.hls();
        if (xtream && live) {
            // Xtream live channels are available as HLS and MPEG-TS. Smart TVs over DLNA handle
            // transport streams far more reliably, while Cast and AirPlay receivers need HLS.
            if (protocol == CastTarget.Protocol.DLNA) {
                url = PlaylistClient.liveTransportStream(url);
                hls = false;
            } else {
                url = hlsVariant(url);
                hls = true;
            }
        }
        String mime = mimeType(url, hls);
        if (mime.equals(HLS)) hls = true;
        if (mime.isEmpty()) mime = live ? (protocol == CastTarget.Protocol.DLNA ? "video/mp2t" : HLS) : "video/mp4";
        String subtitle = live && entry.number() > 0
                ? "Channel " + entry.number() + "  ·  " + Catalog.displayLabel(entry.group())
                : Catalog.displayLabel(entry.group());
        return new CastMedia(url, Catalog.displayLabel(entry.title()), subtitle, entry.artwork(), mime,
                live, hls, entry.userAgent(), entry.referer());
    }

    /** Streams with custom request headers can only reach the receiver through the phone relay. */
    boolean needsRelay() {
        return !userAgent.isEmpty() || !referer.isEmpty();
    }

    static String hlsVariant(String url) {
        String path = path(url);
        if (!path.endsWith(".ts")) return url;
        int end = url.indexOf(path) + path.length();
        return url.substring(0, end - 3) + ".m3u8" + url.substring(end);
    }

    static String mimeType(String url, boolean hls) {
        if (hls) return HLS;
        String path = path(url).toLowerCase(Locale.ROOT);
        if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return HLS;
        if (path.endsWith(".mpd")) return "application/dash+xml";
        if (path.endsWith(".mp4") || path.endsWith(".m4v")) return "video/mp4";
        if (path.endsWith(".mkv")) return "video/x-matroska";
        if (path.endsWith(".webm")) return "video/webm";
        if (path.endsWith(".avi")) return "video/x-msvideo";
        if (path.endsWith(".mov")) return "video/quicktime";
        if (path.endsWith(".ts") || path.endsWith(".mts")) return "video/mp2t";
        if (path.endsWith(".mp3")) return "audio/mpeg";
        if (path.endsWith(".aac")) return "audio/aac";
        return "";
    }

    static String path(String url) {
        try {
            String path = new URI(url).getRawPath();
            if (path != null) return path;
        } catch (Exception ignored) {
            // Fall back to trimming the query below.
        }
        int cut = url.length();
        for (char marker : new char[]{'?', '#'}) {
            int at = url.indexOf(marker);
            if (at >= 0) cut = Math.min(cut, at);
        }
        return url.substring(0, cut);
    }
}
