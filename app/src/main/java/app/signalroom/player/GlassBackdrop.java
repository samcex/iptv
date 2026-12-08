package app.signalroom.player;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

final class GlassBackdrop extends Drawable {
    private final Paint paint = new Paint();
    private final int background, upperColor, lowerColor;
    private Shader upper, lower;

    GlassBackdrop(int background, int upperColor, int lowerColor) {
        this.background = background;
        this.upperColor = upperColor;
        this.lowerColor = lowerColor;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (bounds.isEmpty()) return;
        float width = bounds.width();
        float height = bounds.height();
        upper = new RadialGradient(bounds.left + width * .85f, bounds.top + height * .23f,
                Math.max(width, height) * .58f, upperColor, Color.TRANSPARENT, Shader.TileMode.CLAMP);
        lower = new RadialGradient(bounds.left + width * .08f, bounds.top + height * .94f,
                Math.max(width, height) * .62f, lowerColor, Color.TRANSPARENT, Shader.TileMode.CLAMP);
    }

    @Override public void draw(Canvas canvas) {
        if (getBounds().isEmpty()) return;
        paint.setShader(null);
        paint.setColor(background);
        canvas.drawRect(getBounds(), paint);
        paint.setShader(upper);
        canvas.drawRect(getBounds(), paint);
        paint.setShader(lower);
        canvas.drawRect(getBounds(), paint);
        paint.setShader(null);
    }

    @Override public void setAlpha(int alpha) {
        // The app backdrop is opaque.
    }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
