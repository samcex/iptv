package app.signalroom.player;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Draws a translucent Liquid Glass surface with a top specular sheen, a refractive
 * top-left-to-bottom-right rim highlight, and an animatable diagonal light sweep.
 */
final class LiquidGlassDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF sheenRect = new RectF();
    private final Path clipPath = new Path();
    private final Matrix sweepMatrix = new Matrix();
    private final float radiusPx;
    private final float strokePx;
    private final int topFill, bottomFill, sheenTop, rimTop, rimBottom;
    private LinearGradient sweepShader;
    private float sweepProgress = -1f;

    LiquidGlassDrawable(float radiusPx, float strokePx, int topFill, int bottomFill,
                        int sheenTop, int rimTop, int rimBottom) {
        this.radiusPx = radiusPx;
        this.strokePx = strokePx;
        this.topFill = topFill;
        this.bottomFill = bottomFill;
        this.sheenTop = sheenTop;
        this.rimTop = rimTop;
        this.rimBottom = rimBottom;
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokePx);
    }

    /** Moves the diagonal specular light band across the glass (0..1), or < 0 to hide. */
    void setSweepProgress(float progress) {
        sweepProgress = progress;
        invalidateSelf();
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (bounds.isEmpty()) return;
        float half = strokePx * 0.5f;
        rect.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
        float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
        clipPath.reset();
        clipPath.addRoundRect(rect, r, r, Path.Direction.CW);

        float sheenH = Math.min(rect.height() * 0.45f, radiusPx * 1.4f + 16f);
        sheenRect.set(rect.left + strokePx, rect.top + strokePx, rect.right - strokePx, rect.top + sheenH);

        fillPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                topFill, bottomFill, Shader.TileMode.CLAMP));
        sheenPaint.setShader(new LinearGradient(
                sheenRect.left, sheenRect.top, sheenRect.left, sheenRect.bottom,
                sheenTop, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        rimPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                rimTop, rimBottom, Shader.TileMode.CLAMP));

        float band = Math.max(rect.width() * 0.42f, 96f);
        int peak = Color.argb(Math.min(110, Color.alpha(sheenTop) + 28), 255, 255, 255);
        sweepShader = new LinearGradient(0f, 0f, band, band * 0.35f,
                new int[]{Color.TRANSPARENT, peak, Color.TRANSPARENT},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        sweepPaint.setShader(sweepShader);
    }

    @Override public void draw(Canvas canvas) {
        if (rect.isEmpty()) return;
        float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
        canvas.drawRoundRect(rect, r, r, fillPaint);
        if (sheenTop != Color.TRANSPARENT && sheenRect.height() > 2f) {
            float sr = Math.max(0f, r - strokePx);
            canvas.drawRoundRect(sheenRect, sr, sr, sheenPaint);
        }
        if (sweepProgress >= 0f && sweepProgress <= 1f && sweepShader != null) {
            float span = rect.width() * 1.9f;
            float dx = rect.left - rect.width() * 0.45f + span * sweepProgress;
            sweepMatrix.setTranslate(dx, rect.top);
            sweepShader.setLocalMatrix(sweepMatrix);
            int save = canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(rect, sweepPaint);
            canvas.restoreToCount(save);
        }
        if (strokePx > 0f && (rimTop != Color.TRANSPARENT || rimBottom != Color.TRANSPARENT)) {
            canvas.drawRoundRect(rect, r, r, rimPaint);
        }
    }

    @Override public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        sheenPaint.setAlpha(alpha);
        sweepPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
