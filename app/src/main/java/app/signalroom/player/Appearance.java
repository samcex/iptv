package app.signalroom.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

enum Appearance {
    AMOLED(R.string.appearance_amoled, Configuration.UI_MODE_NIGHT_YES),
    LIGHT(R.string.appearance_light, Configuration.UI_MODE_NIGHT_NO);

    final int label;
    private final int nightMode;

    Appearance(int label, int nightMode) {
        this.label = label;
        this.nightMode = nightMode;
    }

    static Appearance load(Context context) {
        return preferences(context).getBoolean("light_mode", false) ? LIGHT : AMOLED;
    }

    void save(Context context) {
        preferences(context).edit().putBoolean("light_mode", this == LIGHT).apply();
    }

    Context applyTo(Context base) {
        Configuration override = new Configuration();
        override.uiMode = (base.getResources().getConfiguration().uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | nightMode;
        return base.createConfigurationContext(override);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
    }
}
