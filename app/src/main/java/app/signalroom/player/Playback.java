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
    private final CastController cast;
    private LinearLayout castPanel;
    private TextView castTitle, castStatus, castToggle, castBack, castForward, castButton;
    private ExoPlayer player;
    private PlayerView view;
    private FrameLayout root;
    private LinearLayout header, error;
    private TextView previousButton, nextButton;
    private ProgressBar loading;
    private Catalog.Entry entry;
    private boolean xtream, xtreamLive, usingTransportStream, wantPlay;
    private long position;
    private int revealKey = KeyEvent.KEYCODE_UNKNOWN;

    Playback(Activity activity, Ui ui, CastController cast) {
        this.activity = activity;
        this.ui = ui;
        this.cast = cast;
    }

    private boolean casting() { return cast != null && cast.isCasting(); }

    boolean isOpen() { return view != null; }

    void open(Catalog.Entry entry, boolean xtream, Runnable close, Runnable previous, Runnable next,
              Favorite favorite, boolean starred) {
        this.entry = entry;
        this.xtream = xtream;
        xtreamLive = xtream && entry.kind() == Catalog.Kind.LIVE;
        usingTransportStream = false;
        wantPlay = true;
        position = C.TIME_UNSET;
        revealKey = KeyEvent.KEYCODE_UNKNOWN;

        if (view == null) createView();
        if (header != null) root.removeView(header);
        if (error != null) root.removeView(error);
        if (castPanel != null) root.removeView(castPanel);
        previousButton = nextButton = castButton = null;
        header = ui.column();
        header.setBackground(ui.scrim(activity.getColor(R.color.app_player_overlay_start),
                activity.getColor(R.color.app_player_overlay_end)));
        header.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(24));
        LinearLayout actions = ui.row();
        TextView back = ui.overlayButton("‹ Back", false, close);
        actions.addView(back, ui.size(-2, -2));
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        if (cast != null) {
            castButton = ui.overlayButton("Cast", false, this::chooseReceiver);
            castButton.setContentDescription("Cast to a TV");
            LinearLayout.LayoutParams castLayout = ui.size(-2, -2);
            castLayout.rightMargin = ui.dp(6);
            actions.addView(castButton, castLayout);
        }
        if (favorite != null) {
            TextView star = ui.overlayButton(starred ? "★" : "☆", false, () -> {});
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
        ui.gap(header, 10);
        TextView title = ui.text(Catalog.displayLabel(entry.title()), 20, 0xFFF8FAFC, true);
        title.setMaxLines(2);
        header.addView(title, ui.size(-1, -2));
        ui.gap(header, 2);
        String label = entry.kind() == Catalog.Kind.LIVE ? "Channel " + entry.number() + "  ·  " : "";
        TextView details = ui.text(label + Catalog.displayLabel(entry.group()), 13, 0xB8FFFFFF, false);
        details.setMaxLines(1);
        header.addView(details, ui.size(-1, -2));
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(header, top);

        error = ui.column();
        error.setBackground(ui.card(20));
        ui.pad(error, 20, 18);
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

        if (cast != null) buildCastPanel();
        if (casting()) {
            showCasting();
            cast.load(entry, xtream, 0);
        } else {
            prepare();
            view.showController();
        }
        back.requestFocus();
    }

    // Casting

    private void buildCastPanel() {
        castPanel = ui.column();
        castPanel.setBackground(ui.card(20));
        ui.pad(castPanel, 20, 18);
        castTitle = ui.text("", 18, ui.text, true);
        castTitle.setMaxLines(2);
        castPanel.addView(castTitle, ui.size(-1, -2));
        ui.gap(castPanel, 7);
        castStatus = ui.text("", 14, ui.muted, false);
        castStatus.setMaxLines(5);
        castPanel.addView(castStatus, ui.size(-1, -2));
        ui.gap(castPanel, 12);
        LinearLayout controls = ui.row();
        castBack = ui.button("−30s", false, () -> cast.seek(cast.position() - 30000));
        castBack.setContentDescription("Back 30 seconds");
        controls.addView(castBack, new LinearLayout.LayoutParams(0, -2, 1));
        castToggle = ui.button("Pause", true, this::toggleCast);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -2, 1.3f);
        middle.leftMargin = middle.rightMargin = ui.dp(6);
        controls.addView(castToggle, middle);
        castForward = ui.button("+30s", false, () -> cast.seek(cast.position() + 30000));
        castForward.setContentDescription("Forward 30 seconds");
        controls.addView(castForward, new LinearLayout.LayoutParams(0, -2, 1));
        castPanel.addView(controls, ui.size(-1, -2));
        ui.gap(castPanel, 8);
        castPanel.addView(ui.button("Stop casting", false, this::stopCasting), ui.size(-1, -2));
        FrameLayout.LayoutParams center = new FrameLayout.LayoutParams(ui.dp(300), -2, Gravity.CENTER);
        root.addView(castPanel, center);
        castPanel.setVisibility(View.GONE);
    }

    private void chooseReceiver() {
        cast.choose(activity, ui, target -> {
            if (view == null) return;
            long resumeAt = 0;
            if (casting()) resumeAt = cast.position();
            else if (player != null && entry.kind() != Catalog.Kind.LIVE) resumeAt = player.getCurrentPosition();
            cast.connect(target);
            if (!casting()) return;
            showCasting();
            cast.load(entry, xtream, Math.max(0, resumeAt));
        });
    }

    private void toggleCast() {
        CastRemote.State state = cast.state();
        if (state == CastRemote.State.ERROR || state == CastRemote.State.ENDED) cast.retry();
        else if (state == CastRemote.State.PAUSED) cast.play();
        else cast.pause();
    }

    private void stopCasting() {
        long resumeAt = cast.position();
        if (entry.kind() != Catalog.Kind.LIVE) position = resumeAt > 0 ? resumeAt : C.TIME_UNSET;
        cast.disconnect();
    }

    private void showCasting() {
        releasePlayer();
        loading.setVisibility(View.GONE);
        error.setVisibility(View.GONE);
        view.setUseController(false);
        view.setKeepScreenOn(false);
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        header.setVisibility(View.VISIBLE);
        castPanel.setVisibility(View.VISIBLE);
        LiquidMotion.glassIn(castPanel, 0);
        LiquidMotion.sweep(castPanel, 240);
        updateCastPanel();
    }

    /** Called by the activity whenever the cast session or its playback state changes. */
    void onCastChanged() {
        if (view == null || castPanel == null) return;
        if (casting()) {
            if (castPanel.getVisibility() != View.VISIBLE) showCasting();
            else updateCastPanel();
            return;
        }
        if (castPanel.getVisibility() != View.VISIBLE) return;
        // Casting ended, so playback continues on the phone.
        castPanel.setVisibility(View.GONE);
        if (castButton != null) castButton.setText("Cast");
        view.setUseController(true);
        view.setKeepScreenOn(true);
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usingTransportStream = false;
        wantPlay = true;
        prepare();
        view.showController();
    }

    private void updateCastPanel() {
        if (castButton != null) castButton.setText("On TV");
        castTitle.setText(activity.getString(R.string.cast_playing_on, cast.deviceName()));
        CastRemote.State state = cast.state();
        boolean live = entry.kind() == Catalog.Kind.LIVE;
        String time = live ? "Live" : cast.duration() > 0
                ? CastController.clock(cast.position()) + " / " + CastController.clock(cast.duration())
                : CastController.clock(cast.position());
        String status;
        switch (state) {
            case CONNECTING: status = "Connecting…"; break;
            case LOADING: status = cast.relayed() ? "Starting through this phone…" : "Starting on the TV…"; break;
            case BUFFERING: status = "Buffering…  ·  " + time; break;
            case PLAYING: status = "Playing  ·  " + time; break;
            case PAUSED: status = "Paused  ·  " + time; break;
            case ENDED: status = "Playback finished."; break;
            case ERROR: status = cast.message().isEmpty() ? "The TV could not play this stream." : cast.message(); break;
            default: status = ""; break;
        }
        castStatus.setText(Catalog.displayLabel(entry.title()) + "\n" + status);
        boolean failed = state == CastRemote.State.ERROR || state == CastRemote.State.ENDED;
        castToggle.setText(failed ? "Retry" : state == CastRemote.State.PAUSED ? "Play" : "Pause");
        castToggle.setContentDescription(castToggle.getText());
        boolean seekable = !live && !failed && cast.duration() > 0;
        castBack.setVisibility(seekable ? View.VISIBLE : View.INVISIBLE);
        castForward.setVisibility(seekable ? View.VISIBLE : View.INVISIBLE);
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
            if (header != null && !casting()) {
                header.setVisibility(visibility);
                if (visibility == View.VISIBLE) LiquidMotion.glassIn(header, 0);
            }
        });
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void onTouchDown() {
        if (casting()) return;
        if (view.isControllerFullyVisible()) view.showController();
    }

    boolean handleNavigationKey(KeyEvent event) {
        if (casting()) return false;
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
        TextView button = ui.overlayButton(text, false, action);
        button.setContentDescription(label);
        LinearLayout.LayoutParams layout = ui.size(44, -2);
        layout.leftMargin = ui.dp(6);
        row.addView(button, layout);
        return button;
    }

    private void prepare() {
        if (casting()) return;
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
        header = error = castPanel = null;
        previousButton = nextButton = castButton = null;
        castTitle = castStatus = castToggle = castBack = castForward = null;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void releasePlayer() {
        if (player == null) return;
        view.setPlayer(null);
        player.release();
        player = null;
    }
}
