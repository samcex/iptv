package app.signalroom.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BG = 0xff101420;
    static final int SURFACE = 0xff1B2034;
    static final int LOW = 0xff151A2A;
    static final int LINE = 0xff30374E;
    static final int TEXT = 0xffF5F2FF;
    static final int MUTED = 0xffB4BDD7;
    static final int ACCENT = 0xffC4B8FF;
    static final int DARK = 0xff17132B;
    static final int GREEN = 0xffA4F1CA;

    private final Context context;

    Ui(Context context) { this.context = context; }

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
        TextView text = text(value, 11, ACCENT, true);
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
        TextView view = text(title, 14, primary ? DARK : TEXT, true);
        pad(view, 13, 9);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(46));
        view.setFocusable(true);
        view.setClickable(true);
        view.setBackground(states(primary ? ACCENT : SURFACE, primary ? TEXT : ACCENT, 12));
        view.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
                new int[]{DARK, DARK, primary ? DARK : TEXT}));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    StateListDrawable states(int normal, int focused, int radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(focused, radius, ACCENT));
        states.addState(new int[]{android.R.attr.state_pressed}, shape(focused, radius, ACCENT));
        states.addState(new int[]{android.R.attr.state_selected}, shape(0xff363050, radius, 0xff8478B8));
        states.addState(new int[]{}, shape(normal, radius, normal == Color.TRANSPARENT ? normal : LINE));
        return states;
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    GradientDrawable gradient(int start, int end, int radius) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{start, end});
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }
}
