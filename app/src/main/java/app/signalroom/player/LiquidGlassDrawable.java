package app.signalroom.player;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Draws a translucent Liquid Glass surface with a top specular sheen and a refractive
 * top-left-to-bottom-right rim highlight, inspired by liquidglass.onemorethink.dev.
 */
final class LiquidGlassDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF sheenRect = new RectF();
    private final float radiusPx;
    private final float strokePx;
    private final int topFill, bottomFill, sheenTop, rimTop, rimBottom;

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

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (bounds.isEmpty()) return;
        float half = strokePx * 0.5f;
        rect.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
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
    }

    @Override public void draw(Canvas canvas) {
        if (rect.isEmpty()) return;
        float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
        canvas.drawRoundRect(rect, r, r, fillPaint);
        if (sheenTop != Color.TRANSPARENT && sheenRect.height() > 2f) {
            float sr = Math.max(0f, r - strokePx);
            canvas.drawRoundRect(sheenRect, sr, sr, sheenPaint);
        }
        if (strokePx > 0f && (rimTop != Color.TRANSPARENT || rimBottom != Color.TRANSPARENT)) {
            canvas.drawRoundRect(rect, r, r, rimPaint);
        }
    }

    @Override public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        sheenPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
