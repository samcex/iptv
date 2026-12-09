package app.signalroom.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    final int background, rail, surface, outline, glassRim;
    final int text, muted, disabled, accent, accentPressed, onAccent;
    final int selected, selectedOutline, focusOverlay;
    private final Context context;

    Ui(Context context) {
        this.context = context;
        background = context.getColor(R.color.app_background);
        rail = context.getColor(R.color.app_rail);
        surface = context.getColor(R.color.app_surface);
        outline = context.getColor(R.color.app_outline);
        glassRim = context.getColor(R.color.app_glass_rim);
        text = context.getColor(R.color.app_text);
        muted = context.getColor(R.color.app_text_muted);
        disabled = context.getColor(R.color.app_text_disabled);
        accent = context.getColor(R.color.app_accent);
        accentPressed = context.getColor(R.color.app_accent_pressed);
        onAccent = context.getColor(R.color.app_on_accent);
        selected = context.getColor(R.color.app_selected);
        selectedOutline = context.getColor(R.color.app_selected_outline);
        focusOverlay = context.getColor(R.color.app_focus_overlay);
    }

    Drawable backdrop() {
        if (background == Color.BLACK) return new ColorDrawable(background);
        return new GlassBackdrop(background, context.getColor(R.color.app_backdrop_upper),
                context.getColor(R.color.app_backdrop_lower));
    }

    int dp(float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    TextView text(String value, float size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        text.setFontFeatureSettings("kern");
        text.setIncludeFontPadding(false);
        if (bold) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    TextView label(String value) {
        TextView text = text(value, 11, muted, true);
        text.setLetterSpacing(.13f);
        return text;
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    LinearLayout.LayoutParams size(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(context), size(1, height));
    }

    void pad(View view, int x, int y) {
        view.setPadding(dp(x), dp(y), dp(x), dp(y));
    }

    TextView button(String title, boolean primary, Runnable action) {
        TextView view = text(title, 14, primary ? onAccent : text, true);
        pad(view, 13, 9);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(46));
        view.setFocusable(true);
        view.setClickable(true);
        StateListDrawable background = new StateListDrawable();
        int controlFocus = context.getColor(R.color.app_control_focus);
        background.addState(new int[]{-android.R.attr.state_enabled}, shape(rail, 11, outline));
        background.addState(new int[]{android.R.attr.state_pressed},
                shape(primary ? accentPressed : controlFocus, 11, accent, 2));
        background.addState(new int[]{android.R.attr.state_focused},
                shape(primary ? accentPressed : controlFocus, 11, accent, 2));
        background.addState(new int[]{android.R.attr.state_selected}, shape(selected, 11, selectedOutline));
        background.addState(new int[]{}, primary
                ? gradient(new int[]{context.getColor(R.color.app_action_highlight), context.getColor(R.color.app_action_shadow)},
                        11, accentPressed)
                : glass(11));
        view.setBackground(background);
        int actionText = primary ? onAccent : text;
        view.setTextColor(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled}, {android.R.attr.state_pressed},
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}},
                new int[]{disabled, actionText, actionText, accent, actionText}));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    StateListDrawable rowSelector() {
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed}, shape(focusOverlay, 12, accent, 2));
        selector.addState(new int[]{android.R.attr.state_focused}, shape(focusOverlay, 12, accent, 2));
        selector.addState(new int[]{android.R.attr.state_selected}, shape(focusOverlay, 12, accent, 2));
        selector.addState(new int[]{}, shape(Color.TRANSPARENT, 12, Color.TRANSPARENT));
        return selector;
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        return shape(fill, radius, stroke, 1);
    }

    private GradientDrawable shape(int fill, int radius, int stroke, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(strokeWidth), stroke);
        return drawable;
    }

    GradientDrawable glass(int radius) {
        return gradient(new int[]{context.getColor(R.color.app_surface_highlight), surface,
                context.getColor(R.color.app_surface_shadow)}, radius, outline);
    }

    GradientDrawable gradient(int[] colors, int radius, int rim) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), rim);
        return drawable;
    }
}
