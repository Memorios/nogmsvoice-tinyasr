package io.github.mrpitonych.nogmsvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * App settings, stored in SharedPreferences (the Settings UI edits them).
 * Falls back to the old adb global keys (nogmsvoice_language / nogmsvoice_audio_source)
 * when no preference has been written, so adb still works without the UI.
 */
final class SettingsStore {
    static final String PREFS = "nogmsvoice_settings";
    static final String KEY_LANGUAGE = "language";          // "fa" | "en"
    static final String KEY_AUTODETECT = "autodetect";      // tinylid
    static final String KEY_THREADS = "threads";            // 1..4
    static final String KEY_LIVE_PARTIALS = "live_partials";
    static final String KEY_SYNC_KEYBOARD = "sync_keyboard";
    static final String KEY_SYNCED_LANG = "synced_lang";    // last language from LeanKeyboardF
    static final String KEY_PACK = "pack";                  // tinyasr model pack, e.g. en-fa
    static final String KEY_AUDIO_SOURCE = "audio_source";  // "voice_recognition" | "mic" | ...

    private SettingsStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String getLanguage(Context ctx) {
        String v = prefs(ctx).getString(KEY_LANGUAGE, null);
        if (v != null && !v.isEmpty()) return v;
        String global = Settings.Global.getString(ctx.getContentResolver(), TinyAsrRecognitionService.LANGUAGE_SETTING);
        if (global != null && !global.trim().isEmpty()) return global.trim().toLowerCase(java.util.Locale.ROOT);
        return "fa";
    }

    static void setLanguage(Context ctx, String lang) {
        if (lang != null && !lang.isEmpty()) prefs(ctx).edit().putString(KEY_LANGUAGE, lang).apply();
    }

    static String getPack(Context ctx) {
        String v = prefs(ctx).getString(KEY_PACK, null);
        return (v != null && PackCatalog.isKnown(v)) ? v : PackCatalog.DEFAULT_PACK;
    }

    static void setPack(Context ctx, String pack) {
        if (PackCatalog.isKnown(pack)) prefs(ctx).edit().putString(KEY_PACK, pack).apply();
    }

    /** Language to use when not auto-detecting: the synced keyboard language if sync is on, else the chosen one. */
    static String getEffectiveLanguage(Context ctx) {
        if (prefs(ctx).getBoolean(KEY_SYNC_KEYBOARD, false)) {
            String synced = prefs(ctx).getString(KEY_SYNCED_LANG, null);
            if (synced != null && (synced.equals("fa") || synced.equals("en"))) return synced;
        }
        return getLanguage(ctx);
    }

    static void setSyncedLanguage(Context ctx, String lang) {
        if (lang == null) return;
        // LeanKeyboardF codes are en_us, fa, ru, ...: only the base matters for en/fa packs.
        String base = lang.trim().toLowerCase(java.util.Locale.ROOT).split("[_\\-]", 2)[0];
        if (base.equals("fa") || base.equals("en")) {
            prefs(ctx).edit().putString(KEY_SYNCED_LANG, base).apply();
        }
    }

    static int getThreads(Context ctx) {
        int v = prefs(ctx).getInt(KEY_THREADS, 4);
        return v >= 1 && v <= 4 ? v : 4;
    }

    static void setThreads(Context ctx, int v) {
        prefs(ctx).edit().putInt(KEY_THREADS, Math.max(1, Math.min(4, v))).apply();
    }

    static boolean getLivePartials(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LIVE_PARTIALS, true);
    }

    static void setLivePartials(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_LIVE_PARTIALS, v).apply();
    }

    static boolean getSyncKeyboard(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SYNC_KEYBOARD, false);
    }

    static void setSyncKeyboard(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_SYNC_KEYBOARD, v).apply();
    }

    static String getAudioSource(Context ctx) {
        String v = prefs(ctx).getString(KEY_AUDIO_SOURCE, null);
        if (v != null && !v.isEmpty()) return v;
        String global = Settings.Global.getString(ctx.getContentResolver(), TinyAsrRecognitionService.AUDIO_SOURCE_SETTING);
        return (global == null || global.isEmpty()) ? "voice_recognition" : global;
    }

    static void setAudioSource(Context ctx, String v) {
        prefs(ctx).edit().putString(KEY_AUDIO_SOURCE, v).apply();
    }
}
