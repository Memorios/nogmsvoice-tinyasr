package io.github.mrpitonych.nogmsvoice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Receives the LeanKeyboardF keyboard-language broadcast and remembers it, so the
 * next utterance uses that language when "Sync with LeanKeyboardF" is on.
 * LeanKeyboardF sends: action {@link #ACTION}, extra {@link #EXTRA_LANG} ("fa" / "en").
 */
public class KeyboardSyncReceiver extends BroadcastReceiver {
    public static final String ACTION = "io.github.mrpitonych.nogmsvoice.KEYBOARD_LANGUAGE";
    public static final String EXTRA_LANG = "lang";

    @Override
    public void onReceive(Context context, Intent intent) {
        String lang = intent.getStringExtra(EXTRA_LANG);
        if (lang != null) {
            SettingsStore.setSyncedLanguage(context, lang);
            Log.i(TinyAsrRecognitionService.TAG, "keyboard language synced: " + lang);
        }
    }
}
