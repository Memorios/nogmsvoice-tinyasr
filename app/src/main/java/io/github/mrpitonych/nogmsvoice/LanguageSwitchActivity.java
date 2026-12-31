package io.github.mrpitonych.nogmsvoice;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * QuickAction target: launch this activity from a remote button to switch the
 * recognition language. Extra "lang" = "fa", "en" or "toggle" (default).
 * singleTop + noHistory: a second launch reuses the instance and onNewIntent
 * does the work, so the activity never stays visible.
 */
public class LanguageSwitchActivity extends Activity {
    public static final String EXTRA_LANG = "lang";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        switchLanguage(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        switchLanguage(intent);
    }

    private void switchLanguage(Intent intent) {
        String requested = intent.getStringExtra(EXTRA_LANG);
        String current = SettingsStore.getLanguage(this);
        String next;
        if ("fa".equals(requested)) next = "fa";
        else if ("en".equals(requested)) next = "en";
        else next = current.equals("fa") ? "en" : "fa";
        SettingsStore.setLanguage(this, next);
        Toast.makeText(this, "Language: " + (next.equals("fa") ? "Persian" : "English"), Toast.LENGTH_SHORT).show();
        finish();
    }
}
