package io.github.mrpitonych.nogmsvoice;

import android.content.Context;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Downloads a tinyasr pack (.tzf.gz) into filesDir/packs/ and makes it the
 * active pack. en-fa is bundled; other packs are ~32-36 MB on HuggingFace.
 * A finished download reloads the model via ModelHolder on the next request.
 */
final class PackDownloader {
    interface Callback {
        void onDone(boolean ok, String message);
    }

    private PackDownloader() {}

    static void download(Context ctx, String packId, Callback callback) {
        new Thread(() -> {
            try {
                PackCatalog.Pack info = PackCatalog.pack(packId);
                File dir = new File(ctx.getApplicationContext().getFilesDir(), "packs");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                File target = new File(dir, packId + ".tzf.gz");
                File tmp = new File(dir, packId + ".tzf.gz.tmp");
                HttpURLConnection conn = (HttpURLConnection) new URL(PackCatalog.url(packId)).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.connect();
                if (conn.getResponseCode() != 200) throw new IOException("HTTP " + conn.getResponseCode());
                long total = 0;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                }
                if (total != info.gzBytes) throw new IOException(packId + ": expected " + info.gzBytes + " bytes, got " + total);
                if (!tmp.renameTo(target)) throw new IOException("cannot move " + tmp);
                SettingsStore.setPack(ctx, packId);
                Log.i(TinyAsrRecognitionService.TAG, "pack " + packId + " downloaded, active");
                post(ctx, callback, true, "Pack " + packId + " ready");
            } catch (Exception e) {
                Log.e(TinyAsrRecognitionService.TAG, "pack download failed", e);
                post(ctx, callback, false, "Download failed: " + e.getMessage());
            }
        }, "NoGmsVoice-pack").start();
    }

    private static void post(Context ctx, Callback callback, boolean ok, String message) {
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        handler.post(() -> {
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show();
            callback.onDone(ok, message);
        });
    }

    static boolean isDownloaded(Context ctx, String packId) {
        File file = new File(new File(ctx.getApplicationContext().getFilesDir(), "packs"), packId + ".tzf.gz");
        return file.isFile();
    }
}
