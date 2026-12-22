package org.acoustixaudio.eva;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import java.util.Locale;

/** Applies the user-selected language (System default, English, Russian, Spanish) to Activities. */
public final class LocaleHelper {
    public static final String PREF_LANG = "app.language";

    private LocaleHelper() {}

    public static Context wrap(Context base) {
        if (base == null) return null;
        SharedPreferences prefs = base.getSharedPreferences("classic", Context.MODE_PRIVATE);
        String code = prefs.getString(PREF_LANG, "");
        if (code == null || code.isEmpty()) {
            return base;
        }
        Locale locale = Locale.forLanguageTag(code);
        Locale.setDefault(locale);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.setLayoutDirection(locale);
        return base.createConfigurationContext(config);
    }

    public static String getLanguage(Context context) {
        return context.getSharedPreferences("classic", Context.MODE_PRIVATE).getString(PREF_LANG, "");
    }

    public static void setLanguage(Context context, String code) {
        context.getSharedPreferences("classic", Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_LANG, code == null ? "" : code)
            .commit();
    }
}
