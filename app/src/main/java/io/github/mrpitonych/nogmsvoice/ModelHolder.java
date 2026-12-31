package io.github.mrpitonych.nogmsvoice;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/**
 * The tinyasr models of this build: the en-fa .tzf and Silero VAD, both gzipped in the
 * assets. Decompressed once per process and loaded into a native handle, kept for the
 * process lifetime. No files are unpacked: tinyasr_load copies the bytes.
 */
final class ModelHolder {
    private static final String TAG = TinyAsrRecognitionService.TAG;
    // Expanded sizes are pinned by the asset names; a truncated download must fail here,
    // not inside the native loader. en-fa: 34,619,127 bytes; Silero VAD: 2,204,103 bytes.
    static final String MODEL_ASSET = "model/en-fa.tzf";
    static final String VAD_ASSET = "model/silero_vad.onnx";

    private static final int EXPECTED_MODEL_BYTES = 34619127;
    private static final int EXPECTED_VAD_BYTES = 2204103;

    static final int BEAM = 4;

    private static final int MAX_ATTEMPTS = 2;
    private static final long ABORT_POLL_MS = 200;

    private static final Object LOCK = new Object();
    // Guarded by LOCK. While a load runs, loading is set and handle and failure are 0/null;
    // a finished load leaves exactly one of them set.
    private static long handle;
    private static int loadedThreads;
    private static String loadedPack;
    private static boolean loading;
    private static Exception failure;
    private static int attempts;

    private ModelHolder() {}

    static void ensureLoading(Context context) {
        final Context app = context.getApplicationContext();
        int threads = SettingsStore.getThreads(app);
        String pack = BuildConfig.FLAVOR.equals("nointernet") ? PackCatalog.DEFAULT_PACK : SettingsStore.getPack(app);
        synchronized (LOCK) {
            if (handle != 0 && (loadedThreads != threads || !pack.equals(loadedPack))) {
                // Threads and pack are fixed at load: free and reload with the new values.
                TinyAsrEngine.nativeFree(handle);
                handle = 0;
                loading = false;
                attempts = 0;
            }
            if (handle != 0 || loading || attempts >= MAX_ATTEMPTS) return;
            attempts++;
            loading = true;
            failure = null;
        }
        new Thread(() -> load(app, threads, pack), "NoGmsVoice-model").start();
    }

    /** The native model handle when loaded, else 0. */
    static long peek() {
        synchronized (LOCK) {
            return handle;
        }
    }

    /** The exception the last load failed with; null while a load runs or once loaded. */
    static Exception failure() {
        synchronized (LOCK) {
            return failure;
        }
    }

    static long await(long timeoutMs, BooleanSupplier abort) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        synchronized (LOCK) {
            while (loading && !abort.getAsBoolean()) {
                long left = deadline - SystemClock.uptimeMillis();
                if (left <= 0) break;
                try {
                    LOCK.wait(Math.min(left, ABORT_POLL_MS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return handle;
        }
    }

    private static void load(Context app, int threads, String pack) {
        long loaded = 0;
        Exception error = null;
        try {
            long started = SystemClock.uptimeMillis();
            byte[] model = pack.equals(PackCatalog.DEFAULT_PACK)
                    ? readAsset(app.getAssets(), MODEL_ASSET, EXPECTED_MODEL_BYTES)
                    : readDownloadedPack(app, pack);
            byte[] vad = readAsset(app.getAssets(), VAD_ASSET, EXPECTED_VAD_BYTES);
            loaded = TinyAsrEngine.nativeLoad(model, vad, threads);
            if (loaded == 0) throw new IOException("tinyasr_load returned 0");
            TinyAsrEngine.logLangs(loaded);
            Log.i(TAG, "model " + pack + " loaded in " + (SystemClock.uptimeMillis() - started) + " ms (threads " + threads + ")");
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "model load failed", e);
            error = e;
        }
        synchronized (LOCK) {
            handle = loaded;
            loadedThreads = threads;
            loadedPack = pack;
            failure = error;
            loading = false;
            LOCK.notifyAll();
        }
    }

    private static byte[] readDownloadedPack(Context app, String pack) throws IOException {
        java.io.File file = new java.io.File(new java.io.File(app.getFilesDir(), "packs"), pack + ".tzf.gz");
        if (!file.isFile()) throw new IOException("pack " + pack + " not downloaded yet");
        PackCatalog.Pack info = PackCatalog.pack(pack);
        byte[] raw;
        try (InputStream in = new java.io.FileInputStream(file)) {
            raw = readAll(in);
        }
        if (raw.length != info.gzBytes) {
            throw new IOException(pack + ": expected " + info.gzBytes + " bytes, got " + raw.length);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(info.expandedBytes);
        try (GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = gz.read(buf)) >= 0) out.write(buf, 0, n);
        }
        byte[] data = out.toByteArray();
        if (data.length != info.expandedBytes) {
            throw new IOException(pack + ": expanded expected " + info.expandedBytes + ", got " + data.length);
        }
        return data;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // Gradle decompresses .gz assets at merge time (storing en-fa.tzf, not en-fa.tzf.gz),
    // so accept either: gunzip only when the first two bytes are the gzip magic.
    private static byte[] readAsset(AssetManager assets, String asset, int expectedBytes) throws IOException {
        byte[] raw;
        try (InputStream in = assets.open(asset)) {
            raw = readAll(in);
        } catch (IOException missing) {
            try (InputStream in = assets.open(asset + ".gz")) {
                raw = readAll(in);
            }
        }
        if (raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(expectedBytes, 1 << 20));
            try (GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = gz.read(buf)) >= 0) out.write(buf, 0, n);
            }
            raw = out.toByteArray();
        }
        if (raw.length != expectedBytes) {
            throw new IOException(asset + ": expected " + expectedBytes + " bytes, got " + raw.length);
        }
        return raw;
    }
}
