package app.signalroom.player;

import android.content.Context;
import android.net.Uri;

import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;

import com.google.android.gms.cast.CastDevice;
import com.google.android.gms.cast.CastMediaControlIntent;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaMetadata;
import com.google.android.gms.cast.MediaSeekOptions;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.images.WebImage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Google Cast discovery and control through the Google Cast SDK and the Default Media Receiver. */
final class GoogleCast {
    private final MediaRouter router;
    private final MediaRouteSelector selector;
    private CastContext context;
    private Consumer<List<CastTarget>> discoveryListener;

    private final MediaRouter.Callback routes = new MediaRouter.Callback() {
        @Override public void onRouteAdded(MediaRouter router, MediaRouter.RouteInfo route) { publish(); }
        @Override public void onRouteRemoved(MediaRouter router, MediaRouter.RouteInfo route) { publish(); }
        @Override public void onRouteChanged(MediaRouter router, MediaRouter.RouteInfo route) { publish(); }
    };

    private GoogleCast(Context app) {
        router = MediaRouter.getInstance(app);
        selector = new MediaRouteSelector.Builder()
                .addControlCategory(CastMediaControlIntent.categoryForCast(
                        CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
                .build();
        CastContext.getSharedInstance(app, Executors.newSingleThreadExecutor())
                .addOnSuccessListener(shared -> {
                    context = shared;
                    publish();
                });
    }

    /** Returns null on devices without Google Play services, where Cast is unavailable. */
    static GoogleCast create(Context app) {
        try {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) != ConnectionResult.SUCCESS) {
                return null;
            }
            return new GoogleCast(app);
        } catch (RuntimeException | LinkageError error) {
            return null;
        }
    }

    void startDiscovery(Consumer<List<CastTarget>> listener) {
        discoveryListener = listener;
        router.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
                | MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY);
        publish();
    }

    void stopDiscovery() {
        discoveryListener = null;
        router.removeCallback(routes);
    }

    private void publish() {
        Consumer<List<CastTarget>> listener = discoveryListener;
        if (listener == null) return;
        List<CastTarget> found = new ArrayList<>();
        if (context != null) {
            for (MediaRouter.RouteInfo route : router.getRoutes()) {
                if (route.isDefault() || !route.isEnabled() || !route.matchesSelector(selector)) continue;
                CastDevice device = CastDevice.getFromBundle(route.getExtras());
                String host = device == null ? "" : device.getInetAddress().getHostAddress();
                String model = device == null || device.getModelName() == null ? "" : device.getModelName();
                found.add(new CastTarget("cast:" + route.getId(), route.getName(),
                        CastTarget.Protocol.GOOGLE_CAST, host, model, route));
            }
        }
        listener.accept(found);
    }

    CastRemote remote(CastTarget target) {
        return new Remote(target);
    }

    private final class Remote extends CastRemote implements SessionManagerListener<CastSession> {
        private final RemoteMediaClient.Callback statusCallback = new RemoteMediaClient.Callback() {
            @Override public void onStatusUpdated() { refresh(); }
        };
        private final RemoteMediaClient.ProgressListener progress = (position, duration) -> refresh();
        private CastSession session;
        private RemoteMediaClient client;
        private Runnable pendingLoad;
        private boolean loading, started, ended;

        Remote(CastTarget target) { super(target); }

        @Override void connect() {
            if (context == null) {
                fail("Google Cast is still starting. Try again in a moment.", false);
                return;
            }
            SessionManager sessions = context.getSessionManager();
            sessions.addSessionManagerListener(this, CastSession.class);
            CastSession current = sessions.getCurrentCastSession();
            MediaRouter.RouteInfo route = (MediaRouter.RouteInfo) target.handle();
            if (current != null && current.isConnected() && route.isSelected()) {
                attach(current);
                return;
            }
            publish(State.CONNECTING, 0, 0);
            router.selectRoute(route);
        }

        private void attach(CastSession session) {
            detach();
            this.session = session;
            client = session.getRemoteMediaClient();
            if (client == null) {
                fail("The Cast device did not accept media.", false);
                return;
            }
            client.registerCallback(statusCallback);
            client.addProgressListener(progress, 1000);
            Runnable load = pendingLoad;
            pendingLoad = null;
            if (load != null) load.run();
            else refresh();
        }

        private void detach() {
            if (client != null) {
                client.unregisterCallback(statusCallback);
                client.removeProgressListener(progress);
            }
            client = null;
            session = null;
        }

        @Override void load(CastMedia media, String url, long startMs) {
            if (client == null) {
                pendingLoad = () -> load(media, url, startMs);
                return;
            }
            MediaMetadata metadata = new MediaMetadata(media.live()
                    ? MediaMetadata.MEDIA_TYPE_GENERIC : MediaMetadata.MEDIA_TYPE_MOVIE);
            metadata.putString(MediaMetadata.KEY_TITLE, media.title());
            if (!media.subtitle().isEmpty()) metadata.putString(MediaMetadata.KEY_SUBTITLE, media.subtitle());
            if (media.artwork().startsWith("http")) metadata.addImage(new WebImage(Uri.parse(media.artwork())));
            MediaInfo info = new MediaInfo.Builder(url)
                    .setContentType(media.mimeType())
                    .setStreamType(media.live() ? MediaInfo.STREAM_TYPE_LIVE : MediaInfo.STREAM_TYPE_BUFFERED)
                    .setMetadata(metadata)
                    .build();
            MediaLoadRequestData request = new MediaLoadRequestData.Builder()
                    .setMediaInfo(info)
                    .setAutoplay(true)
                    .setCurrentTime(media.live() ? 0 : startMs)
                    .build();
            loading = true;
            started = false;
            ended = false;
            publish(State.LOADING, startMs, 0);
            RemoteMediaClient target = client;
            client.load(request).setResultCallback(result -> {
                if (target != client || result.getStatus().isSuccess()) return;
                loading = false;
                fail("The Cast device could not play this stream.", true);
            });
        }

        private void refresh() {
            RemoteMediaClient current = client;
            if (current == null) return;
            MediaStatus status = current.getMediaStatus();
            if (status == null) return;
            long position = current.getApproximateStreamPosition();
            long duration = Math.max(0, current.getStreamDuration());
            switch (status.getPlayerState()) {
                case MediaStatus.PLAYER_STATE_PLAYING:
                    loading = false;
                    started = true;
                    publish(State.PLAYING, position, duration);
                    break;
                case MediaStatus.PLAYER_STATE_PAUSED:
                    loading = false;
                    started = true;
                    publish(State.PAUSED, position, duration);
                    break;
                case MediaStatus.PLAYER_STATE_BUFFERING:
                case MediaStatus.PLAYER_STATE_LOADING:
                    publish(started ? State.BUFFERING : State.LOADING, position, duration);
                    break;
                case MediaStatus.PLAYER_STATE_IDLE:
                    int reason = status.getIdleReason();
                    if (reason == MediaStatus.IDLE_REASON_ERROR && (loading || !started)) {
                        loading = false;
                        fail("The Cast device could not play this stream.", true);
                    } else if (reason == MediaStatus.IDLE_REASON_ERROR) {
                        fail("Playback stopped on the Cast device.", true);
                    } else if (reason == MediaStatus.IDLE_REASON_FINISHED && !ended) {
                        ended = true;
                        publish(State.ENDED, position, duration);
                    } else if (reason == MediaStatus.IDLE_REASON_CANCELED) {
                        publish(State.ENDED, position, duration);
                    }
                    break;
                default:
                    break;
            }
        }

        @Override void play() { if (client != null) client.play(); }
        @Override void pause() { if (client != null) client.pause(); }

        @Override void seek(long positionMs) {
            if (client != null) client.seek(new MediaSeekOptions.Builder().setPosition(positionMs).build());
        }

        @Override boolean hasVolume() { return session != null; }

        @Override void volume(boolean up) {
            if (session == null) return;
            try {
                double level = session.getVolume() + (up ? .05 : -.05);
                session.setVolume(Math.max(0, Math.min(1, level)));
            } catch (IOException | IllegalStateException ignored) {
                // Volume is best effort.
            }
        }

        @Override void disconnect() {
            pendingLoad = null;
            detach();
            if (context != null) {
                context.getSessionManager().removeSessionManagerListener(this, CastSession.class);
                context.getSessionManager().endCurrentSession(true);
            }
            publish(State.DISCONNECTED, 0, 0);
        }

        @Override public void onSessionStarting(CastSession session) {}

        @Override public void onSessionStarted(CastSession session, String sessionId) { attach(session); }

        @Override public void onSessionStartFailed(CastSession session, int error) {
            fail("Could not connect to " + target.name() + ".", false);
        }

        @Override public void onSessionEnding(CastSession session) {}

        @Override public void onSessionEnded(CastSession session, int error) {
            detach();
            context.getSessionManager().removeSessionManagerListener(this, CastSession.class);
            publish(State.DISCONNECTED, 0, 0);
        }

        @Override public void onSessionResuming(CastSession session, String sessionId) {}

        @Override public void onSessionResumed(CastSession session, boolean wasSuspended) { attach(session); }

        @Override public void onSessionResumeFailed(CastSession session, int error) {
            detach();
            publish(State.DISCONNECTED, 0, 0);
        }

        @Override public void onSessionSuspended(CastSession session, int reason) {
            publish(State.BUFFERING, position(), duration());
        }
    }
}
