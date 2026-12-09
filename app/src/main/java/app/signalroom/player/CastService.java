package app.signalroom.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps SamPlay running while it casts, so the phone relay and receiver controls keep working
 * with the screen off, and offers a Stop casting action in the notification.
 */
public final class CastService extends Service {
    private static final String CHANNEL = "casting";
    private static final String ACTION_STOP = "app.signalroom.player.action.STOP_CASTING";
    private static final String EXTRA_DEVICE = "device";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_RELAY = "relay";
    private static final int NOTIFICATION = 7;

    /** Set by the cast controller; invoked on the main thread when the user taps Stop casting. */
    static volatile Runnable stopper;

    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;

    static void start(Context context, String device, String title, boolean relay) {
        Intent intent = new Intent(context, CastService.class)
                .putExtra(EXTRA_DEVICE, device)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_RELAY, relay);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException ignored) {
            // Android refuses background starts; casting continues while SamPlay stays open.
        }
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, CastService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Runnable stop = stopper;
            if (stop != null) new Handler(Looper.getMainLooper()).post(stop);
            stopSelf();
            return START_NOT_STICKY;
        }
        String device = intent == null ? null : intent.getStringExtra(EXTRA_DEVICE);
        String title = intent == null ? null : intent.getStringExtra(EXTRA_TITLE);
        boolean relay = intent != null && intent.getBooleanExtra(EXTRA_RELAY, false);
        Notification notification = notification(device == null ? "your TV" : device, title == null ? "" : title);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION, notification);
            }
        } catch (RuntimeException error) {
            stopSelf();
            return START_NOT_STICKY;
        }
        holdLocks(relay);
        return START_NOT_STICKY;
    }

    private Notification notification(String device, String title) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            if (manager.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL, getString(R.string.cast_channel),
                        NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = legacyBuilder();
        }
        int immutable = PendingIntent.FLAG_IMMUTABLE;
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            builder.setContentIntent(PendingIntent.getActivity(this, 0, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | immutable));
        }
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CastService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | immutable);
        return builder.setSmallIcon(R.drawable.signal_mark)
                .setContentTitle(getString(R.string.cast_notification_title, device))
                .setContentText(title)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, getString(R.string.cast_stop), stop).build())
                .build();
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder legacyBuilder() {
        return new Notification.Builder(this).setPriority(Notification.PRIORITY_LOW);
    }

    @SuppressWarnings("deprecation")
    private void holdLocks(boolean relay) {
        if (!relay) {
            releaseLocks();
            return;
        }
        if (wifiLock == null) {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null) {
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SamPlay relay");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        }
        if (wakeLock == null) {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SamPlay:relay");
                wakeLock.setReferenceCounted(false);
                // Released when casting stops; the timeout is a safety net for long movies.
                wakeLock.acquire(6 * 60 * 60 * 1000L);
            }
        }
    }

    private void releaseLocks() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wifiLock = null;
        wakeLock = null;
    }

    @Override public void onDestroy() {
        releaseLocks();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
