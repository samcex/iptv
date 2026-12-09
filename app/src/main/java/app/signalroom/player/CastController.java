package app.signalroom.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Finds receivers over Google Cast, DLNA and AirPlay and drives the active cast session.
 * One instance lives for the whole process so casting survives activity recreation.
 */
final class CastController {
    interface Listener { void onCastChanged(boolean connectionChanged); }

    private static CastController instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "SamPlay cast");
        thread.setDaemon(true);
        return thread;
    });
    private final GoogleCast google;
    private final Dlna.Discovery dlna;
    private final AirPlay.Discovery airplay;
    private final Map<CastTarget.Protocol, List<CastTarget>> found = new EnumMap<>(CastTarget.Protocol.class);
    private final List<Runnable> discoveryWatchers = new ArrayList<>();
    private Listener listener;
    private CastRemote remote;
    private StreamProxy relay;
    private CastMedia media;
    private String entryId;
    private boolean relayed;
    private long startMs;
    private int attempt;

    private CastController(Context context) {
        app = context.getApplicationContext();
        google = GoogleCast.create(app);
        dlna = new Dlna.Discovery(app);
        airplay = new AirPlay.Discovery(app);
    }

    static CastController get(Context context) {
        if (instance == null) instance = new CastController(context);
        return instance;
    }

    void setListener(Listener listener) { this.listener = listener; }

    void clearListener(Listener listener) {
        if (this.listener == listener) this.listener = null;
    }

    boolean isCasting() { return remote != null; }
    String deviceName() { return remote == null ? "" : remote.target.name(); }
    CastRemote.State state() { return remote == null ? CastRemote.State.DISCONNECTED : remote.state(); }
    long position() { return remote == null ? 0 : remote.position(); }
    long duration() { return remote == null ? 0 : remote.duration(); }
    String message() { return remote == null ? "" : remote.message(); }
    boolean live() { return media != null && media.live(); }
    String title() { return media == null ? "" : media.title(); }
    String entryId() { return entryId; }
    boolean relayed() { return relayed; }

    // Discovery

    private void startDiscovery(Runnable changed) {
        discoveryWatchers.add(changed);
        if (discoveryWatchers.size() > 1) return;
        if (google != null) google.startDiscovery(list -> update(CastTarget.Protocol.GOOGLE_CAST, list));
        dlna.start(list -> update(CastTarget.Protocol.DLNA, list));
        airplay.start(list -> update(CastTarget.Protocol.AIRPLAY, list));
    }

    private void stopDiscovery(Runnable changed) {
        discoveryWatchers.remove(changed);
        if (!discoveryWatchers.isEmpty()) return;
        if (google != null) google.stopDiscovery();
        dlna.stop();
        airplay.stop();
    }

    private void update(CastTarget.Protocol protocol, List<CastTarget> targets) {
        found.put(protocol, new ArrayList<>(targets));
        for (Runnable watcher : new ArrayList<>(discoveryWatchers)) watcher.run();
    }

    private List<CastTarget> targets() {
        List<CastTarget> all = new ArrayList<>();
        for (List<CastTarget> list : found.values()) all.addAll(list);
        Collections.sort(all, (a, b) -> {
            int name = a.name().compareToIgnoreCase(b.name());
            return name != 0 ? name : a.protocol().compareTo(b.protocol());
        });
        return all;
    }

    /** Shows the receivers on this network and calls {@code chosen} with the user's pick. */
    void choose(Activity activity, Ui ui, Consumer<CastTarget> chosen) {
        List<CastTarget> shown = new ArrayList<>();
        LinearLayout body = ui.column();
        ui.pad(body, 20, 8);
        LinearLayout status = ui.row();
        ProgressBar spinner = new ProgressBar(activity);
        status.addView(spinner, ui.size(22, 22));
        TextView hint = ui.text("Looking for TVs on this Wi-Fi…", 14, ui.muted, false);
        LinearLayout.LayoutParams hintLayout = new LinearLayout.LayoutParams(0, -2, 1);
        hintLayout.setMarginStart(ui.dp(10));
        status.addView(hint, hintLayout);
        body.addView(status, ui.size(-1, -2));
        ui.gap(body, 8);
        ListView list = new ListView(activity);
        list.setDivider(null);
        list.setSelector(ui.rowSelector());
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public CastTarget getItem(int position) { return shown.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                CastTarget target = getItem(position);
                LinearLayout row = ui.column();
                ui.pad(row, 10, 10);
                TextView name = ui.text(target.name(), 16, ui.text, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(name, ui.size(-1, -2));
                ui.gap(row, 4);
                TextView detail = ui.text(target.detail(), 13, ui.muted, false);
                detail.setSingleLine(true);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(detail, ui.size(-1, -2));
                return row;
            }
        };
        list.setAdapter(adapter);
        body.addView(list, ui.size(-1, 300));

        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.cast_to)
                .setView(body).setNegativeButton(android.R.string.cancel, null).create();
        Runnable refresh = () -> {
            shown.clear();
            shown.addAll(targets());
            adapter.notifyDataSetChanged();
            if (!shown.isEmpty()) hint.setText(R.string.cast_pick_device);
        };
        Runnable slow = () -> {
            spinner.setVisibility(View.GONE);
            if (shown.isEmpty()) hint.setText(R.string.cast_none_found);
        };
        list.setOnItemClickListener((parent, view, position, id) -> {
            CastTarget target = shown.get(position);
            dialog.dismiss();
            askForNotifications(activity);
            chosen.accept(target);
        });
        dialog.setOnDismissListener(ignored -> {
            main.removeCallbacks(slow);
            stopDiscovery(refresh);
        });
        startDiscovery(refresh);
        refresh.run();
        main.postDelayed(slow, 9000);
        dialog.show();
    }

    private static void askForNotifications(Activity activity) {
        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
        }
    }

    // Session control

    void connect(CastTarget target) {
        if (remote != null) disconnect(false);
        switch (target.protocol()) {
            case GOOGLE_CAST:
                if (google == null) return;
                remote = google.remote(target);
                break;
            case DLNA:
                remote = new Dlna.Remote(target);
                break;
            default:
                remote = new AirPlay.Remote(target);
                break;
        }
        CastRemote current = remote;
        current.setListener(this::onStatus);
        CastService.stopper = this::disconnect;
        CastService.start(app, target.name(), "", false);
        current.connect();
        notifyListener(true);
    }

    /** Plays an entry on the connected receiver, unless it is already playing there. */
    void load(Catalog.Entry entry, boolean xtream, long startMs) {
        if (remote == null) return;
        CastRemote.State state = remote.state();
        if (entry.id().equals(entryId) && state != CastRemote.State.ERROR && state != CastRemote.State.ENDED) {
            notifyListener(false);
            return;
        }
        media = CastMedia.from(entry, xtream, remote.target.protocol());
        entryId = entry.id();
        relayed = media.needsRelay();
        this.startMs = startMs;
        send();
    }

    void retry() {
        if (remote == null || media == null) return;
        send();
    }

    private void send() {
        int token = ++attempt;
        CastRemote target = remote;
        CastMedia current = media;
        CastService.start(app, target.target.name(), current.title(), relayed);
        if (!relayed) {
            target.load(current, current.url(), startMs);
            return;
        }
        io.execute(() -> {
            try {
                String host = localAddress(target.target.host());
                String url = relay().url(host, current);
                main.post(() -> {
                    if (token == attempt && target == remote) target.load(current, url, startMs);
                });
            } catch (IOException | RuntimeException error) {
                main.post(() -> {
                    if (token == attempt && target == remote) {
                        target.fail("Could not start the phone relay. Check your Wi-Fi connection.", false);
                    }
                });
            }
        });
    }

    private synchronized StreamProxy relay() throws IOException {
        if (relay == null) relay = new StreamProxy();
        return relay;
    }

    private void onStatus(CastRemote changed) {
        if (changed != remote) return;
        CastRemote.State state = changed.state();
        if (state == CastRemote.State.ERROR && changed.mediaError() && media != null && !relayed) {
            // The receiver could not fetch the stream directly; relay it through this phone.
            relayed = true;
            send();
            notifyListener(false);
            return;
        }
        if (state == CastRemote.State.DISCONNECTED) {
            cleanup();
            notifyListener(true);
            return;
        }
        notifyListener(false);
    }

    void play() { if (remote != null) remote.play(); }
    void pause() { if (remote != null) remote.pause(); }
    void seek(long positionMs) { if (remote != null) remote.seek(Math.max(0, positionMs)); }
    boolean hasVolume() { return remote != null && remote.hasVolume(); }
    void volume(boolean up) { if (remote != null) remote.volume(up); }

    void disconnect() { disconnect(true); }

    private void disconnect(boolean announce) {
        CastRemote current = remote;
        cleanup();
        if (current != null) current.disconnect();
        if (announce) notifyListener(true);
    }

    private void cleanup() {
        remote = null;
        media = null;
        entryId = null;
        relayed = false;
        attempt++;
        synchronized (this) {
            if (relay != null) relay.close();
            relay = null;
        }
        CastService.stopper = null;
        CastService.stop(app);
    }

    private void notifyListener(boolean connectionChanged) {
        if (listener != null) listener.onCastChanged(connectionChanged);
    }

    /** The phone's address on the network that reaches {@code host}. */
    static String localAddress(String host) throws IOException {
        if (host != null && !host.isEmpty()) {
            try (DatagramSocket probe = new DatagramSocket()) {
                probe.connect(InetAddress.getByName(host), 9);
                InetAddress local = probe.getLocalAddress();
                if (local != null && !local.isAnyLocalAddress() && !local.isLoopbackAddress()) {
                    return strip(local.getHostAddress());
                }
            }
        }
        for (NetworkInterface face : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!face.isUp() || face.isLoopback()) continue;
            for (InetAddress address : Collections.list(face.getInetAddresses())) {
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                    return address.getHostAddress();
                }
            }
        }
        throw new IOException("No local network address");
    }

    private static String strip(String address) {
        int zone = address.indexOf('%');
        return zone >= 0 ? address.substring(0, zone) : address;
    }

    static String clock(long ms) {
        long seconds = Math.max(0, ms / 1000);
        long hours = seconds / 3600;
        return hours > 0
                ? String.format(Locale.US, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }
}
