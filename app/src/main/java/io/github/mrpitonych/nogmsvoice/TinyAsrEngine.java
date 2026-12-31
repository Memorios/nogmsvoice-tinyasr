package io.github.mrpitonych.nogmsvoice;

import android.util.Log;

/** JNI bridge to the tinyasr C API (armeabi-v7a, one thread by default).
 *
 * <p>Models are loaded once by {@link ModelHolder} and kept in a native handle;
 * each request opens a streaming session for one language (en or fa) and frees it
 * when the utterance ends. Audio is mono float, 16 kHz, [-1, 1].
 */
final class TinyAsrEngine {
    static final String TAG = "NoGmsVoice";

    static {
        System.loadLibrary("tinyasr");
    }

    private TinyAsrEngine() {}

    /** Loads decompressed .tzf + Silero VAD bytes. Returns a non-zero handle or throws. */
    static native long nativeLoad(byte[] asr, byte[] vad, int threads);

    static native long nativeSessionNew(long handle, String lang, int beam);
    static native String nativePush(long session, float[] pcm);
    static native String nativeFinish(long session);
    static native void nativeSessionFree(long session);
    static native void nativeFree(long handle);
    static native int nativeLangCount(long handle);
    static native String nativeLang(long handle, int index);
    static native int nativeVersion();
    static native long nativeLidLoad(byte[] lid, byte[] vad, int threads);
    static native String nativeLidDetect(long lidHandle, float[] pcm, String candidates);
    static native void nativeLidFree(long lidHandle);

    /** One streaming recognition. Not thread-safe; the service's session thread owns it. */
    static final class Session implements AutoCloseable {
        private final long handle;
        private final long session;

        Session(long handle, String lang, int beam) {
            this.handle = handle;
            this.session = nativeSessionNew(handle, lang, beam);
            if (session == 0) throw new IllegalArgumentException("tinyasr session for '" + lang + "' failed");
        }

        /** JSON array of events (commit / partial / eou), or null when nothing was emitted. */
        String push(float[] pcm) {
            return nativePush(session, pcm);
        }

        String finish() {
            return nativeFinish(session);
        }

        @Override
        public void close() {
            if (session != 0) nativeSessionFree(session);
        }
    }

    static void logLangs(long handle) {
        StringBuilder sb = new StringBuilder();
        int count = nativeLangCount(handle);
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            String lang = nativeLang(handle, i);
            sb.append(lang != null ? lang : "?");
        }
        Log.i(TAG, "tinyasr version " + nativeVersion() + ", languages: " + sb);
    }
}
