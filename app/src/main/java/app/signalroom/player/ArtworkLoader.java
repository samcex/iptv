package app.signalroom.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class ArtworkLoader implements AutoCloseable {
    private static final int IMAGE_BYTES = 3 * 1024 * 1024;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor work = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(48));
    private record Target(WeakReference<ImageView> image, WeakReference<View> fallback) {}

    private final Map<String, List<Target>> waiting = new HashMap<>();
    private final LruCache<String, Boolean> missing = new LruCache<>(128);
    private final LruCache<String, Bitmap> images = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getAllocationByteCount(); }
    };
    private boolean closed;

    void bind(ImageView view, String url) { bind(view, url, null); }

    void bind(ImageView view, String url, View fallback) {
        if (url.equals(view.getTag())) return;
        view.setTag(url);
        view.setImageDrawable(null);
        if (fallback != null) fallback.setVisibility(View.VISIBLE);
        if (url.isEmpty() || closed || missing.get(url) != null) return;
        Bitmap image = images.get(url);
        if (image != null) {
            view.setImageBitmap(image);
            if (fallback != null) fallback.setVisibility(View.GONE);
            return;
        }
        List<Target> targets = waiting.get(url);
        if (targets != null) {
            targets.add(new Target(new WeakReference<>(view), new WeakReference<>(fallback)));
            return;
        }
        targets = new ArrayList<>();
        targets.add(new Target(new WeakReference<>(view), new WeakReference<>(fallback)));
        waiting.put(url, targets);
        try {
            work.execute(() -> {
                Bitmap result = load(url);
                ui.post(() -> deliver(url, result));
            });
        } catch (RejectedExecutionException saturated) {
            waiting.remove(url);
            view.setTag(null);
        }
    }

    private void deliver(String url, Bitmap image) {
        if (closed) return;
        if (image == null) missing.put(url, true);
        else images.put(url, image);
        List<Target> targets = waiting.remove(url);
        for (Target target : targets) {
            ImageView view = target.image().get();
            if (image != null && view != null && url.equals(view.getTag())) {
                view.setImageBitmap(image);
                View fallback = target.fallback().get();
                if (fallback != null) fallback.setVisibility(View.GONE);
            }
        }
    }

    private static Bitmap load(String url) {
        try {
            HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(5000);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int count;
                while ((count = input.read(chunk)) != -1) {
                    if (output.size() + count > IMAGE_BYTES) return null;
                    output.write(chunk, 0, count);
                }
                byte[] bytes = output.toByteArray();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (options.outWidth < 1 || options.outHeight < 1) return null;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 640) {
                    options.inSampleSize *= 2;
                }
                options.inJustDecodeBounds = false;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            } finally {
                connection.disconnect();
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            return null;
        }
    }

    @Override public void close() {
        closed = true;
        work.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        waiting.clear();
        images.evictAll();
        missing.evictAll();
    }
}
