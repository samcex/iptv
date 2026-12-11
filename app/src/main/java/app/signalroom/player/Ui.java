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

    /** Translucent Liquid Glass surface with top specular sheen and refractive rim. */
    Drawable liquidGlass(int radiusDp, boolean elevated) {
        if (dark) {
            int topFill = elevated ? 0x28FFFFFF : 0x17FFFFFF;
            int botFill = elevated ? 0x10FFFFFF : 0x09FFFFFF;
            int sheen = elevated ? 0x33FFFFFF : 0x1CFFFFFF;
            int rimTop = elevated ? 0x5EFFFFFF : 0x3BFFFFFF;
            int rimBot = elevated ? 0x1CFFFFFF : 0x12FFFFFF;
            return new LiquidGlassDrawable(dp(radiusDp), dp(1), topFill, botFill, sheen, rimTop, rimBot);
        }
        int topFill = elevated ? 0xEBFFFFFF : 0xCCFFFFFF;
        int botFill = elevated ? 0xC4F4F5FA : 0xA8F1F2F7;
        int sheen = 0xCCFFFFFF;
        int rimTop = 0xFFFFFFFF;
        int rimBot = 0x1F0A1428;
        return new LiquidGlassDrawable(dp(radiusDp), dp(1), topFill, botFill, sheen, rimTop, rimBot);
    }

    /** Floating Liquid Glass dock capsule for the phone bottom navigation bar. */
    Drawable liquidDock() {
        if (dark) {
            return new LiquidGlassDrawable(dp(30), dp(1), 0xE614161A, 0xF00B0C0E,
                    0x2AFFFFFF, 0x4DFFFFFF, 0x18FFFFFF);
        }
        return new LiquidGlassDrawable(dp(30), dp(1), 0xEBFFFFFF, 0xDCF3F4F8,
                0xD8FFFFFF, 0xFFFFFFFF, 0x240A1428);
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
        background.addState(new int[]{android.R.attr.state_selected}, liquidGlass(22, true));
        background.addState(new int[]{}, primary
                ? shape(accent, 22, Color.TRANSPARENT, 0)
                : liquidGlass(22, false));
        view.setBackground(background);
        int actionText = primary ? onAccent : text;
        view.setTextColor(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled}, {android.R.attr.state_pressed},
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, {}},
                new int[]{disabled, actionText, actionText, accent, actionText}));
        view.setOnClickListener(ignored -> action.run());
        LiquidMotion.attachInteractive(view);
        return view;
    }

    /** Compact Liquid Glass pill chip for filter toolbars and header actions. */
    TextView chip(String title, boolean active, Runnable action) {
        TextView view = text(title, 13, active ? accent : text, true);
        pad(view, 14, 8);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(36));
        view.setSingleLine(true);
        view.setFocusable(true);
        view.setClickable(true);
        view.setSelected(active);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed}, shape(controlFocus, 18, accent, 2));
        background.addState(new int[]{android.R.attr.state_focused}, shape(controlFocus, 18, accent, 2));
        background.addState(new int[]{android.R.attr.state_selected}, liquidGlass(18, true));
        background.addState(new int[]{}, liquidGlass(18, false));
        view.setBackground(background);
        view.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                {android.R.attr.state_selected}, {}},
                new int[]{text, text, accent, text}));
        view.setOnClickListener(ignored -> action.run());
        LiquidMotion.attachInteractive(view);
        return view;
    }

    /** Translucent Liquid Glass pill button for full-screen video overlays regardless of theme. */
    TextView overlayButton(String title, boolean primary, Runnable action) {
        int fg = primary ? 0xFF08090A : 0xFFF4F4F5;
        TextView view = text(title, 13, fg, true);
        pad(view, 14, 9);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(40));
        view.setSingleLine(true);
        view.setFocusable(true);
        view.setClickable(true);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed},
                shape(primary ? 0xFFD4D4D8 : 0x55FFFFFF, 20, 0xFFF4F4F5, 2));
        background.addState(new int[]{android.R.attr.state_focused},
                shape(primary ? 0xFFD4D4D8 : 0x55FFFFFF, 20, 0xFFF4F4F5, 2));
        background.addState(new int[]{}, primary
                ? shape(0xFFF4F4F5, 20, Color.TRANSPARENT, 0)
                : new LiquidGlassDrawable(dp(20), dp(1), 0x8C181A1F, 0x780B0C0E,
                        0x30FFFFFF, 0x59FFFFFF, 0x1AFFFFFF));
        view.setBackground(background);
        view.setOnClickListener(ignored -> action.run());
        LiquidMotion.attachInteractive(view);
        return view;
    }

    /** Navigation item: Liquid Glass sidebar pill (wide/TV) or floating dock capsule tab (phone). */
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
            background.addState(new int[]{android.R.attr.state_pressed}, shape(controlFocus, 14, accent, 2));
            background.addState(new int[]{android.R.attr.state_focused}, shape(controlFocus, 14, accent, 2));
            background.addState(new int[]{android.R.attr.state_selected}, liquidGlass(14, true));
            background.addState(new int[]{}, shape(Color.TRANSPARENT, 14, Color.TRANSPARENT, 0));
            view.setBackground(background);
            view.setTextColor(new ColorStateList(new int[][]{
                    {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                    {android.R.attr.state_selected}, {}},
                    new int[]{text, text, accent, muted}));
            view.setOnClickListener(ignored -> action.run());
            LiquidMotion.attachInteractive(view);
            return view;
        }
        LinearLayout item = column();
        item.setGravity(Gravity.CENTER);
        pad(item, 4, 7);
        item.setFocusable(true);
        item.setClickable(true);
        item.setSelected(active);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed}, shape(focusOverlay, 22, Color.TRANSPARENT, 0));
        background.addState(new int[]{android.R.attr.state_focused}, shape(focusOverlay, 22, accent, 1));
        background.addState(new int[]{android.R.attr.state_selected}, liquidGlass(22, true));
        background.addState(new int[]{}, shape(Color.TRANSPARENT, 22, Color.TRANSPARENT, 0));
        item.setBackground(background);

        TextView glyph = text(icon, 16, active ? accent : muted, true);
        glyph.setGravity(Gravity.CENTER);
        item.addView(glyph, size(-2, -2));
        gap(item, 2);
        TextView caption = text(title, 10.5f, active ? accent : muted, active);
        caption.setSingleLine(true);
        caption.setGravity(Gravity.CENTER);
        item.addView(caption, size(-2, -2));
        item.setOnClickListener(ignored -> action.run());
        LiquidMotion.attachInteractive(item);
        return item;
    }

    StateListDrawable rowSelector() {
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed}, shape(focusOverlay, 16, accent, 2));
        selector.addState(new int[]{android.R.attr.state_focused}, shape(focusOverlay, 16, accent, 2));
        selector.addState(new int[]{android.R.attr.state_selected}, shape(focusOverlay, 16, accent, 2));
        selector.addState(new int[]{}, shape(Color.TRANSPARENT, 16, Color.TRANSPARENT, 0));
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

    Drawable card(int radius) {
        return liquidGlass(radius, false);
    }

    Drawable glass(int radius) {
        return liquidGlass(radius, true);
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
