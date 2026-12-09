package app.signalroom.player;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** UPnP/DLNA media renderer discovery (SSDP) and AVTransport control for smart TVs. */
final class Dlna {
    private static final String SSDP_ADDRESS = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String[] SEARCH_TARGETS = {
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1"};

    private Dlna() {}

    record Renderer(String id, String name, String model, String avTransportType, URI avTransport,
                    String renderingType, URI rendering) {}

    /** Searches the local network for renderers until {@link #stop()} is called. */
    static final class Discovery {
        private final Context app;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Map<String, Renderer> found = new ConcurrentHashMap<>();
        private final Set<String> fetching = ConcurrentHashMap.newKeySet();
        private ExecutorService descriptions;
        private volatile Consumer<List<CastTarget>> listener;
        private volatile boolean running;
        private Thread searcher;

        Discovery(Context app) { this.app = app.getApplicationContext(); }

        void start(Consumer<List<CastTarget>> listener) {
            this.listener = listener;
            publish();
            if (running) return;
            running = true;
            descriptions = Executors.newFixedThreadPool(3);
            searcher = new Thread(this::search, "SamPlay DLNA discovery");
            searcher.setDaemon(true);
            searcher.start();
        }

        void stop() {
            running = false;
            listener = null;
            if (searcher != null) searcher.interrupt();
            searcher = null;
            if (descriptions != null) descriptions.shutdownNow();
            descriptions = null;
        }

        private void search() {
            WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("SamPlay DLNA");
            if (lock != null) {
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setSoTimeout(1000);
                InetAddress group = InetAddress.getByName(SSDP_ADDRESS);
                byte[] buffer = new byte[4096];
                long nextSearch = 0;
                while (running) {
                    long now = System.currentTimeMillis();
                    if (now >= nextSearch) {
                        for (String target : SEARCH_TARGETS) {
                            byte[] request = searchRequest(target).getBytes(StandardCharsets.US_ASCII);
                            socket.send(new DatagramPacket(request, request.length, group, SSDP_PORT));
                        }
                        nextSearch = now + 6000;
                    }
                    try {
                        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                        socket.receive(packet);
                        Map<String, String> headers = parseSsdp(new String(packet.getData(), 0,
                                packet.getLength(), StandardCharsets.ISO_8859_1));
                        String location = headers.get("location");
                        if (location != null && !found.containsKey(location) && fetching.add(location)) {
                            ExecutorService pool = descriptions;
                            if (pool != null) pool.execute(() -> describe(location));
                        }
                    } catch (SocketTimeoutException ignored) {
                        // Keep searching.
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // Discovery stops quietly when the network is unavailable.
            } finally {
                if (lock != null) lock.release();
            }
        }

        private void describe(String location) {
            try {
                URI uri = new URI(location);
                Renderer renderer = parseDescription(fetch(uri), uri);
                if (renderer != null) {
                    // A TV often answers several searches; keep one entry per device.
                    found.values().removeIf(existing -> existing.id().equals(renderer.id()));
                    found.put(location, renderer);
                    publish();
                }
            } catch (Exception ignored) {
                // Not a usable renderer.
            } finally {
                fetching.remove(location);
            }
        }

        private void publish() {
            List<CastTarget> targets = new ArrayList<>();
            for (Renderer renderer : found.values()) {
                targets.add(new CastTarget("dlna:" + renderer.id(), renderer.name(), CastTarget.Protocol.DLNA,
                        renderer.avTransport().getHost(), renderer.model(), renderer));
            }
            main.post(() -> {
                Consumer<List<CastTarget>> current = listener;
                if (current != null) current.accept(targets);
            });
        }
    }

    static String searchRequest(String target) {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: " + SSDP_ADDRESS + ":" + SSDP_PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: " + target + "\r\n"
                + "USER-AGENT: Android UPnP/1.1 SamPlay/1.0\r\n\r\n";
    }

    static Map<String, String> parseSsdp(String message) {
        Map<String, String> headers = new HashMap<>();
        for (String line : message.split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    line.substring(colon + 1).trim());
        }
        return headers;
    }

    /** Reads a UPnP device description and returns the device that offers AVTransport. */
    static Renderer parseDescription(String xml, URI location) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setExpandEntityReferences(false);
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
            // Not every parser supports this feature; Android's parser never loads external entities.
        }
        String clean = xml.trim();
        if (clean.startsWith("\ufeff")) clean = clean.substring(1);
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document = builder.parse(new ByteArrayInputStream(clean.getBytes(StandardCharsets.UTF_8)));
        String urlBase = text(first(document.getDocumentElement(), "URLBase"));
        URI base = urlBase.isEmpty() ? location : new URI(urlBase);
        NodeList devices = document.getElementsByTagName("device");
        for (int i = 0; i < devices.getLength(); i++) {
            Element device = (Element) devices.item(i);
            Element services = child(device, "serviceList");
            if (services == null) continue;
            String transportType = null, renderingType = null;
            URI transport = null, rendering = null;
            for (Node node = services.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element) || !localName(node).equals("service")) continue;
                Element service = (Element) node;
                String type = text(child(service, "serviceType"));
                String control = text(child(service, "controlURL"));
                if (control.isEmpty()) continue;
                if (type.contains(":service:AVTransport:")) {
                    transportType = type;
                    transport = base.resolve(control);
                } else if (type.contains(":service:RenderingControl:")) {
                    renderingType = type;
                    rendering = base.resolve(control);
                }
            }
            if (transport == null) continue;
            String name = text(child(device, "friendlyName"));
            String udn = text(child(device, "UDN"));
            String model = text(child(device, "modelName"));
            String manufacturer = text(child(device, "manufacturer"));
            if (!manufacturer.isEmpty() && !model.toLowerCase(Locale.ROOT).contains(manufacturer.toLowerCase(Locale.ROOT))) {
                model = (manufacturer + " " + model).trim();
            }
            return new Renderer(udn.isEmpty() ? location.toString() : udn,
                    name.isEmpty() ? location.getHost() : name, model, transportType, transport,
                    renderingType == null ? "" : renderingType, rendering);
        }
        return null;
    }

    private static Element first(Element root, String name) {
        NodeList nodes = root.getElementsByTagName(name);
        return nodes.getLength() == 0 ? null : (Element) nodes.item(0);
    }

    private static Element child(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && localName(node).equals(name)) return (Element) node;
        }
        return null;
    }

    private static String localName(Node node) {
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static String text(Element element) {
        return element == null ? "" : element.getTextContent().trim();
    }

    static String fetch(URI uri) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(5000);
        try (InputStream in = connection.getInputStream()) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = in.read(buffer)) != -1; ) {
            out.write(buffer, 0, read);
            if (out.size() > 1 << 20) throw new IOException("Response is too large");
        }
        return out.toByteArray();
    }

    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&apos;"); break;
                default: out.append(c);
            }
        }
        return out.toString();
    }

    static String unescape(String value) {
        return value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    /** DIDL-Lite metadata describing the stream; many TVs refuse a URI without it. */
    static String didl(CastMedia media, String url) {
        String features = media.live()
                ? "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
                : "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
        String type = media.mimeType().startsWith("audio/") ? "object.item.audioItem" : "object.item.videoItem";
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + escape(media.title()) + "</dc:title>"
                + "<upnp:class>" + type + "</upnp:class>"
                + (media.artwork().startsWith("http")
                        ? "<upnp:albumArtURI>" + escape(media.artwork()) + "</upnp:albumArtURI>" : "")
                + "<res protocolInfo=\"http-get:*:" + escape(media.mimeType()) + ":" + features + "\">"
                + escape(url) + "</res></item></DIDL-Lite>";
    }

    static String envelope(String serviceType, String action, Map<String, String> arguments) {
        StringBuilder body = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                .append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
                .append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
                .append("<u:").append(action).append(" xmlns:u=\"").append(serviceType).append("\">");
        for (Map.Entry<String, String> argument : arguments.entrySet()) {
            body.append('<').append(argument.getKey()).append('>').append(escape(argument.getValue()))
                    .append("</").append(argument.getKey()).append('>');
        }
        return body.append("</u:").append(action).append("></s:Body></s:Envelope>").toString();
    }

    /** Returns the text of the first element with this local name, or an empty string. */
    static String value(String xml, String name) {
        Matcher matcher = Pattern.compile("<(?:[A-Za-z0-9_]+:)?" + Pattern.quote(name)
                + "(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_]+:)?" + Pattern.quote(name) + ">", Pattern.DOTALL).matcher(xml);
        return matcher.find() ? unescape(matcher.group(1).trim()) : "";
    }

    static String clock(long ms) {
        long seconds = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    static long parseClock(String value) {
        String[] parts = value.trim().split(":");
        if (parts.length != 3) return 0;
        try {
            return Math.round((Long.parseLong(parts[0]) * 3600 + Long.parseLong(parts[1]) * 60
                    + Double.parseDouble(parts[2])) * 1000);
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    static String soap(URI control, String serviceType, String action, Map<String, String> arguments)
            throws IOException {
        byte[] body = envelope(serviceType, action, arguments).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) control.toURL().openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setDoOutput(true);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            connection.setRequestProperty("SOAPACTION", "\"" + serviceType + "#" + action + "\"");
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String response = stream == null ? "" : new String(readAll(stream), StandardCharsets.UTF_8);
            if (code != 200) {
                String reason = value(response, "errorDescription");
                throw new IOException(reason.isEmpty() ? action + " failed (" + code + ")" : reason);
            }
            return response;
        } finally {
            connection.disconnect();
        }
    }

    static final class Remote extends CastRemote {
        private final Renderer renderer;
        private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "SamPlay DLNA control");
            thread.setDaemon(true);
            return thread;
        });
        private volatile int generation;
        private long loadedAt, pendingSeek;
        private boolean started;
        private int failures, volume = -1;

        Remote(CastTarget target) {
            super(target);
            renderer = (Renderer) target.handle();
        }

        @Override void connect() {
            publish(State.CONNECTING, 0, 0);
            io.scheduleWithFixedDelay(this::poll, 1500, 1000, TimeUnit.MILLISECONDS);
        }

        private String transport(String action, Map<String, String> extra) throws IOException {
            Map<String, String> arguments = new LinkedHashMap<>();
            arguments.put("InstanceID", "0");
            arguments.putAll(extra);
            return soap(renderer.avTransport(), renderer.avTransportType(), action, arguments);
        }

        private String transport(String action) throws IOException {
            return transport(action, new LinkedHashMap<>());
        }

        @Override void load(CastMedia media, String url, long startMs) {
            int token = ++generation;
            publish(State.LOADING, startMs, 0);
            io.execute(() -> {
                if (token != generation) return;
                loadedAt = 0;
                try {
                    try {
                        transport("Stop");
                    } catch (IOException ignored) {
                        // Nothing was playing.
                    }
                    Map<String, String> arguments = new LinkedHashMap<>();
                    arguments.put("CurrentURI", url);
                    arguments.put("CurrentURIMetaData", didl(media, url));
                    transport("SetAVTransportURI", arguments);
                    play(token);
                    started = false;
                    failures = 0;
                    pendingSeek = media.live() ? 0 : startMs;
                    loadedAt = System.currentTimeMillis();
                } catch (IOException | RuntimeException error) {
                    if (token == generation) fail("The TV refused this stream: " + error.getMessage(), true);
                }
            });
        }

        private void play(int token) throws IOException {
            if (token != generation) return;
            Map<String, String> arguments = new LinkedHashMap<>();
            arguments.put("Speed", "1");
            transport("Play", arguments);
        }

        private void poll() {
            if (loadedAt == 0) return;
            int token = generation;
            try {
                String info = transport("GetTransportInfo");
                String position = transport("GetPositionInfo");
                failures = 0;
                if (token != generation) return;
                String state = value(info, "CurrentTransportState");
                long at = parseClock(value(position, "RelTime"));
                long duration = parseClock(value(position, "TrackDuration"));
                long elapsed = System.currentTimeMillis() - loadedAt;
                switch (state) {
                    case "PLAYING":
                        started = true;
                        if (pendingSeek > 0) {
                            long seekTo = pendingSeek;
                            pendingSeek = 0;
                            seekNow(seekTo);
                        }
                        publish(State.PLAYING, at, duration);
                        break;
                    case "PAUSED_PLAYBACK":
                    case "PAUSED_RECORDING":
                        started = true;
                        publish(State.PAUSED, at, duration);
                        break;
                    case "TRANSITIONING":
                        publish(started ? State.BUFFERING : State.LOADING, at, duration);
                        break;
                    case "STOPPED":
                    case "NO_MEDIA_PRESENT":
                        if (started) {
                            loadedAt = 0;
                            publish(State.ENDED, at, duration);
                        } else if (elapsed > 15000) {
                            loadedAt = 0;
                            fail("The TV stopped without playing this stream.", true);
                        } else {
                            publish(State.LOADING, at, duration);
                        }
                        break;
                    default:
                        break;
                }
            } catch (IOException | RuntimeException error) {
                if (++failures >= 4 && token == generation) {
                    loadedAt = 0;
                    fail("Lost connection to " + target.name() + ".", false);
                }
            }
        }

        private void seekNow(long positionMs) {
            Map<String, String> arguments = new LinkedHashMap<>();
            arguments.put("Unit", "REL_TIME");
            arguments.put("Target", clock(positionMs));
            try {
                transport("Seek", arguments);
            } catch (IOException ignored) {
                // Some live renderers cannot seek.
            }
        }

        @Override void play() {
            io.execute(() -> {
                try {
                    play(generation);
                } catch (IOException ignored) {
                    // The next poll reports the actual state.
                }
            });
        }

        @Override void pause() {
            io.execute(() -> {
                try {
                    transport("Pause");
                } catch (IOException ignored) {
                    // The next poll reports the actual state.
                }
            });
        }

        @Override void seek(long positionMs) { io.execute(() -> seekNow(positionMs)); }

        @Override boolean hasVolume() { return renderer.rendering() != null; }

        @Override void volume(boolean up) {
            if (renderer.rendering() == null) return;
            io.execute(() -> {
                try {
                    Map<String, String> arguments = new LinkedHashMap<>();
                    arguments.put("InstanceID", "0");
                    arguments.put("Channel", "Master");
                    if (volume < 0) {
                        String current = soap(renderer.rendering(), renderer.renderingType(), "GetVolume", arguments);
                        volume = Integer.parseInt(value(current, "CurrentVolume"));
                    }
                    volume = Math.max(0, Math.min(100, volume + (up ? 2 : -2)));
                    arguments.put("DesiredVolume", Integer.toString(volume));
                    soap(renderer.rendering(), renderer.renderingType(), "SetVolume", arguments);
                } catch (IOException | NumberFormatException ignored) {
                    volume = -1;
                }
            });
        }

        @Override void disconnect() {
            generation++;
            publish(State.DISCONNECTED, 0, 0);
            io.execute(() -> {
                try {
                    transport("Stop");
                } catch (IOException ignored) {
                    // The TV may already be off.
                }
            });
            io.shutdown();
        }
    }
}
