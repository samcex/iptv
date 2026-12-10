package app.signalroom.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

@UnstableApi
final class ChannelPanel {
    private record Schedule(long fetchedAt, List<PlaylistClient.Program> programs) {}

    private final Activity activity;
    private final Ui ui;
    private final ExecutorService requests;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Schedule> cache = new LruCache<>(80);
    private final LinearLayout layout, guide;
    private final TextView title, status, preview;
    private final FrameLayout screen;
    private PlayerView video;
    private final Runnable loadGuide = this::loadGuide;
    private PlaylistClient.Source source;
    private Catalog.Entry selected;
    private ExoPlayer player;
    private Future<?> guideRequest;
    private long generation;

    ChannelPanel(Activity activity, Ui ui, ExecutorService requests) {
        this.activity = activity;
        this.ui = ui;
        this.requests = requests;
        layout = ui.column();
        layout.setBackground(ui.card(16));
        ui.pad(layout, 16, 14);
        title = ui.text("Channel preview", 17, ui.text, true);
        title.setMaxLines(2);
        layout.addView(title, ui.size(-1, -2));
        ui.gap(layout, 8);
        screen = new FrameLayout(activity);
        screen.setBackground(ui.shape(activity.getColor(R.color.app_video_placeholder), 12, ui.outline));
        screen.setClipToOutline(true);
        status = ui.text("", 13, ui.muted, false);
        status.setGravity(Gravity.CENTER);
        screen.addView(status, new FrameLayout.LayoutParams(-1, -1));
        layout.addView(screen, ui.size(-1, 130));
        ui.gap(layout, 10);
        preview = ui.button("Start preview", false, this::togglePreview);
        preview.setId(View.generateViewId());
        preview.setEnabled(false);
        layout.addView(preview, ui.size(-1, -2));
        ui.gap(layout, 12);
        layout.addView(ui.label("PROGRAMME GUIDE"), ui.size(-1, -2));
        ui.gap(layout, 6);
        ScrollView scroll = new ScrollView(activity);
        guide = ui.column();
        scroll.addView(guide);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        message("Select a channel.");
    }

    View view() { return layout; }

    void linkTo(View channels) {
        channels.setNextFocusRightId(preview.getId());
        preview.setNextFocusLeftId(channels.getId());
    }

    void select(PlaylistClient.Source source, Catalog.Entry entry) {
        if (source.equals(this.source) && entry != null && selected != null && entry.id().equals(selected.id())) return;
        stop();
        this.source = source;
        selected = entry;
        preview.setEnabled(entry != null);
        title.setText(entry == null ? "Channel preview" : Catalog.displayLabel(entry.title()));
        status.setText(entry == null ? "Select an unlocked channel" : "Muted preview");
        message(entry == null ? "Select a channel." : source.xtream() ? "Loading schedule…" : "No guide for this playlist.");
        if (entry != null && source.xtream()) handler.postDelayed(loadGuide, 350);
    }

    private void loadGuide() {
        PlaylistClient.Source provider = source;
        Catalog.Entry channel = selected;
        if (provider == null || channel == null) return;
        String key = provider.id() + "/" + channel.id();
        Schedule saved = cache.get(key);
        if (saved != null && android.os.SystemClock.elapsedRealtime() - saved.fetchedAt() < 120000) {
            showGuide(saved.programs());
            return;
        }
        long request = generation;
        guideRequest = requests.submit(() -> {
            try {
                List<PlaylistClient.Program> programs = PlaylistClient.guide(provider, channel);
                handler.post(() -> {
                    if (request != generation) return;
                    cache.put(key, new Schedule(android.os.SystemClock.elapsedRealtime(), programs));
                    showGuide(programs);
                });
            } catch (Exception unavailable) {
                handler.post(() -> {
                    if (request == generation) message("Guide unavailable from this provider.");
                });
            }
        });
    }

    private void message(String text) {
        guide.removeAllViews();
        guide.addView(ui.text(text, 13, ui.muted, false));
    }

    private void showGuide(List<PlaylistClient.Program> programs) {
        if (programs.isEmpty()) {
            message("No programme listings available.");
            return;
        }
        guide.removeAllViews();
        for (PlaylistClient.Program program : programs) {
            String label = program.time().isEmpty() ? program.title() : program.time() + "  " + program.title();
            TextView row = ui.text(label, 13, ui.text, false);
            ui.pad(row, 0, 4);
            guide.addView(row, ui.size(-1, -2));
        }
    }

    private void togglePreview() {
        if (player != null) {
            releasePreview();
            status.setText("Muted preview");
            return;
        }
        if (selected == null) return;
        Catalog.Entry entry = selected;
        boolean xtream = source.xtream();
        boolean[] fallback = {false};
        player = new ExoPlayer.Builder(activity).build();
        player.setVolume(0);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                status.setText(state == Player.STATE_READY ? "" : "Opening preview…");
                status.setVisibility(state == Player.STATE_READY ? View.GONE : View.VISIBLE);
            }

            @Override public void onPlayerError(PlaybackException failure) {
                if (xtream && !fallback[0] && player != null) {
                    fallback[0] = true;
                    player.setMediaSource(Playback.mediaSource(entry, true, true));
                    player.prepare();
                    return;
                }
                releasePreview();
                status.setText("Preview unavailable");
            }
        });
        video = new PlayerView(activity);
        video.setUseController(false);
        video.setShutterBackgroundColor(activity.getColor(R.color.app_video_placeholder));
        video.setFocusable(false);
        video.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        screen.addView(video, 0, new FrameLayout.LayoutParams(-1, -1));
        video.setPlayer(player);
        preview.setText("Stop preview");
        player.setMediaSource(Playback.mediaSource(entry, xtream, false));
        player.prepare();
        player.play();
    }

    void stop() {
        generation++;
        handler.removeCallbacks(loadGuide);
        if (guideRequest != null) guideRequest.cancel(true);
        guideRequest = null;
        selected = null;
        releasePreview();
        status.setText("Select an unlocked channel");
        preview.setEnabled(false);
    }

    private void releasePreview() {
        if (player != null) {
            video.setPlayer(null);
            player.release();
            player = null;
            screen.removeView(video);
            video = null;
        }
        preview.setText("Start preview");
        status.setVisibility(View.VISIBLE);
    }
}
