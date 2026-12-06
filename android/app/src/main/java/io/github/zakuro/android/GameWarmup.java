package io.github.zakuro.android;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/**
 * Started as the picker's cart drops (GamePicker.start), so the game's process (":game", the manifest) is already up,
 * with the game's native library loaded, when the game opens a moment later. It does nothing else and stops at once.
 */
public final class GameWarmup extends Service {
    static void start(Context c) {
        // the picker is in the foreground, so a plain start is allowed; a refusal only costs the head start
        try { c.startService(new Intent(c, GameWarmup.class)); }
        catch (RuntimeException e) { Log.w("EmblemDS", "Warming the game's process", e); }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // the same library Game loads (its static block), so Game finds it loaded
        System.loadLibrary("zakuro_android");
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
