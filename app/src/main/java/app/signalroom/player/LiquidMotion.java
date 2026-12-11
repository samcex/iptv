package app.signalroom.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/**
 * Liquid Glass motion primitives matching liquidglass.onemorethink.dev:
 * tactile liquid spring press/focus, blur-rise glass-in entrances (with real RenderEffect blur
 * on Android 12+), and diagonal specular light sweeps.
 */
final class LiquidMotion {
    private static final PathInterpolator LIQUID_EASE = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
    private static final OvershootInterpolator SPRING_BACK = new OvershootInterpolator(2.1f);

    private LiquidMotion() {}

    /** Attaches liquid spring compression on touch press and gentle lift on TV D-pad focus. */
    static void attachInteractive(View view) {
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.945f).scaleY(0.945f).setDuration(90)
                        .setInterpolator(LIQUID_EASE).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float target = v.hasFocus() ? 1.03f : 1f;
                v.animate().cancel();
                v.animate().scaleX(target).scaleY(target).setDuration(260)
                        .setInterpolator(SPRING_BACK).start();
                if (action == MotionEvent.ACTION_UP) sweep(v, 0);
            }
            return false;
        });
        view.setOnFocusChangeListener((v, hasFocus) -> {
            float target = hasFocus ? 1.035f : 1f;
            v.animate().cancel();
            v.animate().scaleX(target).scaleY(target).setDuration(hasFocus ? 200 : 160)
                    .setInterpolator(hasFocus ? SPRING_BACK : LIQUID_EASE).start();
            if (hasFocus) sweep(v, 0);
        });
    }

    /**
     * Liquid Glass "glass-in" entrance: rises smoothly from a soft blur (real RenderEffect blur
     * on API 31+, smooth fade+rise on API 24-30) with cubic-bezier(0.23, 1, 0.32, 1).
     */
    static void glassIn(View view, long delayMs) {
        float rise = view.getResources().getDisplayMetrics().density * 10f;
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(rise);
        view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(delayMs)
                .setDuration(380)
                .setInterpolator(LIQUID_EASE)
                .start();
        if (Build.VERSION.SDK_INT >= 31) {
            ValueAnimator blur = ValueAnimator.ofFloat(8f, 0f);
            blur.setStartDelay(delayMs);
            blur.setDuration(340);
            blur.setInterpolator(LIQUID_EASE);
            blur.addUpdateListener(anim -> {
                float r = (float) anim.getAnimatedValue();
                if (r > 0.35f) {
                    view.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
                } else {
                    view.setRenderEffect(null);
                }
            });
            blur.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) { view.setRenderEffect(null); }
                @Override public void onAnimationCancel(Animator animation) { view.setRenderEffect(null); }
            });
            blur.start();
        }
    }

    /** Glides a luminous diagonal light refraction band across a LiquidGlassDrawable background. */
    static void sweep(View view, long delayMs) {
        LiquidGlassDrawable glass = findGlass(view.getBackground());
        if (glass == null) return;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setStartDelay(delayMs);
        anim.setDuration(680);
        anim.setInterpolator(LIQUID_EASE);
        anim.addUpdateListener(a -> glass.setSweepProgress((float) a.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { glass.setSweepProgress(-1f); }
            @Override public void onAnimationCancel(Animator animation) { glass.setSweepProgress(-1f); }
        });
        anim.start();
    }

    private static LiquidGlassDrawable findGlass(Drawable drawable) {
        if (drawable instanceof LiquidGlassDrawable) return (LiquidGlassDrawable) drawable;
        if (drawable instanceof StateListDrawable) {
            Drawable current = drawable.getCurrent();
            if (current instanceof LiquidGlassDrawable) return (LiquidGlassDrawable) current;
        }
        return null;
    }
}
