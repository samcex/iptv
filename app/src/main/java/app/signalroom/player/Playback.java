package app.signalroom.player;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerControlView;
import androidx.media3.ui.PlayerView;

import java.util.HashMap;
import java.util.Map;

@UnstableApi
final class Playback {
    interface Favorite { boolean toggle(); }

    private static final int CONTROLS_TIMEOUT_MS = 4000;

    private final Activity activity;
    private final Ui ui;
    private ExoPlayer player;
    private PlayerView view;
    private FrameLayout root;
    private LinearLayout header, error;
    private TextView previousButton, nextButton;
    private ProgressBar loading;
    private Catalog.Entry entry;
    private boolean xtreamLive, usingTransportStream, wantPlay;
    private long position;
    private int revealKey = KeyEvent.KEYCODE_UNKNOWN;

    Playback(Activity activity, Ui ui) {
        this.activity = activity;
        this.ui = ui;
    }

    boolean isOpen() { return view != null; }

    void open(Catalog.Entry entry, boolean xtream, Runnable close, Runnable previous, Runnable next,
              Favorite favorite, boolean starred) {
        this.entry = entry;
        xtreamLive = xtream && entry.kind() == Catalog.Kind.LIVE;
        usingTransportStream = false;
        wantPlay = true;
        position = C.TIME_UNSET;
        revealKey = KeyEvent.KEYCODE_UNKNOWN;

        if (view == null) createView();
        if (header != null) root.removeView(header);
        if (error != null) root.removeView(error);
        previousButton = nextButton = null;
        header = ui.column();
        header.setBackground(ui.gradient(new int[]{activity.getColor(R.color.app_player_overlay_start),
                activity.getColor(R.color.app_player_overlay_end)}, 13, ui.outline));
        ui.pad(header, 12, 9);
        LinearLayout actions = ui.row();
        TextView back = ui.button("‹ Back", false, close);
        actions.addView(back, ui.size(-2, -2));
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        if (favorite != null) {
            TextView star = ui.button(starred ? "★" : "☆", false, () -> {});
            star.setContentDescription(starred ? "Remove favorite" : "Add favorite");
            star.setOnClickListener(button -> {
                boolean added = favorite.toggle();
                star.setText(added ? "★" : "☆");
                star.setContentDescription(added ? "Remove favorite" : "Add favorite");
            });
            actions.addView(star, ui.size(-2, -2));
        }
        if (entry.kind() == Catalog.Kind.LIVE || entry.kind() == Catalog.Kind.EPISODE) {
            if (previous != null) previousButton = addAction(actions, "‹", "Previous", previous);
            if (next != null) nextButton = addAction(actions, "›", "Next", next);
            setNavigation(false, false);
        }
        header.addView(actions, ui.size(-1, -2));
        ui.gap(header, 5);
        TextView title = ui.text(Catalog.displayLabel(entry.title()), 20, ui.text, true);
        title.setMaxLines(2);
        header.addView(title, ui.size(-1, -2));
        String label = entry.kind() == Catalog.Kind.LIVE ? "Channel " + entry.number() + "  ·  " : "";
        TextView details = ui.text(label + Catalog.displayLabel(entry.group()), 13, ui.muted, false);
        details.setMaxLines(1);
        header.addView(details, ui.size(-1, -2));
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        top.setMargins(ui.dp(14), ui.dp(12), ui.dp(14), 0);
        root.addView(header, top);

        error = ui.column();
        error.setBackground(ui.glass(16));
        ui.pad(error, 19, 16);
        error.addView(ui.text("Could not play this stream", 18, ui.text, true));
        ui.gap(error, 7);
        error.addView(ui.text("Check the stream or try again.", 14, ui.muted, false));
        ui.gap(error, 12);
        TextView retry = ui.button("Retry", true, () -> {
            usingTransportStream = false;
            wantPlay = true;
            prepare();
        });
        error.addView(retry, ui.size(-1, -2));
        FrameLayout.LayoutParams center = new FrameLayout.LayoutParams(ui.dp(254), -2, Gravity.CENTER);
        root.addView(error, center);
        error.setVisibility(View.GONE);

        prepare();
        view.showController();
        back.requestFocus();
    }

    private void createView() {
        root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        activity.setContentView(root);
        view = new PlayerView(activity);
        view.setKeepScreenOn(true);
        view.setControllerAutoShow(true);
        view.setControllerShowTimeoutMs(CONTROLS_TIMEOUT_MS);
        View controls = view.findViewById(androidx.media3.ui.R.id.exo_controller);
        if (controls instanceof PlayerControlView) {
            // Hide the whole overlay at once, including the progress strip.
            ((PlayerControlView) controls).setAnimationEnabled(false);
        }
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        View progress = view.findViewById(androidx.media3.ui.R.id.exo_progress);
        if (progress instanceof DefaultTimeBar) {
            DefaultTimeBar timeBar = (DefaultTimeBar) progress;
            timeBar.setPlayedColor(activity.getColor(R.color.app_player_progress));
            timeBar.setScrubberColor(activity.getColor(R.color.app_player_progress));
            timeBar.setBufferedColor(activity.getColor(R.color.app_player_buffered));
            timeBar.setUnplayedColor(activity.getColor(R.color.app_player_unplayed));
        }
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));
        loading = new ProgressBar(activity);
        root.addView(loading, new FrameLayout.LayoutParams(ui.dp(42), ui.dp(42), Gravity.CENTER));
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            if (header != null) header.setVisibility(visibility);
        });
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void onTouchDown() {
        if (view.isControllerFullyVisible()) view.showController();
    }

    boolean handleNavigationKey(KeyEvent event) {
        int key = event.getKeyCode();
        if (key == revealKey && key != KeyEvent.KEYCODE_UNKNOWN) {
            if (event.getAction() == KeyEvent.ACTION_UP) revealKey = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MENU:
                boolean reveal = !view.isControllerFullyVisible();
                view.showController();
                if (reveal) revealKey = key;
                return reveal;
            default:
                return false;
        }
    }

    void setNavigation(boolean previous, boolean next) {
        if (previousButton != null) previousButton.setVisibility(previous ? View.VISIBLE : View.GONE);
        if (nextButton != null) nextButton.setVisibility(next ? View.VISIBLE : View.GONE);
    }

    private TextView addAction(LinearLayout row, String text, String label, Runnable action) {
        TextView button = ui.button(text, false, action);
        button.setContentDescription(label);
        LinearLayout.LayoutParams layout = ui.size(46, -2);
        layout.leftMargin = ui.dp(5);
        row.addView(button, layout);
        return button;
    }

    private void prepare() {
        error.setVisibility(View.GONE);
        loading.setVisibility(View.VISIBLE);
        if (player == null) {
            DefaultLoadControl buffer = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                            DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, 600,
                            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                    .build();
            player = new ExoPlayer.Builder(activity).setLoadControl(buffer).build();
            player.setAudioAttributes(AudioAttributes.DEFAULT, true);
            player.setHandleAudioBecomingNoisy(true);
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    loading.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    if (isPlaying && view.isControllerFullyVisible()) view.showController();
                }

                @Override public void onPlayerError(PlaybackException failure) {
                    if (xtreamLive && !usingTransportStream) {
                        usingTransportStream = true;
                        prepare();
                        return;
                    }
                    loading.setVisibility(View.GONE);
                    error.setVisibility(View.VISIBLE);
                    error.getChildAt(error.getChildCount() - 1).requestFocus();
                    view.showController();
                }
            });
            view.setPlayer(player);
        }
        player.setMediaSource(mediaSource(entry, xtreamLive, usingTransportStream), position);
        player.setPlayWhenReady(wantPlay);
        player.prepare();
    }

    static androidx.media3.exoplayer.source.MediaSource mediaSource(
            Catalog.Entry entry, boolean xtreamLive, boolean transportStream) {
        String url = transportStream ? PlaylistClient.liveTransportStream(entry.url()) : entry.url();
        MediaItem.Builder item = new MediaItem.Builder().setUri(url);
        if (entry.hls() || xtreamLive && !transportStream) item.setMimeType(MimeTypes.APPLICATION_M3U8);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Catalog.first(entry.userAgent(), "Signalroom/0.1"))
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(12000);
        Map<String, String> headers = new HashMap<>();
        if (!entry.referer().isEmpty()) headers.put("Referer", entry.referer());
        http.setDefaultRequestProperties(headers);
        return new DefaultMediaSourceFactory(http).createMediaSource(item.build());
    }

    void suspend() {
        if (view == null || player == null) return;
        wantPlay = player.getPlayWhenReady();
        position = entry.kind() == Catalog.Kind.LIVE ? C.TIME_UNSET : player.getCurrentPosition();
        releasePlayer();
    }

    void resume() {
        if (view != null && player == null) prepare();
    }

    void close() {
        revealKey = KeyEvent.KEYCODE_UNKNOWN;
        releasePlayer();
        view = null;
        root = null;
        header = error = null;
        previousButton = nextButton = null;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void releasePlayer() {
        if (player == null) return;
        view.setPlayer(null);
        player.release();
        player = null;
    }
}
