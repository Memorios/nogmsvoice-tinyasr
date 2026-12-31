package io.github.mrpitonych.nogmsvoice;

import android.annotation.TargetApi;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Offline speech recognition for Android TVs without Google services, built on tinyasr.
 *
 * <p>Apps reach it through the platform's SpeechRecognizer once this service is the system's
 * voice_recognition_service. One request is one utterance: the service polls the microphone without
 * blocking and hands tinyasr 100 ms of audio at a time, sending partial results as the text changes when
 * the client asked for them. The utterance ends when the client stops listening, when the audio stream
 * stops (Xiaomi's Bluetooth remote streams only while its voice key is held), when tinyasr commits a
 * sentence and then nothing more is said for a moment (microphones that stream all the time), or at a
 * 20 s cap. Silence is measured in audio handed to the decoder, not in wall-clock time, because decoding
 * may lag the stream. Audio that arrives while the model is still loading is kept and decoded once it is
 * ready.
 *
 * <p>One language per recognition: {@value #LANGUAGE_SETTING} picks it, default "fa" (the en-fa model's
 * first language); "en" is the other. No settings UI yet: adb sets the global key. The microphone is
 * opened on the VOICE_RECOGNITION source, which is where TVs route a voice remote; the global setting
 * {@value #AUDIO_SOURCE_SETTING} picks another one for TVs whose firmware silences that source.
 */
public class TinyAsrRecognitionService extends RecognitionService {
    static final String TAG = "NoGmsVoice";
    /** adb shell settings put global nogmsvoice_audio_source mic (voice_recognition when unset). */
    static final String AUDIO_SOURCE_SETTING = "nogmsvoice_audio_source";
    /** adb shell settings put global nogmsvoice_language en|fa (fa when unset). */
    static final String LANGUAGE_SETTING = "nogmsvoice_language";
    private static final long SESSION_END_TIMEOUT_MS = 2000;

    private Session session;    // the latest request, possibly finished; main thread only

    @Override
    public void onCreate() {
        super.onCreate();
        ModelHolder.ensureLoading(this);
    }

    @Override
    protected void onStartListening(Intent intent, Callback callback) {
        endSession();
        ModelHolder.ensureLoading(this);
        boolean wantPartials = intent != null
                && intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                && SettingsStore.getLivePartials(this);
        String sourceName = SettingsStore.getAudioSource(this);
        Log.i(TAG, "listening for uid " + callback.getCallingUid() + ", source " + sourceName
                + ", language " + SettingsStore.getEffectiveLanguage(this)
                + ", pack " + SettingsStore.getPack(this)
                + (wantPartials ? ", partial results wanted" : ""));
        session = new Session(callback, wantPartials, audioSource(sourceName),
                SettingsStore.getEffectiveLanguage(this));
        session.start();
    }


    private static int audioSource(String name) {
        switch (name) {
            case "mic": return MediaRecorder.AudioSource.MIC;
            case "default": return MediaRecorder.AudioSource.DEFAULT;
            case "camcorder": return MediaRecorder.AudioSource.CAMCORDER;
            case "unprocessed": return MediaRecorder.AudioSource.UNPROCESSED;
            case "voice_communication": return MediaRecorder.AudioSource.VOICE_COMMUNICATION;
            case "voice_recognition": return MediaRecorder.AudioSource.VOICE_RECOGNITION;
            default:
                Log.w(TAG, "unknown " + AUDIO_SOURCE_SETTING + " \"" + name + "\", using voice_recognition");
                return MediaRecorder.AudioSource.VOICE_RECOGNITION;
        }
    }

    @Override
    protected void onStopListening(Callback callback) {
        Log.i(TAG, "stop requested");
        if (session != null) session.stopRequested = true;
    }

    @Override
    protected void onCancel(Callback callback) {
        Log.i(TAG, "cancelled");
        endSession();
    }

    @Override
    public void onDestroy() {
        endSession();
        super.onDestroy();
    }

    private void endSession() {
        Session ending = session;
        session = null;
        if (ending == null) return;
        ending.cancel();
        try {
            ending.join(SESSION_END_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (ending.isAlive()) Log.w(TAG, "previous session still running after " + SESSION_END_TIMEOUT_MS + " ms");
    }

    private static final class Session extends Thread {
        private static final int SAMPLE_RATE = 16000;
        private static final int CHUNK_SAMPLES = SAMPLE_RATE / 10;                       // 100 ms
        private static final int RECORD_BUFFER_BYTES = SAMPLE_RATE * Short.BYTES * 4;  // 4 s
        private static final int MAX_KEPT_SAMPLES = SAMPLE_RATE * 20;
        private static final long POLL_INTERVAL_MS = 20;
        private static final long NO_AUDIO_TIMEOUT_MS = 8000;
        private static final long STREAM_GAP_MS = 800;
        private static final long MAX_UTTERANCE_MS = 20000;
        private static final long MODEL_WAIT_MS = 15000;
        private static final long PARTIAL_REPEAT_MS = 1500;
        private static final long NO_SPEECH_SAMPLES = SAMPLE_RATE * 6;
        private static final long END_SILENCE_SAMPLES = SAMPLE_RATE * 1200 / 1000;

        private final Callback callback;
        private final boolean wantPartials;
        private final int audioSource;
        private final String language;
        private long decodeMs;

        private final Object callbackLock = new Object();
        private volatile boolean cancelled;
        volatile boolean stopRequested;

        private TinyAsrEngine.Session recognizer;   // null until the model is loaded
        private long decodedSamples;
        private String closedText = "";
        private String partialText = "";
        private long closedAtSample = -1;
        private short[] kept;
        private int keptLength;
        private String sentPartial = "";
        private long sentPartialAt;
        private boolean beginningSent;

        Session(Callback callback, boolean wantPartials, int audioSource, String language) {
            super("NoGmsVoice-session");
            this.callback = callback;
            this.wantPartials = wantPartials;
            this.audioSource = audioSource;
            this.language = language;
        }

        void cancel() {
            synchronized (callbackLock) {
                cancelled = true;
            }
        }

        @Override
        public void run() {
            long startedAt = SystemClock.uptimeMillis();
            AudioRecord record = null;
            try {
                Exception loadFailure = ModelHolder.failure();
                if (loadFailure != null) throw new IOException("model failed to load", loadFailure);
                record = openRecord(audioSource);
                if (record == null) {
                    error(SpeechRecognizer.ERROR_AUDIO);
                    return;
                }
                watchForSilencing(record);
                deliver(() -> callback.readyForSpeech(new Bundle()));
                short[] buffer = new short[CHUNK_SAMPLES];
                int fill = 0;
                long firstAudioAt = 0;
                long lastAudioAt = 0;
                while (!cancelled) {
                    int read = record.read(buffer, fill, CHUNK_SAMPLES - fill, AudioRecord.READ_NON_BLOCKING);
                    if (read < 0) {
                        Log.e(TAG, "read failed: " + read);
                        error(SpeechRecognizer.ERROR_AUDIO);
                        return;
                    }
                    long now = SystemClock.uptimeMillis();
                    if (read > 0) {
                        if (firstAudioAt == 0) {
                            firstAudioAt = now;
                            Log.i(TAG, "audio started " + (now - startedAt) + " ms after the request");
                        }
                        lastAudioAt = now;
                        fill += read;
                        if (fill == CHUNK_SAMPLES) {
                            fill = 0;
                            deliver(() -> callback.rmsChanged(rmsDb(buffer, CHUNK_SAMPLES)));
                            decodeLive(buffer, CHUNK_SAMPLES);
                            if (closedAtSample >= 0 && decodedSamples - closedAtSample >= END_SILENCE_SAMPLES) {
                                Log.i(TAG, "silence after " + toMs(closedAtSample) + " ms of audio");
                                break;
                            }
                            if (closedText.isEmpty() && partialText.isEmpty()
                                    && decodedSamples >= NO_SPEECH_SAMPLES) {
                                Log.i(TAG, "no speech in " + toMs(decodedSamples) + " ms of audio");
                                error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);
                                return;
                            }
                        }
                        if (now - firstAudioAt >= MAX_UTTERANCE_MS) {
                            Log.i(TAG, "utterance cap reached");
                            break;
                        }
                    } else if (stopRequested) {
                        break;
                    } else if (firstAudioAt == 0 && now - startedAt >= NO_AUDIO_TIMEOUT_MS) {
                        Log.i(TAG, "no audio: the microphone sent nothing");
                        error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);
                        return;
                    } else if (firstAudioAt != 0 && now - lastAudioAt >= STREAM_GAP_MS) {
                        Log.i(TAG, "stream stopped after " + (lastAudioAt - firstAudioAt) + " ms of audio");
                        break;
                    } else {
                        SystemClock.sleep(POLL_INTERVAL_MS);
                    }
                }
                if (cancelled) return;
                record.stop();
                if (firstAudioAt == 0) {
                    error(SpeechRecognizer.ERROR_NO_MATCH);
                    return;
                }
                finishUtterance(buffer, fill);
            } catch (RemoteException e) {
                Log.w(TAG, "client is gone", e);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "request failed", e);
                error(SpeechRecognizer.ERROR_SERVER);
            } finally {
                if (recognizer != null) recognizer.close();
                if (record != null) record.release();
                kept = null;
            }
        }

        private static AudioRecord openRecord(int audioSource) {
            int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) {
                Log.e(TAG, "no 16 kHz mono input: " + min);
                return null;
            }
            AudioRecord record;
            try {
                record = new AudioRecord(audioSource, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(min, RECORD_BUFFER_BYTES));
            } catch (IllegalArgumentException | SecurityException e) {
                Log.e(TAG, "cannot open the microphone", e);
                return null;
            }
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "microphone not initialised");
                record.release();
                return null;
            }
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                Log.e(TAG, "recording did not start");
                record.release();
                return null;
            }
            return record;
        }

        @TargetApi(Build.VERSION_CODES.Q)
        private static void watchForSilencing(AudioRecord record) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
            record.registerAudioRecordingCallback(Runnable::run, new AudioManager.AudioRecordingCallback() {
                private boolean reported;

                @Override
                public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    for (AudioRecordingConfiguration config : configs) {
                        if (config.isClientSilenced() && !reported) {
                            reported = true;
                            Log.w(TAG, "capture silenced by the system: another app has priority on this audio source;"
                                    + " try: settings put global " + AUDIO_SOURCE_SETTING + " mic");
                        }
                    }
                }
            });
        }

        private void decodeLive(short[] data, int length) throws RemoteException, IOException {
            if (recognizer == null) {
                long handle = ModelHolder.peek();
                if (handle == 0) {
                    Exception loadFailure = ModelHolder.failure();
                    if (loadFailure != null) throw new IOException("model failed to load", loadFailure);
                    keep(data, length);
                    return;
                }
                startRecognizer(handle);
            }
            decode(data, length);
            if (!partialText.isEmpty()) {
                closedAtSample = -1;
                sendBeginningOfSpeech();
            }
            if (!wantPartials) return;
            String text = joinWords(closedText, partialText);
            if (text.isEmpty()) return;
            long now = SystemClock.uptimeMillis();
            if (!text.equals(sentPartial) || now - sentPartialAt >= PARTIAL_REPEAT_MS) {
                deliver(() -> callback.partialResults(resultBundle(text)));
                sentPartial = text;
                sentPartialAt = now;
            }
        }

        /** Hands audio to tinyasr; commit events close a sentence, partial events replace the open text. */
        private void decode(short[] data, int length) throws RemoteException {
            long t0 = SystemClock.uptimeMillis();
            float[] pcm = new float[length];
            for (int i = 0; i < length; i++) pcm[i] = data[i] / 32768.0f;
            String json = recognizer.push(pcm);
            decodeMs += SystemClock.uptimeMillis() - t0;
            decodedSamples += length;
            if (json == null || json.isEmpty()) return;
            try {
                JSONArray events = new JSONArray(json);
                for (int i = 0; i < events.length(); i++) {
                    JSONObject event = events.getJSONObject(i);
                    String type = event.optString("type", "");
                    if (type.equals("commit") || type.equals("replace")) {
                        String text = wordsText(event.optJSONArray("words"));
                        if (!text.isEmpty()) {
                            closedText = joinWords(closedText, text);
                            sendBeginningOfSpeech();
                            closedAtSample = decodedSamples;
                        }
                    } else if (type.equals("partial")) {
                        String open = wordsText(event.optJSONArray("open"));
                        String tail = wordsText(event.optJSONArray("tail"));
                        partialText = joinWords(open, tail);
                    }
                }
            } catch (JSONException e) {
                Log.w(TAG, "unexpected tinyasr output: " + json);
            }
        }

        private void startRecognizer(long handle) throws IOException, RemoteException {
            recognizer = new TinyAsrEngine.Session(handle, language, ModelHolder.BEAM);
            decodeKept();
        }

        private void decodeKept() throws RemoteException {
            if (keptLength == 0) return;
            Log.i(TAG, "decoding " + toMs(keptLength) + " ms captured while the model loaded");
            short[] slice = new short[CHUNK_SAMPLES];
            for (int offset = 0; offset < keptLength && !cancelled; offset += CHUNK_SAMPLES) {
                int n = Math.min(CHUNK_SAMPLES, keptLength - offset);
                System.arraycopy(kept, offset, slice, 0, n);
                decode(slice, n);
            }
            kept = null;
            keptLength = 0;
        }

        private void keep(short[] data, int length) {
            if (length == 0) return;
            if (kept == null) kept = new short[MAX_KEPT_SAMPLES];
            if (keptLength + length > kept.length) return;
            System.arraycopy(data, 0, kept, keptLength, length);
            keptLength += length;
        }

        private void sendBeginningOfSpeech() throws RemoteException {
            if (beginningSent) return;
            beginningSent = true;
            deliver(callback::beginningOfSpeech);
        }

        private void finishUtterance(short[] rest, int restLength) throws RemoteException, IOException {
            if (recognizer == null) {
                keep(rest, restLength);
                long handle = ModelHolder.await(MODEL_WAIT_MS, () -> cancelled);
                if (cancelled) return;
                if (handle == 0) {
                    Exception loadFailure = ModelHolder.failure();
                    throw new IOException(loadFailure != null ? "model failed to load"
                            : "model not loaded within " + MODEL_WAIT_MS + " ms", loadFailure);
                }
                startRecognizer(handle);
            } else if (restLength > 0) {
                decode(rest, restLength);
            }
            if (cancelled) return;
            Log.i(TAG, "decode took " + decodeMs + " ms for " + toMs(decodedSamples) + " ms of audio");
            // Finish flushes the open sentence as a commit; whatever is still partial joins it.
            String json = recognizer.finish();
            if (json != null && !json.isEmpty()) {
                try {
                    JSONArray events = new JSONArray(json);
                    for (int i = 0; i < events.length(); i++) {
                        JSONObject event = events.getJSONObject(i);
                        String type = event.optString("type", "");
                        if (type.equals("commit") || type.equals("replace")) {
                            String text = wordsText(event.optJSONArray("words"));
                            if (!text.isEmpty()) closedText = joinWords(closedText, text);
                        }
                    }
                } catch (JSONException e) {
                    Log.w(TAG, "unexpected tinyasr finish output: " + json);
                }
            }
            String text = joinWords(closedText, partialText);
            Log.i(TAG, "result: \"" + text + "\"");
            if (text.isEmpty()) {
                error(SpeechRecognizer.ERROR_NO_MATCH);
                return;
            }
            sendBeginningOfSpeech();
            deliver(() -> {
                callback.endOfSpeech();
                callback.results(resultBundle(text));
            });
        }

        private void error(int code) {
            try {
                deliver(() -> {
                    if (beginningSent) callback.endOfSpeech();
                    callback.error(code);
                });
            } catch (RemoteException e) {
                Log.w(TAG, "client is gone", e);
            }
        }

        private void deliver(Delivery delivery) throws RemoteException {
            synchronized (callbackLock) {
                if (cancelled) return;
                delivery.run();
            }
        }

        private interface Delivery {
            void run() throws RemoteException;
        }

        private static long toMs(long samples) {
            return samples * 1000 / SAMPLE_RATE;
        }

        private static Bundle resultBundle(String text) {
            ArrayList<String> list = new ArrayList<>(1);
            list.add(text);
            Bundle bundle = new Bundle();
            bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, list);
            bundle.putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, new float[] {1f});
            return bundle;
        }

        /** Joins words: a word flagged "join" attaches to the previous one without a space. */
        private static String wordsText(JSONArray words) {
            if (words == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < words.length(); i++) {
                try {
                    JSONObject word = words.getJSONObject(i);
                    String text = word.optString("text", "").trim();
                    if (text.isEmpty()) continue;
                    if (sb.length() > 0 && !word.optBoolean("join", false)) sb.append(' ');
                    sb.append(text);
                } catch (JSONException e) {
                    Log.w(TAG, "bad word in tinyasr output");
                }
            }
            return sb.toString().trim();
        }

        private static String joinWords(String head, String tail) {
            if (head.isEmpty()) return tail;
            if (tail.isEmpty()) return head;
            return head + " " + tail;
        }

        private static float rmsDb(short[] buffer, int length) {
            double sum = 0;
            for (int i = 0; i < length; i++) sum += (double) buffer[i] * buffer[i];
            double db = 20 * Math.log10(Math.max(Math.sqrt(sum / length), 1) / 32768.0);
            return (float) Math.max(-2, Math.min(10, (db + 60) / 5));
        }
    }
}
