package app.signalroom.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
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
    final int background, rail, surface, surfaceHighlight, outline, glassRim;
    final int text, muted, disabled, accent, accentPressed, onAccent;
    final int selected, selectedOutline, focusOverlay, controlFocus;
    private final Context context;
    private final boolean dark;

    Ui(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = context.getColor(R.color.app_background);
        rail = context.getColor(R.color.app_rail);
        surface = context.getColor(R.color.app_surface);
        surfaceHighlight = context.getColor(R.color.app_surface_highlight);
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
        controlFocus = context.getColor(R.color.app_control_focus);
    }

    Drawable backdrop() {
        if (dark) return new ColorDrawable(background);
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
        text.setLetterSpacing(.12f);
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

    View divider() {
        View line = new View(context);
        line.setBackgroundColor(outline);
        return line;
    }

    TextView button(String title, boolean primary, Runnable action) {
        TextView view = text(title, 14, primary ? onAccent : text, true);
        pad(view, 16, 11);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));
        view.setFocusable(true);
        view.setClickable(true);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{-android.R.attr.state_enabled}, shape(rail, 22, outline));
        background.addState(new int[]{android.R.attr.state_pressed},
                shape(primary ? accentPressed : controlFocus, 22, accent, 2));
        background.addState(new int[]{android.R.attr.state_focused},
                shape(primary ? accentPressed : controlFocus, 22, accent, 2));
        background.addState(new int[]{android.R.attr.state_selected}, shape(selected, 22, selectedOutline));
        background.addState(new int[]{}, primary
                ? shape(accent, 22, Color.TRANSPARENT, 0)
                : shape(surface, 22, outline));
        view.setBackground(background);
        int actionText = primary ? onAccent : text;
        view.setTextColor(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled}, {android.R.attr.state_pressed},
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}},
                new int[]{disabled, actionText, actionText, accent, actionText}));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    /** Compact pill chip for filter toolbars and header actions. */
    TextView chip(String title, boolean active, Runnable action) {
        TextView view = text(title, 13, active ? accent : text, true);
        pad(view, 13, 8);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(36));
        view.setSingleLine(true);
        view.setFocusable(true);
        view.setClickable(true);
        view.setSelected(active);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed}, shape(controlFocus, 18, accent, 2));
        background.addState(new int[]{android.R.attr.state_focused}, shape(controlFocus, 18, accent, 2));
        background.addState(new int[]{android.R.attr.state_selected}, shape(selected, 18, selectedOutline));
        background.addState(new int[]{}, shape(surface, 18, outline));
        view.setBackground(background);
        view.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                {android.R.attr.state_selected}, {}},
                new int[]{text, text, accent, text}));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    /** Translucent dark pill button for full-screen video overlays regardless of app theme. */
    TextView overlayButton(String title, boolean primary, Runnable action) {
        int white = 0xFFF8FAFC;
        int fill = primary ? accent : 0x99121722;
        int fillPressed = primary ? accentPressed : 0xCC243047;
        int rim = primary ? Color.TRANSPARENT : 0x38FFFFFF;
        TextView view = text(title, 13, white, true);
        pad(view, 14, 9);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(40));
        view.setSingleLine(true);
        view.setFocusable(true);
        view.setClickable(true);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed}, shape(fillPressed, 20, accent, 2));
        background.addState(new int[]{android.R.attr.state_focused}, shape(fillPressed, 20, accent, 2));
        background.addState(new int[]{}, shape(fill, 20, rim, primary ? 0 : 1));
        view.setBackground(background);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    /** Navigation item: clean borderless sidebar pill (wide/TV) or icon+label bottom tab (phone). */
    View navItem(String title, String icon, boolean active, boolean vertical, Runnable action) {
        if (vertical) {
            TextView view = text(icon + "   " + title, 14, active ? accent : muted, true);
            pad(view, 14, 11);
            view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            view.setMinHeight(dp(44));
            view.setSingleLine(true);
            view.setFocusable(true);
            view.setClickable(true);
            view.setSelected(active);
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_pressed}, shape(controlFocus, 12, accent, 2));
            background.addState(new int[]{android.R.attr.state_focused}, shape(controlFocus, 12, accent, 2));
            background.addState(new int[]{android.R.attr.state_selected}, shape(selected, 12, Color.TRANSPARENT, 0));
            background.addState(new int[]{}, shape(Color.TRANSPARENT, 12, Color.TRANSPARENT, 0));
            view.setBackground(background);
            view.setTextColor(new ColorStateList(new int[][]{
                    {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                    {android.R.attr.state_selected}, {}},
                    new int[]{text, text, accent, muted}));
            view.setOnClickListener(ignored -> action.run());
            return view;
        }
        LinearLayout item = column();
        item.setGravity(Gravity.CENTER);
        pad(item, 4, 6);
        item.setFocusable(true);
        item.setClickable(true);
        item.setSelected(active);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed}, shape(focusOverlay, 14, Color.TRANSPARENT, 0));
        background.addState(new int[]{android.R.attr.state_focused}, shape(focusOverlay, 14, accent, 1));
        background.addState(new int[]{}, shape(Color.TRANSPARENT, 14, Color.TRANSPARENT, 0));
        item.setBackground(background);

        TextView glyph = text(icon, 16, active ? accent : muted, true);
        glyph.setGravity(Gravity.CENTER);
        pad(glyph, 14, 3);
        if (active) glyph.setBackground(shape(selected, 12, Color.TRANSPARENT, 0));
        item.addView(glyph, size(-2, -2));
        gap(item, 3);
        TextView caption = text(title, 11, active ? accent : muted, active);
        caption.setSingleLine(true);
        caption.setGravity(Gravity.CENTER);
        item.addView(caption, size(-2, -2));
        item.setOnClickListener(ignored -> action.run());
        return item;
    }

    StateListDrawable rowSelector() {
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed}, shape(focusOverlay, 14, accent, 2));
        selector.addState(new int[]{android.R.attr.state_focused}, shape(focusOverlay, 14, accent, 2));
        selector.addState(new int[]{android.R.attr.state_selected}, shape(focusOverlay, 14, accent, 2));
        selector.addState(new int[]{}, shape(Color.TRANSPARENT, 14, Color.TRANSPARENT, 0));
        return selector;
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        return shape(fill, radius, stroke, 1);
    }

    GradientDrawable shape(int fill, int radius, int stroke, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        if (strokeWidth > 0 && stroke != Color.TRANSPARENT) drawable.setStroke(dp(strokeWidth), stroke);
        return drawable;
    }

    GradientDrawable card(int radius) {
        return shape(surface, radius, outline, 1);
    }

    GradientDrawable glass(int radius) {
        return card(radius);
    }

    GradientDrawable gradient(int[] colors, int radius, int rim) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        drawable.setCornerRadius(dp(radius));
        if (rim != Color.TRANSPARENT) drawable.setStroke(dp(1), rim);
        return drawable;
    }

    GradientDrawable scrim(int topColor, int bottomColor) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topColor, bottomColor});
    }
}
