package io.github.mrpitonych.nogmsvoice;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Settings: one page, all options. Refreshes from the store on every
 * foreground entry, so a switch triggered from QuickAction (or another app)
 * is reflected without reopening the activity.
 */
public class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        initPackControls();

        final CheckBox sync = findViewById(R.id.sync_keyboard);
        sync.setOnCheckedChangeListener((v, checked) -> SettingsStore.setSyncKeyboard(this, checked));

        final Spinner threads = findViewById(R.id.threads);
        ArrayAdapter<String> threadAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[] {"1 thread", "2 threads", "3 threads", "4 threads"});
        threads.setAdapter(threadAdapter);
        threads.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                SettingsStore.setThreads(SettingsActivity.this, position + 1);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        final CheckBox live = findViewById(R.id.live_partials);
        live.setOnCheckedChangeListener((v, checked) -> SettingsStore.setLivePartials(this, checked));

        final RadioGroup audioGroup = findViewById(R.id.audio_group);
        audioGroup.setOnCheckedChangeListener((group, checkedId) ->
                SettingsStore.setAudioSource(SettingsActivity.this, checkedId == R.id.audio_mic ? "mic" : "voice_recognition"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshControls();
    }

    private void refreshControls() {
        buildLanguageGroup(findViewById(R.id.language_group));
        refreshPackStatus();
        ((CheckBox) findViewById(R.id.sync_keyboard)).setChecked(SettingsStore.getSyncKeyboard(this));
        ((CheckBox) findViewById(R.id.live_partials)).setChecked(SettingsStore.getLivePartials(this));
        Spinner threads = findViewById(R.id.threads);
        threads.setSelection(Math.max(0, Math.min(3, SettingsStore.getThreads(this) - 1)));
        RadioButton audioMic = findViewById(R.id.audio_mic);
        RadioButton audioVr = findViewById(R.id.audio_voice_recognition);
        if (SettingsStore.getAudioSource(this).equals("mic")) audioMic.setChecked(true);
        else audioVr.setChecked(true);
    }

    /** One radio per language the active pack has; changing it stores the language directly. */
    private void buildLanguageGroup(RadioGroup group) {
        group.removeAllViews();
        String pack = BuildConfig.FLAVOR.equals("nointernet") ? PackCatalog.DEFAULT_PACK : SettingsStore.getPack(this);
        String[] langs = PackCatalog.pack(pack).langs.toArray(new String[0]);
        String current = SettingsStore.getLanguage(this);
        if (!java.util.Arrays.asList(langs).contains(current)) {
            current = langs[0];
            SettingsStore.setLanguage(this, current);
        }
        for (String lang : langs) {
            RadioButton button = new RadioButton(this);
            button.setText(lang);
            button.setChecked(lang.equals(current));
            button.setId(View.generateViewId());
            button.setOnCheckedChangeListener((v, checked) -> {
                if (checked) {
                    SettingsStore.setLanguage(SettingsActivity.this, lang);
                    Toast.makeText(this, "Language: " + lang, Toast.LENGTH_SHORT).show();
                }
            });
            group.addView(button);
        }
    }

    @SuppressLint("SetTextI18n")
    private void initPackControls() {
        final Spinner packSpinner = findViewById(R.id.pack);
        final TextView packStatus = findViewById(R.id.pack_status);
        final android.widget.Button downloadButton = findViewById(R.id.download_pack);
        if (BuildConfig.FLAVOR.equals("nointernet")) {
            packSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                    new String[] {PackCatalog.DEFAULT_PACK}));
            packSpinner.setSelection(0);
            downloadButton.setText(R.string.settings_download_link);
            downloadButton.setOnClickListener(v -> {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PackCatalog.url(PackCatalog.DEFAULT_PACK)));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            });
            packStatus.setText(R.string.settings_nointernet_hint);
            return;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                PackCatalog.ids());
        packSpinner.setAdapter(adapter);
        packSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {}
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        downloadButton.setOnClickListener(v -> {
            String selected = (String) packSpinner.getSelectedItem();
            if (selected == null) return;
            if (selected.equals(PackCatalog.DEFAULT_PACK)) {
                SettingsStore.setPack(SettingsActivity.this, selected);
                refreshPackStatus();
                buildLanguageGroup(findViewById(R.id.language_group));
                ModelHolder.ensureLoading(this);
                return;
            }
            packStatus.setText("Downloading " + selected + " ...");
            PackDownloader.download(this, selected, (ok, message) -> {
                packStatus.setText(message);
                if (ok) {
                    buildLanguageGroup(findViewById(R.id.language_group));
                    ModelHolder.ensureLoading(this);
                }
            });
        });
    }

    @SuppressLint("SetTextI18n")
    private void refreshPackStatus() {
        if (BuildConfig.FLAVOR.equals("nointernet")) {
            Spinner packSpinner = findViewById(R.id.pack);
            packSpinner.setSelection(0);
            return;
        }
        Spinner packSpinner = findViewById(R.id.pack);
        TextView packStatus = findViewById(R.id.pack_status);
        String currentPack = SettingsStore.getPack(this);
        ArrayAdapter<String> adapter = (ArrayAdapter<String>) packSpinner.getAdapter();
        if (adapter != null) packSpinner.setSelection(adapter.getPosition(currentPack));
        packStatus.setText(currentPack.equals(PackCatalog.DEFAULT_PACK)
                ? "Active pack: " + currentPack + " (bundled)"
                : (PackDownloader.isDownloaded(this, currentPack) ? "Active pack: " + currentPack : "Pack " + currentPack + " not downloaded"));
    }
}
