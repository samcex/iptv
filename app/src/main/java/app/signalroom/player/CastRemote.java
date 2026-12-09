package app.signalroom.player;

import android.os.Handler;
import android.os.Looper;

/** A connection to one receiver. Status changes are always delivered on the main thread. */
abstract class CastRemote {
    enum State { CONNECTING, LOADING, BUFFERING, PLAYING, PAUSED, ENDED, ERROR, DISCONNECTED }

    interface Listener { void onStatus(CastRemote remote); }

    final CastTarget target;
    protected final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;
    private State state = State.CONNECTING;
    private long position, duration;
    private String message = "";
    private boolean mediaError;

    CastRemote(CastTarget target) { this.target = target; }

    void setListener(Listener listener) { this.listener = listener; }
    State state() { return state; }
    long position() { return position; }
    long duration() { return duration; }
    String message() { return message; }
    /** True when the receiver rejected the stream itself, so routing it differently may help. */
    boolean mediaError() { return mediaError; }

    abstract void connect();
    abstract void load(CastMedia media, String url, long startMs);
    abstract void play();
    abstract void pause();
    abstract void seek(long positionMs);
    abstract boolean hasVolume();
    abstract void volume(boolean up);
    abstract void disconnect();

    protected final void publish(State state, long position, long duration) {
        publish(state, position, duration, "", false);
    }

    protected final void fail(String message, boolean mediaError) {
        publish(State.ERROR, position, duration, message, mediaError);
    }

    protected final void publish(State state, long position, long duration, String message, boolean mediaError) {
        Runnable update = () -> {
            if (this.state == State.DISCONNECTED) return;
            this.state = state;
            this.position = Math.max(0, position);
            this.duration = Math.max(0, duration);
            this.message = message == null ? "" : message;
            this.mediaError = mediaError;
            if (listener != null) listener.onStatus(this);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) update.run();
        else main.post(update);
    }
}
