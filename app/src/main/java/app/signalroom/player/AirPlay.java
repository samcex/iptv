package app.signalroom.player;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort AirPlay video support using the original unencrypted AirPlay HTTP protocol.
 * Apple publishes no AirPlay sender SDK for Android. Receivers that insist on HomeKit pairing
 * reject these requests, and SamPlay explains how to allow access instead.
 */
final class AirPlay {
    private static final String SERVICE_TYPE = "_airplay._tcp";

    private AirPlay() {}

    record Receiver(String name, String host, int port, String model) {}

    static final class Discovery implements NsdManager.DiscoveryListener {
        private final NsdManager nsd;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Map<String, Receiver> found = new LinkedHashMap<>();
        private final ArrayDeque<NsdServiceInfo> pending = new ArrayDeque<>();
        private Consumer<List<CastTarget>> listener;
        private boolean running, resolving;

        Discovery(Context context) {
            nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        }

        void start(Consumer<List<CastTarget>> listener) {
            this.listener = listener;
            publish();
            if (running || nsd == null) return;
            running = true;
            try {
                nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, this);
            } catch (RuntimeException error) {
                running = false;
            }
        }

        void stop() {
            listener = null;
            if (!running) return;
            running = false;
            pending.clear();
            try {
                nsd.stopServiceDiscovery(this);
            } catch (RuntimeException ignored) {
                // Discovery was not active.
            }
        }

        private void publish() {
            if (listener == null) return;
            List<CastTarget> targets = new ArrayList<>();
            for (Receiver receiver : found.values()) {
                targets.add(new CastTarget("airplay:" + receiver.name(), receiver.name(),
                        CastTarget.Protocol.AIRPLAY, receiver.host(), receiver.model(), receiver));
            }
            listener.accept(targets);
        }

        @Override public void onStartDiscoveryFailed(String type, int error) { main.post(() -> running = false); }
        @Override public void onStopDiscoveryFailed(String type, int error) {}
        @Override public void onDiscoveryStarted(String type) {}
        @Override public void onDiscoveryStopped(String type) {}

        @Override public void onServiceFound(NsdServiceInfo service) {
            main.post(() -> {
                if (!running) return;
                pending.add(service);
                resolveNext();
            });
        }

        @Override public void onServiceLost(NsdServiceInfo service) {
            main.post(() -> {
                if (found.remove(service.getServiceName()) != null) publish();
            });
        }

        // Older Android versions resolve one service at a time, so resolution is queued.
        @SuppressWarnings("deprecation")
        private void resolveNext() {
            if (resolving || pending.isEmpty() || !running) return;
            resolving = true;
            NsdServiceInfo service = pending.poll();
            try {
                nsd.resolveService(service, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo info, int error) {
                        main.post(() -> {
                            resolving = false;
                            resolveNext();
                        });
                    }

                    @Override public void onServiceResolved(NsdServiceInfo info) {
                        Receiver receiver = receiver(info);
                        main.post(() -> {
                            resolving = false;
                            if (running && receiver != null) {
                                found.put(receiver.name(), receiver);
                                publish();
                            }
                            resolveNext();
                        });
                    }
                });
            } catch (RuntimeException error) {
                resolving = false;
            }
        }

        @SuppressWarnings("deprecation")
        private static Receiver receiver(NsdServiceInfo info) {
            if (info.getHost() == null) return null;
            Map<String, byte[]> attributes = info.getAttributes();
            String features = attribute(attributes, "features");
            if (!supportsVideo(features)) return null;
            String host = info.getHost().getHostAddress();
            int zone = host.indexOf('%');
            if (zone >= 0) host = host.substring(0, zone);
            return new Receiver(info.getServiceName(), host, info.getPort(), attribute(attributes, "model"));
        }

        private static String attribute(Map<String, byte[]> attributes, String key) {
            byte[] value = attributes == null ? null : attributes.get(key);
            return value == null ? "" : new String(value, StandardCharsets.UTF_8);
        }
    }

    /** Audio-only receivers such as HomePods clear the video bit (bit 0) in the features flags. */
    static boolean supportsVideo(String features) {
        if (features.isEmpty()) return true;
        String low = features.split(",")[0].trim();
        if (low.startsWith("0x") || low.startsWith("0X")) low = low.substring(2);
        try {
            return (Long.parseLong(low, 16) & 1) != 0;
        } catch (NumberFormatException error) {
            return true;
        }
    }

    static String playRequest(String url) {
        return "Content-Location: " + url + "\nStart-Position: 0.000000\n";
    }

    /** Reads a numeric value for {@code key} from an XML property list. */
    static double plistNumber(String plist, String key) {
        Matcher matcher = Pattern.compile("<key>" + Pattern.quote(key)
                + "</key>\\s*<(?:real|integer)>([^<]+)</").matcher(plist);
        if (!matcher.find()) return -1;
        try {
            return Double.parseDouble(matcher.group(1).trim());
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    static boolean plistTrue(String plist, String key) {
        return Pattern.compile("<key>" + Pattern.quote(key) + "</key>\\s*<true\\s*/>").matcher(plist).find();
    }

    static String explain(int code) {
        switch (code) {
            case 401:
                return "This AirPlay device asks for a password. Turn off Require Password in its AirPlay "
                        + "settings and try again.";
            case 403:
                return "This AirPlay device blocked SamPlay. On an Apple TV, open Settings › AirPlay and "
                        + "HomeKit › Allow Access and choose Anyone on the Same Network, and turn off Require Password.";
            case 470:
            case 471:
                return "This AirPlay device requires Apple device pairing, which Android apps cannot provide. "
                        + "Use Google Cast or DLNA if the TV supports them.";
            default:
                return "This AirPlay device could not play the stream (error " + code + ").";
        }
    }

    private record Response(int code, String body) {}

    static final class Remote extends CastRemote {
        private final Receiver receiver;
        private final String session = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "SamPlay AirPlay control");
            thread.setDaemon(true);
            return thread;
        });
        private Socket socket;
        private InputStream in;
        private OutputStream out;
        private volatile int generation;
        private long loadedAt, pendingSeek;
        private boolean started, userPaused;
        private int failures;

        Remote(CastTarget target) {
            super(target);
            receiver = (Receiver) target.handle();
        }

        @Override void connect() {
            publish(State.CONNECTING, 0, 0);
            io.scheduleWithFixedDelay(this::poll, 1500, 1000, TimeUnit.MILLISECONDS);
        }

        @Override void load(CastMedia media, String url, long startMs) {
            int token = ++generation;
            publish(State.LOADING, startMs, 0);
            io.execute(() -> {
                if (token != generation) return;
                loadedAt = 0;
                try {
                    Response response = request("POST", "/play", "text/parameters",
                            playRequest(url).getBytes(StandardCharsets.UTF_8));
                    if (response.code() != 200) {
                        // Pairing and access errors are not caused by the stream itself.
                        boolean access = response.code() == 401 || response.code() == 403 || response.code() >= 470;
                        fail(explain(response.code()), !access);
                        return;
                    }
                    started = false;
                    userPaused = false;
                    failures = 0;
                    pendingSeek = media.live() ? 0 : startMs;
                    loadedAt = System.currentTimeMillis();
                } catch (IOException | RuntimeException error) {
                    fail("Could not reach " + target.name() + ".", false);
                }
            });
        }

        private void poll() {
            if (loadedAt == 0) return;
            int token = generation;
            try {
                Response response = request("GET", "/playback-info", null, null);
                failures = 0;
                if (token != generation) return;
                String plist = response.body();
                double duration = plistNumber(plist, "duration");
                double position = plistNumber(plist, "position");
                double rate = plistNumber(plist, "rate");
                long at = Math.round(Math.max(0, position) * 1000);
                long length = Double.isInfinite(duration) || duration <= 0 ? 0 : Math.round(duration * 1000);
                long elapsed = System.currentTimeMillis() - loadedAt;
                if (response.code() != 200 || !plist.contains("<key>")) {
                    if (started) {
                        loadedAt = 0;
                        publish(State.ENDED, position(), duration());
                    } else if (elapsed > 20000) {
                        loadedAt = 0;
                        fail("The AirPlay device stopped without playing this stream.", true);
                    }
                    return;
                }
                if (rate > 0) {
                    started = true;
                    if (pendingSeek > 0 && length > 0) {
                        long seekTo = pendingSeek;
                        pendingSeek = 0;
                        scrub(seekTo);
                    }
                    publish(State.PLAYING, at, length);
                } else if (userPaused && plistTrue(plist, "readyToPlay")) {
                    publish(State.PAUSED, at, length);
                } else {
                    publish(started ? State.BUFFERING : State.LOADING, at, length);
                }
            } catch (IOException | RuntimeException error) {
                if (++failures >= 4 && token == generation) {
                    loadedAt = 0;
                    fail("Lost connection to " + target.name() + ".", false);
                }
            }
        }

        private void scrub(long positionMs) {
            try {
                request("POST", String.format(Locale.US, "/scrub?position=%.3f", positionMs / 1000.0), null, null);
            } catch (IOException ignored) {
                // Seeking is best effort.
            }
        }

        private void rate(boolean playing) {
            try {
                userPaused = !playing;
                request("POST", playing ? "/rate?value=1.000000" : "/rate?value=0.000000", null, null);
            } catch (IOException ignored) {
                // The next poll reports the actual state.
            }
        }

        @Override void play() { io.execute(() -> rate(true)); }
        @Override void pause() { io.execute(() -> rate(false)); }
        @Override void seek(long positionMs) { io.execute(() -> scrub(positionMs)); }
        @Override boolean hasVolume() { return false; }
        @Override void volume(boolean up) {}

        @Override void disconnect() {
            generation++;
            publish(State.DISCONNECTED, 0, 0);
            io.execute(() -> {
                try {
                    request("POST", "/stop", null, null);
                } catch (IOException ignored) {
                    // The receiver may already be off.
                }
                closeSocket();
            });
            io.shutdown();
        }

        /** Sends a request on a persistent connection; some receivers stop when it closes. */
        private Response request(String method, String path, String type, byte[] body) throws IOException {
            try {
                return send(method, path, type, body);
            } catch (IOException first) {
                closeSocket();
                return send(method, path, type, body);
            }
        }

        private Response send(String method, String path, String type, byte[] body) throws IOException {
            if (socket == null) {
                socket = new Socket();
                socket.connect(new InetSocketAddress(receiver.host(), receiver.port()), 5000);
                socket.setSoTimeout(10000);
                socket.setKeepAlive(true);
                in = new BufferedInputStream(socket.getInputStream());
                out = socket.getOutputStream();
            }
            StringBuilder head = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(receiver.host()).append(':').append(receiver.port()).append("\r\n")
                    .append("User-Agent: MediaControl/1.0\r\n")
                    .append("X-Apple-Session-ID: ").append(session).append("\r\n")
                    .append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
            if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
            head.append("\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null) out.write(body);
            out.flush();

            String status = line();
            if (status == null) throw new IOException("Connection closed");
            String[] parts = status.split(" ");
            if (parts.length < 2) throw new IOException("Invalid response");
            int code, length = 0;
            boolean close = false;
            try {
                code = Integer.parseInt(parts[1]);
                for (String line; (line = line()) != null && !line.isEmpty(); ) {
                    String lower = line.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
                    if (lower.startsWith("connection:") && lower.contains("close")) close = true;
                }
            } catch (NumberFormatException error) {
                throw new IOException("Invalid response", error);
            }
            byte[] content = new byte[Math.max(0, Math.min(length, 1 << 20))];
            int read = 0;
            while (read < content.length) {
                int count = in.read(content, read, content.length - read);
                if (count < 0) throw new IOException("Connection closed");
                read += count;
            }
            if (close) closeSocket();
            return new Response(code, new String(content, StandardCharsets.UTF_8));
        }

        private String line() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            for (int value; (value = in.read()) != -1; ) {
                if (value == '\n') return line.toString("ISO-8859-1").replaceFirst("\r$", "");
                if (line.size() > 8192) throw new IOException("Header line is too long");
                line.write(value);
            }
            return line.size() == 0 ? null : line.toString("ISO-8859-1");
        }

        private void closeSocket() {
            try {
                if (socket != null) socket.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            socket = null;
            in = null;
            out = null;
        }
    }
}
